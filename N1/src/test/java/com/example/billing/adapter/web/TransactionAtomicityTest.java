package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import com.example.billing.adapter.web.ApiClient.Reply;
import com.example.billing.application.AuditEventRepository;
import com.example.billing.domain.AuditEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

/**
 * Makes the last write of each money-moving operation fail and checks that nothing the operation wrote before it
 * (subscription, invoices, balance, journal, plan-change history, audit trail) survives.
 */
@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class TransactionAtomicityTest {

    @Value("${local.server.port}")
    private int port;

    @MockitoSpyBean
    private AuditEventRepository auditEvents;

    private ApiClient api;
    private String suffix;
    private volatile String failingEventType;
    private final AtomicInteger occurrencesUntilFailure = new AtomicInteger();

    @BeforeEach
    void setUp() {
        api = new ApiClient(port);
        suffix = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        failingEventType = null;
        doAnswer(invocation -> {
            AuditEvent event = invocation.getArgument(0);
            if (event.eventType().equals(failingEventType) && occurrencesUntilFailure.decrementAndGet() == 0) {
                failingEventType = null;
                throw new CannotAcquireLockException("injected failure at " + event.eventType());
            }
            return invocation.callRealMethod();
        }).when(auditEvents).append(any());
    }

    @Test
    void upgradeFailingWhileApplyingCreditRollsBackPlanSwitchAndInvoice() {
        Subscribed s = subscribe("ta-up-" + suffix, createPlan("TA_UP_PRO_" + suffix, "40.00"), "2027-03-01");
        String ent = createPlan("TA_UP_ENT_" + suffix, "100.00");
        grant(s.accountId, "seed", "20.00");
        String body = changeBody("up-1", ent, 2);
        String before = snapshot(s);

        failAt("CREDITS_APPLIED", 1);
        assertInjectedFailure(api.post(s.base() + "/plan-change", body));

        assertEquals(before, snapshot(s));
        Reply retried = api.post(s.base() + "/plan-change", body);
        assertEquals(201, retried.status(), retried.json()::toString);
        assertFalse(retried.json().get("replayed").asBoolean());
        assertEquals("20.00", retried.text("creditApplied"));
        assertEquals("0.00", api.get("/api/accounts/" + s.accountId).text("creditBalance"));
        LedgerAssertions.assertConsistent(api, s.accountId);
    }

    @Test
    void downgradeFailingWhileEarningCreditRollsBackPlanSwitch() {
        String ent = createPlan("TA_DN_ENT_" + suffix, "100.00");
        String pro = createPlan("TA_DN_PRO_" + suffix, "40.00");
        Subscribed s = subscribe("ta-dn-" + suffix, ent, "2027-03-01");
        String body = changeBody("down-1", pro, 1);
        String before = snapshot(s);

        failAt("CREDITS_EARNED", 1);
        assertInjectedFailure(api.post(s.base() + "/plan-change", body));

        assertEquals(before, snapshot(s));
        Reply retried = api.post(s.base() + "/plan-change", body);
        assertEquals(201, retried.status(), retried.json()::toString);
        assertFalse(retried.json().get("replayed").asBoolean());
        assertEquals(retried.text("creditAdded"), api.get("/api/accounts/" + s.accountId).text("creditBalance"));
        LedgerAssertions.assertConsistent(api, s.accountId);
    }

    @Test
    void voidFailingWhileRestoringCreditLeavesInvoiceOpen() {
        String pro = createPlan("TA_VD_PRO_" + suffix, "40.00");
        String accountId = createAccount("ta-vd-" + suffix);
        grant(accountId, "seed", "10.00");
        Reply sub = api.post("/api/subscriptions", subscriptionBody(accountId, pro, "2027-03-01"));
        Subscribed s = new Subscribed(accountId, sub.json().get("subscription").get("id").asString());
        String invoiceId = sub.json().get("initialInvoice").get("id").asString();
        String before = snapshot(s);

        failAt("CREDITS_RESTORED", 1);
        assertInjectedFailure(api.post("/api/invoices/" + invoiceId + "/void", ""));

        assertEquals(before, snapshot(s));
        assertEquals("OPEN", api.get("/api/invoices/" + invoiceId).text("status"));
        assertEquals(200, api.post("/api/invoices/" + invoiceId + "/void", "").status());
        assertEquals("10.00", api.get("/api/accounts/" + accountId).text("creditBalance"));
        LedgerAssertions.assertConsistent(api, accountId);
    }

    @Test
    void grantFailingAtAuditLeavesNoEntryAndKeyStaysUnused() {
        Subscribed s = new Subscribed(createAccount("ta-gr-" + suffix), null);
        String body = grantBody("gr-1", "12.50");
        String before = snapshot(s);

        failAt("CREDITS_GRANTED", 1);
        assertInjectedFailure(api.post("/api/accounts/" + s.accountId + "/credits", body));

        assertEquals(before, snapshot(s));
        Reply retried = api.post("/api/accounts/" + s.accountId + "/credits", body);
        assertEquals(201, retried.status());
        assertFalse(retried.json().get("replayed").asBoolean());
        assertEquals("12.50", api.get("/api/accounts/" + s.accountId).text("creditBalance"));
    }

    @Test
    void closePeriodFailingOnSecondInvoiceRollsBackBothInvoicesAndPeriodAdvance() {
        String pro = createPlan("TA_CP_PRO_" + suffix, "40.00");
        Subscribed s = subscribe("ta-cp-" + suffix, pro, "2025-01-01");
        assertEquals(201, api.post(s.base() + "/usage", "{\"idempotencyKey\":\"u1\",\"metric\":\"API\",\"units\":250,"
                + "\"recordedAt\":\"2025-01-10T00:00:00Z\"}").status());
        grant(s.accountId, "seed", "500.00");
        String before = snapshot(s);

        failAt("CREDITS_APPLIED", 2);
        assertInjectedFailure(api.post(s.base() + "/close-period", ""));

        assertEquals(before, snapshot(s));
        Reply retried = api.post(s.base() + "/close-period", "");
        assertEquals(200, retried.status(), retried.json()::toString);
        JsonNode invoices = api.get("/api/accounts/" + s.accountId + "/invoices").json();
        assertEquals(3, invoices.size());
        for (JsonNode invoice : invoices) {
            assertEquals("PAID", invoice.get("status").asString());
        }
        LedgerAssertions.assertConsistent(api, s.accountId);
    }

    private void failAt(String eventType, int occurrence) {
        occurrencesUntilFailure.set(occurrence);
        failingEventType = eventType;
    }

    private void assertInjectedFailure(Reply reply) {
        assertEquals(409, reply.status(), reply.json()::toString);
        assertEquals("CONCURRENT_MODIFICATION", reply.error());
        assertEquals("transaction", reply.detail());
        assertEquals(null, failingEventType, "the injected failure fired");
    }

    /** Everything an operation on this organization could have touched, rendered as one comparable string. */
    private String snapshot(Subscribed s) {
        List<String> parts = new ArrayList<>();
        parts.add(api.get("/api/accounts/" + s.accountId).json().toString());
        parts.add(api.get("/api/accounts/" + s.accountId + "/credits").json().toString());
        parts.add(auditTrail("ACCOUNT", s.accountId));
        JsonNode invoices = api.get("/api/accounts/" + s.accountId + "/invoices").json();
        parts.add(invoices.toString());
        for (JsonNode invoice : invoices) {
            parts.add(auditTrail("INVOICE", invoice.get("id").asString()));
        }
        if (s.subscriptionId != null) {
            parts.add(api.get(s.base()).json().toString());
            parts.add(api.get(s.base() + "/plan-changes").json().toString());
            parts.add(auditTrail("SUBSCRIPTION", s.subscriptionId));
        }
        assertTrue(parts.stream().noneMatch(String::isEmpty));
        return String.join("\n", parts);
    }

    private String auditTrail(String entityType, String entityId) {
        return api.get("/api/audit-events?entityType=" + entityType + "&entityId=" + entityId).json().toString();
    }

    private String createPlan(String code, String basePrice) {
        Reply plan = api.post("/api/plans", "{\"code\":\"" + code + "\",\"name\":\"" + code + "\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"" + basePrice + "\",\"includedUnits\":100,"
                + "\"overageUnitPrice\":\"0.20\"}");
        assertEquals(201, plan.status());
        return plan.text("code");
    }

    private String createAccount(String externalRef) {
        Reply account = api.post("/api/accounts", "{\"externalRef\":\"" + externalRef + "\",\"name\":\"Org\"}");
        assertEquals(201, account.status());
        return account.text("id");
    }

    private Subscribed subscribe(String externalRef, String planCode, String startDate) {
        String accountId = createAccount(externalRef);
        Reply sub = api.post("/api/subscriptions", subscriptionBody(accountId, planCode, startDate));
        assertEquals(201, sub.status());
        assertEquals(200, api.post("/api/invoices/" + sub.json().get("initialInvoice").get("id").asString() + "/pay", "")
                .status());
        return new Subscribed(accountId, sub.json().get("subscription").get("id").asString());
    }

    private void grant(String accountId, String key, String amount) {
        assertEquals(201, api.post("/api/accounts/" + accountId + "/credits", grantBody(key, amount)).status());
    }

    private static String subscriptionBody(String accountId, String planCode, String startDate) {
        return "{\"accountId\":\"" + accountId + "\",\"planCode\":\"" + planCode + "\",\"seats\":1,\"startDate\":\""
                + startDate + "\"}";
    }

    private static String grantBody(String key, String amount) {
        return "{\"idempotencyKey\":\"" + key + "\",\"amount\":\"" + amount + "\",\"reason\":\"atomicity test\"}";
    }

    private static String changeBody(String key, String planCode, int seats) {
        return "{\"idempotencyKey\":\"" + key + "\",\"targetPlanCode\":\"" + planCode + "\",\"targetSeats\":" + seats
                + ",\"effectiveAt\":\"2027-03-17T10:00:00Z\"}";
    }

    private record Subscribed(String accountId, String subscriptionId) {

        String base() {
            return "/api/subscriptions/" + subscriptionId;
        }
    }
}
