package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.ApiClient.Reply;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;

/**
 * End-to-end HTTP tests for organization credits, automatic credit application, and mid-period plan changes.
 */
@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CreditAndPlanChangeApiTest {

    private static final Set<String> CREDIT_FIELDS = Set.of(
            "id", "accountId", "type", "amount", "balanceAfter", "referenceId", "reason", "createdAt", "replayed");
    private static final Set<String> QUOTE_FIELDS = Set.of(
            "subscriptionId", "fromPlanCode", "toPlanCode", "fromSeats", "toSeats", "effectiveDate", "periodEnd",
            "totalDays", "remainingDays", "unusedCredit", "proratedCharge", "netAmount", "creditApplied",
            "creditAdded", "amountDue");
    private static final Set<String> CHANGE_FIELDS = union(QUOTE_FIELDS,
            Set.of("id", "idempotencyKey", "prorationInvoiceId", "appliedAt", "replayed"));

    @Value("${local.server.port}")
    private int port;

    private ApiClient api;
    private String suffix;

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    @Test
    void grantsReplaysListsAndRefusesCredits() {
        Reply created = api.post("/api/accounts", "{\"externalRef\":\"cr-" + suffix + "\",\"name\":\"Credit Org\"}");
        assertEquals(201, created.status());
        assertEquals("0.00", created.text("creditBalance"));
        String accountId = created.text("id");
        String credits = "/api/accounts/" + accountId + "/credits";

        Reply granted = api.post(credits, grantBody("grant-1", "50.00", "SLA compensation"));
        assertEquals(201, granted.status());
        assertEquals(CREDIT_FIELDS, fieldNames(granted.json()));
        assertEquals(accountId, granted.text("accountId"));
        assertEquals("GRANT", granted.text("type"));
        assertEquals("50.00", granted.text("amount"));
        assertEquals("50.00", granted.text("balanceAfter"));
        assertTrue(granted.json().get("referenceId").isNull());
        assertEquals("SLA compensation", granted.text("reason"));
        assertNotNull(granted.text("createdAt"));
        assertFalse(granted.json().get("replayed").asBoolean());

        Reply second = api.post(credits, grantBody("grant-2", "25.5", "Goodwill"));
        assertEquals("75.50", second.text("balanceAfter"));

        Reply replay = api.post(credits, grantBody("grant-1", "50", "  SLA compensation "));
        assertEquals(200, replay.status());
        assertTrue(replay.json().get("replayed").asBoolean());
        assertEquals(granted.text("id"), replay.text("id"));
        assertEquals("50.00", replay.text("balanceAfter"));

        assertError(api.post(credits, grantBody("grant-1", "50.00", "Other")), 409, "IDEMPOTENCY_CONFLICT", "grant-1");
        assertError(api.post(credits, "{}"), 400, "VALIDATION", "idempotencyKey");
        assertError(api.post(credits, "{\"idempotencyKey\":\"k\",\"amount\":\"0.00\"}"), 400, "VALIDATION", "amount");
        assertError(api.post(credits, grantBody("k", "1.005", "x")), 400, "VALIDATION", "amount");
        assertError(api.post(credits, grantBody("k", "1.00", "   ")), 400, "VALIDATION", "reason");
        assertError(api.post(credits, "{broken"), 400, "VALIDATION", "body");
        assertError(api.post("/api/accounts/ghost-" + suffix + "/credits", grantBody("k", "1.00", "x")),
                404, "NOT_FOUND", "ghost-" + suffix);

        Reply suspended = api.post("/api/accounts/" + accountId + "/suspend", "");
        assertEquals("75.50", suspended.text("creditBalance"));
        assertError(api.post(credits, grantBody("grant-3", "1.00", "x")), 422, "ACCOUNT_SUSPENDED", accountId);
        assertEquals(200, api.post(credits, grantBody("grant-2", "25.50", "Goodwill")).status());
        assertEquals("75.50", api.post("/api/accounts/" + accountId + "/activate", "").text("creditBalance"));

        Reply journal = api.get(credits);
        assertEquals(200, journal.status());
        assertEquals(2, journal.json().size());
        assertEquals("50.00", journal.json().get(0).get("balanceAfter").asString());
        assertEquals("75.50", journal.json().get(1).get("balanceAfter").asString());
        assertFalse(journal.json().get(1).get("replayed").asBoolean());
        assertEquals("75.50", api.get("/api/accounts/" + accountId).text("creditBalance"));
        assertError(api.get("/api/accounts/ghost-" + suffix + "/credits"), 404, "NOT_FOUND", "ghost-" + suffix);

        assertEquals(List.of("ACCOUNT_CREATED", "CREDITS_GRANTED", "CREDITS_GRANTED", "ACCOUNT_SUSPENDED", "ACCOUNT_ACTIVATED"),
                eventTypes("ACCOUNT", accountId));
        LedgerAssertions.assertConsistent(api, accountId);
    }

    @Test
    void appliesCreditToNewInvoicesAndRestoresItOnVoid() {
        String plan = createPlan("CR_PRO_" + suffix, "MONTHLY", "45.00", 500, "0.10");
        String accountId = createAccount("cv-" + suffix);
        grant(accountId, "g1", "50.00");

        Reply sub = api.post("/api/subscriptions", subscriptionBody(accountId, plan, 2, "2027-03-01"));
        assertEquals(201, sub.status());
        JsonNode initial = sub.json().get("initialInvoice");
        assertEquals("90.00", initial.get("subtotal").asString());
        assertEquals("50.00", initial.get("creditApplied").asString());
        assertEquals("40.00", initial.get("total").asString());
        assertEquals("OPEN", initial.get("status").asString());
        assertTrue(initial.get("paidAt").isNull());
        assertEquals("0.00", api.get("/api/accounts/" + accountId).text("creditBalance"));

        String invoiceId = initial.get("id").asString();
        Reply voided = api.post("/api/invoices/" + invoiceId + "/void", "");
        assertEquals(200, voided.status());
        assertEquals("VOID", voided.text("status"));
        assertEquals("50.00", voided.text("creditApplied"));
        assertEquals("50.00", api.get("/api/accounts/" + accountId).text("creditBalance"));

        JsonNode journal = api.get("/api/accounts/" + accountId + "/credits").json();
        assertEquals("INVOICE_APPLIED", journal.get(1).get("type").asString());
        assertEquals(invoiceId, journal.get(1).get("referenceId").asString());
        assertEquals("Applied to invoice " + invoiceId, journal.get(1).get("reason").asString());
        assertEquals("INVOICE_VOID_RESTORED", journal.get(2).get("type").asString());
        assertEquals(invoiceId, journal.get(2).get("referenceId").asString());
        assertEquals("Restored from voided invoice " + invoiceId, journal.get(2).get("reason").asString());
        assertEquals("50.00", journal.get(2).get("balanceAfter").asString());
        List<String> accountEvents = eventTypes("ACCOUNT", accountId);
        assertTrue(accountEvents.containsAll(List.of("CREDITS_GRANTED", "CREDITS_APPLIED", "CREDITS_RESTORED")));

        String subId = sub.json().get("subscription").get("id").asString();
        assertEquals(200, api.post("/api/subscriptions/" + subId + "/cancel", "").status());
        grant(accountId, "g2", "100.00");
        JsonNode covered = api.post("/api/subscriptions", subscriptionBody(accountId, plan, 2, "2027-04-01"))
                .json().get("initialInvoice");
        assertEquals("90.00", covered.get("creditApplied").asString());
        assertEquals("0.00", covered.get("total").asString());
        assertEquals("PAID", covered.get("status").asString());
        assertEquals(covered.get("issuedAt").asString(), covered.get("paidAt").asString());
        assertEquals("60.00", api.get("/api/accounts/" + accountId).text("creditBalance"));
        assertError(api.post("/api/invoices/" + covered.get("id").asString() + "/void", ""), 422, "INVOICE_NOT_OPEN", "PAID");

        LedgerAssertions.assertConsistent(api, accountId);
    }

    @Test
    void closesPeriodApplyingCreditToOverageBeforeRenewal() {
        String plan = createPlan("CR_CLOSE_" + suffix, "MONTHLY", "45.00", 500, "0.10");
        String accountId = createAccount("cc-" + suffix);
        Reply sub = api.post("/api/subscriptions", subscriptionBody(accountId, plan, 2, "2025-01-01"));
        String subId = sub.json().get("subscription").get("id").asString();
        api.post("/api/invoices/" + sub.json().get("initialInvoice").get("id").asString() + "/pay", "");
        api.post("/api/subscriptions/" + subId + "/usage",
                "{\"idempotencyKey\":\"u-1\",\"metric\":\"API_CALLS\",\"units\":1200,\"recordedAt\":\"2025-01-15T10:00:00Z\"}");
        grant(accountId, "g1", "30.00");

        Reply closed = api.post("/api/subscriptions/" + subId + "/close-period", "");

        assertEquals(200, closed.status());
        JsonNode overage = closed.json().get("overageInvoice");
        assertEquals("20.00", overage.get("subtotal").asString());
        assertEquals("20.00", overage.get("creditApplied").asString());
        assertEquals("0.00", overage.get("total").asString());
        assertEquals("PAID", overage.get("status").asString());
        JsonNode renewal = closed.json().get("renewalInvoice");
        assertEquals("90.00", renewal.get("subtotal").asString());
        assertEquals("10.00", renewal.get("creditApplied").asString());
        assertEquals("80.00", renewal.get("total").asString());
        assertEquals("OPEN", renewal.get("status").asString());
        assertEquals("0.00", api.get("/api/accounts/" + accountId).text("creditBalance"));
        LedgerAssertions.assertConsistent(api, accountId);
    }

    @Test
    void quotesAppliesReplaysAndListsPlanChanges() {
        String pro = createPlan("PC_PRO_" + suffix, "MONTHLY", "40.00", 100, "0.20");
        String ent = createPlan("PC_ENT_" + suffix, "MONTHLY", "100.00", 500, "0.10");
        String accountId = createAccount("pc-" + suffix);
        Reply sub = api.post("/api/subscriptions", subscriptionBody(accountId, pro, 2, "2027-03-01"));
        String subId = sub.json().get("subscription").get("id").asString();
        api.post("/api/invoices/" + sub.json().get("initialInvoice").get("id").asString() + "/pay", "");
        grant(accountId, "g1", "50.00");
        String base = "/api/subscriptions/" + subId;

        Reply quote = api.post(base + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + ent.toLowerCase() + "\",\"targetSeats\":4,\"effectiveAt\":\"2027-03-17T10:00:00Z\"}");
        assertEquals(200, quote.status());
        assertEquals(QUOTE_FIELDS, fieldNames(quote.json()));
        assertProration(quote, subId, pro, ent, "50.00", "104.84");
        assertEquals(pro, api.get(base).text("planCode"));
        assertEquals("50.00", api.get("/api/accounts/" + accountId).text("creditBalance"));
        assertEquals(0, api.get(base + "/plan-changes").json().size());

        Reply applied = api.post(base + "/plan-change", changeBody("chg-1", ent, 4, "\"2027-03-17T10:00:00Z\""));
        assertEquals(201, applied.status());
        assertEquals(CHANGE_FIELDS, fieldNames(applied.json()));
        assertProration(applied, subId, pro, ent, "50.00", "104.84");
        assertEquals("chg-1", applied.text("idempotencyKey"));
        assertFalse(applied.json().get("replayed").asBoolean());
        assertNotNull(applied.text("appliedAt"));
        String invoiceId = applied.text("prorationInvoiceId");

        Reply invoice = api.get("/api/invoices/" + invoiceId);
        assertEquals("PRORATION", invoice.text("kind"));
        assertEquals("2027-03-17", invoice.text("periodStart"));
        assertEquals("2027-04-01", invoice.text("periodEnd"));
        assertEquals("154.84", invoice.text("subtotal"));
        assertEquals("50.00", invoice.text("creditApplied"));
        assertEquals("104.84", invoice.text("total"));
        assertEquals("OPEN", invoice.text("status"));
        assertEquals("2027-03-17T10:00:00Z", invoice.text("issuedAt"));
        JsonNode lines = invoice.json().get("lines");
        assertEquals("PRORATION_CREDIT", lines.get(0).get("type").asString());
        assertEquals("Unused time on plan " + pro, lines.get(0).get("description").asString());
        assertEquals(15L, lines.get(0).get("quantity").asLong());
        assertEquals("40.00", lines.get(0).get("unitPrice").asString());
        assertEquals("-38.71", lines.get(0).get("amount").asString());
        assertEquals("PRORATION_CHARGE", lines.get(1).get("type").asString());
        assertEquals("Remaining time on plan " + ent, lines.get(1).get("description").asString());
        assertEquals("100.00", lines.get(1).get("unitPrice").asString());
        assertEquals("193.55", lines.get(1).get("amount").asString());

        Reply replay = api.post(base + "/plan-change", changeBody("chg-1", ent, 4, null));
        assertEquals(200, replay.status());
        assertTrue(replay.json().get("replayed").asBoolean());
        assertEquals(applied.text("id"), replay.text("id"));
        assertEquals(200, api.post(base + "/plan-change",
                "{\"idempotencyKey\":\"chg-1\",\"targetPlanCode\":\"" + ent + "\",\"targetSeats\":4}").status());
        assertError(api.post(base + "/plan-change", changeBody("chg-1", ent, 5, null)), 409, "IDEMPOTENCY_CONFLICT", "chg-1");
        assertError(api.post(base + "/plan-change", changeBody("chg-1", ent, 4, "\"2027-03-18T10:00:00Z\"")),
                409, "IDEMPOTENCY_CONFLICT", "chg-1");

        Reply changedSub = api.get(base);
        assertEquals(ent, changedSub.text("planCode"));
        assertEquals(4, changedSub.json().get("seats").asInt());
        assertEquals(2000L, api.get(base + "/quota").json().get("includedUnits").asLong());

        assertError(api.post(base + "/plan-change", changeBody("chg-2", pro, 1, "\"2027-03-17T10:00:00Z\"")),
                422, "UNPAID_INVOICE_EXISTS", invoiceId);
        assertEquals(200, api.post("/api/invoices/" + invoiceId + "/pay", "").status());
        Reply downgrade = api.post(base + "/plan-change", changeBody("chg-2", pro, 1, "\"2027-03-17T10:00:00Z\""));
        assertEquals(201, downgrade.status());
        assertEquals("-174.20", downgrade.text("netAmount"));
        assertEquals("174.20", downgrade.text("creditAdded"));
        assertEquals("0.00", downgrade.text("creditApplied"));
        assertTrue(downgrade.json().get("prorationInvoiceId").isNull());
        assertEquals("174.20", api.get("/api/accounts/" + accountId).text("creditBalance"));
        JsonNode journal = api.get("/api/accounts/" + accountId + "/credits").json();
        JsonNode earned = journal.get(journal.size() - 1);
        assertEquals("PLAN_CHANGE_CREDIT", earned.get("type").asString());
        assertEquals(downgrade.text("id"), earned.get("referenceId").asString());
        assertEquals("Proration credit for subscription " + subId, earned.get("reason").asString());

        Reply history = api.get(base + "/plan-changes");
        assertEquals(200, history.status());
        assertEquals(2, history.json().size());
        assertEquals("chg-1", history.json().get(0).get("idempotencyKey").asString());
        assertEquals("chg-2", history.json().get(1).get("idempotencyKey").asString());
        assertFalse(history.json().get(0).get("replayed").asBoolean());
        assertEquals(CHANGE_FIELDS, fieldNames(history.json().get(1)));
        assertEquals(2L, eventTypes("SUBSCRIPTION", subId).stream().filter("SUBSCRIPTION_PLAN_CHANGED"::equals).count());
        assertTrue(eventTypes("ACCOUNT", accountId).contains("CREDITS_EARNED"));
        LedgerAssertions.assertConsistent(api, accountId);
    }

    @Test
    void refusesInvalidOrIneligiblePlanChanges() {
        String pro = createPlan("PR_PRO_" + suffix, "MONTHLY", "40.00", 100, "0.20");
        String annual = createPlan("PR_ANN_" + suffix, "ANNUAL", "400.00", 1200, "0.20");
        String accountId = createAccount("pr-" + suffix);
        Reply sub = api.post("/api/subscriptions", subscriptionBody(accountId, pro, 2, "2027-03-01"));
        String subId = sub.json().get("subscription").get("id").asString();
        String base = "/api/subscriptions/" + subId;
        String quote = base + "/plan-change/quote";

        assertError(api.post(base + "/plan-change", "{\"targetPlanCode\":\"" + pro + "\",\"targetSeats\":3}"),
                400, "VALIDATION", "idempotencyKey");
        assertError(api.post(quote, "{\"targetSeats\":3}"), 400, "VALIDATION", "targetPlanCode");
        assertError(api.post(quote, "{\"targetPlanCode\":\"" + pro + "\",\"targetSeats\":0}"), 400, "VALIDATION", "targetSeats");
        assertError(api.post(quote, "{\"targetPlanCode\":\"" + pro + "\",\"targetSeats\":3,\"effectiveAt\":\"\"}"),
                400, "VALIDATION", "effectiveAt");
        assertError(api.post(quote, "{\"targetPlanCode\":\"" + pro + "\",\"targetSeats\":3,\"effectiveAt\":\"tomorrow\"}"),
                400, "VALIDATION", "effectiveAt");
        assertError(api.post("/api/subscriptions/ghost-" + suffix + "/plan-change/quote",
                "{\"targetPlanCode\":\"" + pro + "\",\"targetSeats\":3}"), 404, "NOT_FOUND", "ghost-" + suffix);
        assertError(api.post(quote, "{\"targetPlanCode\":\"ghost_" + suffix + "\",\"targetSeats\":3}"),
                404, "NOT_FOUND", "GHOST_" + suffix);
        assertError(api.post(quote, "{\"targetPlanCode\":\"" + annual + "\",\"targetSeats\":3}"),
                422, "CYCLE_CHANGE_NOT_SUPPORTED", "MONTHLY->ANNUAL");
        assertError(api.post(base + "/plan-change", changeBody("c1", pro, 2, null)), 422, "NO_EFFECTIVE_CHANGE", subId);
        assertError(api.post(quote, "{\"targetPlanCode\":\"" + pro + "\",\"targetSeats\":3,\"effectiveAt\":\"2027-04-01T00:00:00Z\"}"),
                422, "CHANGE_OUTSIDE_PERIOD", "2027-04-01");
        assertError(api.post(base + "/plan-change", changeBody("c2", pro, 3, "\"2027-03-20T00:00:00Z\"")),
                422, "UNPAID_INVOICE_EXISTS", sub.json().get("initialInvoice").get("id").asString());
        assertError(api.get("/api/subscriptions/ghost-" + suffix + "/plan-changes"), 404, "NOT_FOUND", "ghost-" + suffix);
        assertEquals(0, api.get(base + "/plan-changes").json().size());
    }

    private void assertProration(Reply reply, String subId, String from, String to, String creditApplied, String amountDue) {
        assertEquals(subId, reply.text("subscriptionId"));
        assertEquals(from, reply.text("fromPlanCode"));
        assertEquals(to, reply.text("toPlanCode"));
        assertEquals(2, reply.json().get("fromSeats").asInt());
        assertEquals(4, reply.json().get("toSeats").asInt());
        assertEquals("2027-03-17", reply.text("effectiveDate"));
        assertEquals("2027-04-01", reply.text("periodEnd"));
        assertEquals(31L, reply.json().get("totalDays").asLong());
        assertEquals(15L, reply.json().get("remainingDays").asLong());
        assertEquals("38.71", reply.text("unusedCredit"));
        assertEquals("193.55", reply.text("proratedCharge"));
        assertEquals("154.84", reply.text("netAmount"));
        assertEquals(creditApplied, reply.text("creditApplied"));
        assertEquals("0.00", reply.text("creditAdded"));
        assertEquals(amountDue, reply.text("amountDue"));
    }

    private String createPlan(String code, String cycle, String basePrice, long includedUnits, String overage) {
        Reply plan = api.post("/api/plans", "{\"code\":\"" + code + "\",\"name\":\"" + code + "\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"" + cycle + "\",\"basePrice\":\"" + basePrice + "\",\"includedUnits\":" + includedUnits
                + ",\"overageUnitPrice\":\"" + overage + "\"}");
        assertEquals(201, plan.status());
        return plan.text("code");
    }

    private String createAccount(String externalRef) {
        Reply account = api.post("/api/accounts", "{\"externalRef\":\"" + externalRef + "\",\"name\":\"Org\"}");
        assertEquals(201, account.status());
        return account.text("id");
    }

    private void grant(String accountId, String key, String amount) {
        assertEquals(201, api.post("/api/accounts/" + accountId + "/credits", grantBody(key, amount, "test")).status());
    }

    private List<String> eventTypes(String entityType, String entityId) {
        List<String> types = new ArrayList<>();
        for (JsonNode event : api.get("/api/audit-events?entityType=" + entityType + "&entityId=" + entityId).json()) {
            types.add(event.get("eventType").asString());
        }
        return types;
    }

    private static String grantBody(String key, String amount, String reason) {
        return "{\"idempotencyKey\":\"" + key + "\",\"amount\":\"" + amount + "\",\"reason\":\"" + reason + "\"}";
    }

    private static String subscriptionBody(String accountId, String planCode, int seats, String startDate) {
        return "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + planCode + "\",\"seats\":" + seats
                + ",\"startDate\":\"" + startDate + "\"}";
    }

    private static String changeBody(String key, String planCode, int seats, String effectiveAtJson) {
        return "{\"idempotencyKey\":\"" + key + "\",\"targetPlanCode\":\"" + planCode + "\",\"targetSeats\":" + seats
                + ",\"effectiveAt\":" + effectiveAtJson + "}";
    }

    private static void assertError(Reply reply, int status, String error, String detail) {
        assertEquals(status, reply.status(), () -> "unexpected reply " + reply.json());
        assertEquals(error, reply.error());
        assertEquals(detail, reply.detail());
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        node.propertyNames().forEach(names::add);
        return names;
    }

    private static Set<String> union(Set<String> a, Set<String> b) {
        Set<String> all = new TreeSet<>(a);
        all.addAll(b);
        return all;
    }
}
