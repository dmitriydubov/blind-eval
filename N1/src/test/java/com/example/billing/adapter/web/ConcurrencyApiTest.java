package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.ApiClient.Reply;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.JsonNode;

/**
 * Fires conflicting requests for one organization in parallel and checks that balances, credit journal,
 * invoices, and plan-change history stay mutually consistent.
 */
@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConcurrencyApiTest {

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
    void parallelGrantsAreCountedOnceAndSameKeyGrantsApplyOnce() throws Exception {
        String accountId = createAccount("cg-" + suffix);
        String path = "/api/accounts/" + accountId + "/credits";
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            String body = grantBody("g-" + i, "1.25");
            calls.add(() -> api.post(path, body));
        }
        for (int i = 0; i < 8; i++) {
            calls.add(() -> api.post(path, grantBody("dup", "10.00")));
        }

        List<Reply> replies = ApiClient.concurrently(calls);

        assertTrue(replies.subList(0, 24).stream().allMatch(r -> r.status() == 201));
        List<Reply> dup = replies.subList(24, 32);
        assertEquals(1L, dup.stream().filter(r -> r.status() == 201).count());
        assertEquals(7L, dup.stream().filter(r -> r.status() == 200).count());
        assertEquals(1L, dup.stream().map(r -> r.text("id")).distinct().count());
        assertEquals("40.00", api.get("/api/accounts/" + accountId).text("creditBalance"));
        assertEquals(25, api.get(path).json().size());
        LedgerAssertions.assertConsistent(api, accountId);
    }

    @Test
    void parallelPlanChangesSerializeAndParallelReplaysApplyOnce() throws Exception {
        String pro = createPlan("CP_PRO_" + suffix, "40.00", 1000);
        String ent = createPlan("CP_ENT_" + suffix, "100.00", 1000);
        Subscribed s = subscribe("cp-" + suffix, pro, 2, "2027-03-01");
        grant(s.accountId, "big", "100000.00");
        String path = "/api/subscriptions/" + s.subscriptionId + "/plan-change";
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            String body = changeBody("chg-" + i, i % 2 == 0 ? ent : pro, 1 + (i % 5), "2027-03-17T10:00:00Z");
            calls.add(() -> api.post(path, body));
        }
        for (int i = 0; i < 8; i++) {
            calls.add(() -> api.post(path, changeBody("same", ent, 7, "2027-03-17T10:00:00Z")));
        }

        List<Reply> replies = ApiClient.concurrently(calls);

        for (Reply reply : replies.subList(0, 16)) {
            assertTrue(reply.status() == 201
                    || (reply.status() == 422 && "NO_EFFECTIVE_CHANGE".equals(reply.error())), reply.json()::toString);
        }
        List<Reply> same = replies.subList(16, 24);
        assertEquals(1L, same.stream().filter(r -> r.status() == 201).count());
        assertEquals(7L, same.stream().filter(r -> r.status() == 200 && r.json().get("replayed").asBoolean()).count());
        assertEquals(1L, same.stream().map(r -> r.text("id")).distinct().count());

        long applied = replies.stream().filter(r -> r.status() == 201).count();
        JsonNode history = api.get("/api/subscriptions/" + s.subscriptionId + "/plan-changes").json();
        assertEquals(applied, history.size());
        assertChainedHistory(s, pro, 2, history);
        assertEquals(applied, countEvents("SUBSCRIPTION", s.subscriptionId, "SUBSCRIPTION_PLAN_CHANGED"));
        assertChangesSettled(s.accountId, history);
        LedgerAssertions.assertConsistent(api, s.accountId);
    }

    @Test
    void mixedParallelOperationsKeepInvoicesAndBalanceInSync() throws Exception {
        String pro = createPlan("MX_PRO_" + suffix, "40.00", 100);
        String ent = createPlan("MX_ENT_" + suffix, "100.00", 500);
        Subscribed s = subscribe("mx-" + suffix, pro, 2, "2025-01-01");
        api.post("/api/subscriptions/" + s.subscriptionId + "/usage",
                "{\"idempotencyKey\":\"u1\",\"metric\":\"API\",\"units\":300,\"recordedAt\":\"2025-01-10T00:00:00Z\"}");
        grant(s.accountId, "seed", "30.00");
        String base = "/api/subscriptions/" + s.subscriptionId;
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            calls.add(() -> api.post(base + "/close-period", ""));
        }
        for (int i = 0; i < 4; i++) {
            String body = changeBody("mx-" + i, ent, 3, "2025-01-20T00:00:00Z");
            calls.add(() -> api.post(base + "/plan-change", body));
        }
        for (int i = 0; i < 4; i++) {
            String body = grantBody("top-" + i, "5.00");
            calls.add(() -> api.post("/api/accounts/" + s.accountId + "/credits", body));
        }

        List<Reply> replies = ApiClient.concurrently(calls);

        assertTrue(replies.subList(0, 3).stream().allMatch(r -> r.status() == 200), "closes serialize, none is lost");
        for (Reply reply : replies.subList(3, 7)) {
            assertTrue(reply.status() == 201 || (reply.status() == 422 && Set.of("UNPAID_INVOICE_EXISTS",
                    "CHANGE_OUTSIDE_PERIOD").contains(reply.error())), reply.json()::toString);
        }
        assertTrue(replies.subList(7, 11).stream().allMatch(r -> r.status() == 201));
        JsonNode history = api.get(base + "/plan-changes").json();
        assertEquals(replies.subList(3, 7).stream().filter(r -> r.status() == 201).count(), history.size());
        assertEquals(history.size(), countEvents("SUBSCRIPTION", s.subscriptionId, "SUBSCRIPTION_PLAN_CHANGED"));
        assertEquals(3L, countEvents("SUBSCRIPTION", s.subscriptionId, "PERIOD_CLOSED"));
        assertEquals("2025-04-01", api.get(base).text("periodStart"));
        for (JsonNode change : history) {
            JsonNode invoiceId = change.get("prorationInvoiceId");
            if (!invoiceId.isNull()) {
                Reply invoice = api.get("/api/invoices/" + invoiceId.asString());
                assertEquals(change.get("creditApplied").asString(), invoice.text("creditApplied"));
            }
        }
        LedgerAssertions.assertConsistent(api, s.accountId);

        List<String> open = new ArrayList<>();
        for (JsonNode invoice : api.get("/api/accounts/" + s.accountId + "/invoices").json()) {
            if ("OPEN".equals(invoice.get("status").asString())) {
                open.add(invoice.get("id").asString());
            }
        }
        assertTrue(!open.isEmpty(), "scenario leaves open invoices to settle");
        List<Callable<Reply>> settle = new ArrayList<>();
        for (String id : open) {
            settle.add(() -> api.post("/api/invoices/" + id + "/pay", ""));
            settle.add(() -> api.post("/api/invoices/" + id + "/void", ""));
        }
        List<Reply> settled = ApiClient.concurrently(settle);
        for (int i = 0; i < settled.size(); i += 2) {
            List<Reply> pair = settled.subList(i, i + 2);
            assertEquals(1L, pair.stream().filter(r -> r.status() == 200).count());
            assertEquals(1L, pair.stream().filter(r -> r.status() == 422 && "INVOICE_NOT_OPEN".equals(r.error())).count());
        }
        LedgerAssertions.assertConsistent(api, s.accountId);
    }

    @Test
    void planChangeLosingAVersionRaceLeavesNoTrace() throws Exception {
        String pro = createPlan("VR_PRO_" + suffix, "40.00", 100);
        String ent = createPlan("VR_ENT_" + suffix, "100.00", 500);
        for (int round = 0; round < 6; round++) {
            Subscribed s = subscribe("vr-" + round + "-" + suffix, pro, 2, "2027-03-01");
            grant(s.accountId, "g", "20.00");
            String base = "/api/subscriptions/" + s.subscriptionId;
            String body = changeBody("chg", ent, 4, "2027-03-17T10:00:00Z");

            List<Reply> replies = ApiClient.concurrently(List.of(
                    () -> api.post(base + "/plan-change", body),
                    () -> api.post(base + "/pause", "")));

            Reply change = replies.get(0);
            Reply pause = replies.get(1);
            assertTrue(Set.of(200, 409).contains(pause.status()), pause.json()::toString);
            JsonNode history = api.get(base + "/plan-changes").json();
            JsonNode invoices = api.get("/api/accounts/" + s.accountId + "/invoices").json();
            if (change.status() == 201) {
                assertEquals(1, history.size());
                assertEquals(2, invoices.size());
                assertEquals("20.00", api.get("/api/invoices/" + change.text("prorationInvoiceId")).text("creditApplied"));
                assertEquals("0.00", api.get("/api/accounts/" + s.accountId).text("creditBalance"));
            } else {
                assertTrue(Set.of("CONCURRENT_MODIFICATION", "SUBSCRIPTION_NOT_ACTIVE").contains(change.error()),
                        change.json()::toString);
                assertEquals(0, history.size());
                assertEquals(1, invoices.size());
                assertEquals("20.00", api.get("/api/accounts/" + s.accountId).text("creditBalance"));
                assertEquals(pro, api.get(base).text("planCode"));
            }
            Reply current = api.get(base);
            assertEquals(change.status() == 201 ? ent : pro, current.text("planCode"));
            assertEquals(pause.status() == 200 ? "PAUSED" : "ACTIVE", current.text("status"));
            LedgerAssertions.assertConsistent(api, s.accountId);
        }
    }

    @Test
    void parallelPayAndVoidSettleEachInvoiceExactlyOnce() throws Exception {
        String pro = createPlan("PV_PRO_" + suffix, "40.00", 100);
        List<String> accounts = new ArrayList<>();
        List<Callable<Reply>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String accountId = createAccount("pv-" + i + "-" + suffix);
            grant(accountId, "g", "10.00");
            Reply sub = api.post("/api/subscriptions", "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + pro
                    + "\",\"seats\":1,\"startDate\":\"2027-03-01\"}");
            String invoiceId = sub.json().get("initialInvoice").get("id").asString();
            assertEquals("10.00", sub.json().get("initialInvoice").get("creditApplied").asString());
            accounts.add(accountId);
            calls.add(() -> api.post("/api/invoices/" + invoiceId + "/pay", ""));
            calls.add(() -> api.post("/api/invoices/" + invoiceId + "/void", ""));
            calls.add(() -> api.post("/api/invoices/" + invoiceId + "/void", ""));
        }

        List<Reply> replies = ApiClient.concurrently(calls);

        for (int i = 0; i < accounts.size(); i++) {
            List<Reply> race = replies.subList(3 * i, 3 * i + 3);
            assertEquals(1L, race.stream().filter(r -> r.status() == 200).count());
            assertEquals(2L, race.stream().filter(r -> r.status() == 422 && "INVOICE_NOT_OPEN".equals(r.error())).count());
            boolean voided = race.get(0).status() != 200;
            assertEquals(voided ? "10.00" : "0.00", api.get("/api/accounts/" + accounts.get(i)).text("creditBalance"));
            LedgerAssertions.assertConsistent(api, accounts.get(i));
        }
    }

    private void assertChainedHistory(Subscribed s, String initialPlan, int initialSeats, JsonNode history) {
        String plan = initialPlan;
        int seats = initialSeats;
        for (JsonNode change : history) {
            assertEquals(plan, change.get("fromPlanCode").asString());
            assertEquals(seats, change.get("fromSeats").asInt());
            plan = change.get("toPlanCode").asString();
            seats = change.get("toSeats").asInt();
        }
        Reply current = api.get("/api/subscriptions/" + s.subscriptionId);
        assertEquals(plan, current.text("planCode"));
        assertEquals(seats, current.json().get("seats").asInt());
    }

    private void assertChangesSettled(String accountId, JsonNode history) {
        JsonNode journal = api.get("/api/accounts/" + accountId + "/credits").json();
        for (JsonNode change : history) {
            BigDecimal net = new BigDecimal(change.get("netAmount").asString());
            JsonNode invoiceId = change.get("prorationInvoiceId");
            assertEquals(net.signum() > 0, !invoiceId.isNull());
            if (net.signum() > 0) {
                Reply invoice = api.get("/api/invoices/" + invoiceId.asString());
                assertEquals("PAID", invoice.text("status"));
                assertEquals(0, net.compareTo(invoice.money("subtotal")));
                assertEquals(0, net.compareTo(invoice.money("creditApplied")));
            }
            long earned = 0;
            for (JsonNode entry : journal) {
                if ("PLAN_CHANGE_CREDIT".equals(entry.get("type").asString())
                        && change.get("id").asString().equals(entry.get("referenceId").asString())) {
                    earned++;
                    assertEquals(change.get("creditAdded").asString(), entry.get("amount").asString());
                }
            }
            assertEquals(net.signum() < 0 ? 1L : 0L, earned);
        }
    }

    private long countEvents(String entityType, String entityId, String eventType) {
        long count = 0;
        for (JsonNode event : api.get("/api/audit-events?entityType=" + entityType + "&entityId=" + entityId).json()) {
            if (eventType.equals(event.get("eventType").asString())) {
                count++;
            }
        }
        return count;
    }

    private String createPlan(String code, String basePrice, long includedUnits) {
        Reply plan = api.post("/api/plans", "{\"code\":\"" + code + "\",\"name\":\"" + code + "\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"" + basePrice + "\",\"includedUnits\":" + includedUnits
                + ",\"overageUnitPrice\":\"0.20\"}");
        assertEquals(201, plan.status());
        return plan.text("code");
    }

    private String createAccount(String externalRef) {
        Reply account = api.post("/api/accounts", "{\"externalRef\":\"" + externalRef + "\",\"name\":\"Org\"}");
        assertEquals(201, account.status());
        return account.text("id");
    }

    private Subscribed subscribe(String externalRef, String planCode, int seats, String startDate) {
        String accountId = createAccount(externalRef);
        Reply sub = api.post("/api/subscriptions", "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + planCode
                + "\",\"seats\":" + seats + ",\"startDate\":\"" + startDate + "\"}");
        assertEquals(201, sub.status());
        assertEquals(200, api.post("/api/invoices/" + sub.json().get("initialInvoice").get("id").asString() + "/pay", "")
                .status());
        return new Subscribed(accountId, sub.json().get("subscription").get("id").asString());
    }

    private void grant(String accountId, String key, String amount) {
        assertEquals(201, api.post("/api/accounts/" + accountId + "/credits", grantBody(key, amount)).status());
    }

    private static String grantBody(String key, String amount) {
        return "{\"idempotencyKey\":\"" + key + "\",\"amount\":\"" + amount + "\",\"reason\":\"load test\"}";
    }

    private static String changeBody(String key, String planCode, int seats, String effectiveAt) {
        return "{\"idempotencyKey\":\"" + key + "\",\"targetPlanCode\":\"" + planCode + "\",\"targetSeats\":" + seats
                + ",\"effectiveAt\":\"" + effectiveAt + "\"}";
    }

    private record Subscribed(String accountId, String subscriptionId) {
    }
}
