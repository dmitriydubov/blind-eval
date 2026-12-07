package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class CreditServiceTest {

    private final BillingTestFixture fx = new BillingTestFixture();
    private final Account account = fx.accountService.create(new CreateAccountCommand("org-1", "Org One"));

    @Test
    void firstGrantRaisesBalanceJournalsAndAudits() {
        CreditGrantResult result = grant(" grant-1 ", "50", "  SLA compensation  ");

        assertFalse(result.replayed());
        CreditEntry entry = result.entry();
        assertEquals(account.id(), entry.accountId());
        assertEquals(CreditEntryType.GRANT, entry.type());
        assertEquals("50.00", entry.amount().toString());
        assertEquals("50.00", entry.balanceAfter().toString());
        assertEquals(Optional.empty(), entry.referenceId());
        assertEquals("SLA compensation", entry.reason());
        assertEquals(Optional.of("grant-1"), entry.idempotencyKey());
        assertEquals(Instant.parse("2027-03-10T12:00:00Z"), entry.createdAt());
        assertEquals("50.00", balance());
        assertEquals(List.of(entry), fx.creditService.history(account.id()));
        AuditEvent event = lastAccountEvent();
        assertEquals("CREDITS_GRANTED", event.eventType());
        assertEquals("amount=50.00,balanceAfter=50.00", event.payload());
    }

    @Test
    void matchingReplayReturnsStoredEntryWithoutChangingAnything() {
        CreditEntry first = grant("grant-1", "50.00", "SLA compensation").entry();
        fx.setNow(Instant.parse("2027-03-10T13:00:00Z"));
        grant("grant-2", "20.00", "Bonus");
        int events = accountEvents().size();

        CreditGrantResult replay = grant("grant-1", "5E+1", " SLA compensation ");

        assertTrue(replay.replayed());
        assertEquals(first, replay.entry());
        assertEquals("70.00", balance());
        assertEquals(events, accountEvents().size());
        assertEquals(2, fx.creditService.history(account.id()).size());
    }

    @Test
    void replayWithAnotherAmountOrReasonConflictsOnTheKey() {
        grant("grant-1", "50.00", "SLA compensation");
        assertRefused("IDEMPOTENCY_CONFLICT", "grant-1", () -> grant("grant-1", "50.01", "SLA compensation"));
        assertRefused("IDEMPOTENCY_CONFLICT", "grant-1", () -> grant("grant-1", "50.00", "sla compensation"));
        assertRefused("IDEMPOTENCY_CONFLICT", "grant-1", () -> grant("grant-1", "50.00", "SLA  compensation"));
        assertRefused("VALIDATION", "amount", () -> grant("grant-1", "0.00", "SLA compensation"));
        assertEquals("50.00", balance());
        assertEquals(1, fx.creditService.history(account.id()).size());
    }

    @Test
    void suspendedOrganizationKeepsReplaysButRefusesNewGrants() {
        grant("grant-1", "35.50", "SLA compensation");
        fx.accountService.suspend(account.id());

        assertTrue(grant("grant-1", "35.50", "SLA compensation").replayed());
        assertRefused("IDEMPOTENCY_CONFLICT", "grant-1", () -> grant("grant-1", "35.50", "Other reason"));
        assertRefused("ACCOUNT_SUSPENDED", account.id(), () -> grant("grant-2", "35.50", "SLA compensation"));
        assertEquals("35.50", balance());
        assertEquals(1, fx.creditService.history(account.id()).size());
    }

    @Test
    void validatesFieldsInOrderBeforeLookingUpTheOrganization() {
        assertRefused("VALIDATION", "idempotencyKey",
                () -> fx.creditService.grant(new GrantCreditCommand("acc-404", null, null, null)));
        assertRefused("VALIDATION", "amount",
                () -> fx.creditService.grant(new GrantCreditCommand("acc-404", "grant-1", "-1.00", null)));
        assertRefused("VALIDATION", "reason",
                () -> fx.creditService.grant(new GrantCreditCommand("acc-404", "grant-1", "1.00", "   ")));
        assertRefused("NOT_FOUND", "acc-404",
                () -> fx.creditService.grant(new GrantCreditCommand("acc-404", "grant-1", "1.00", "Reason")));
        assertRefused("NOT_FOUND", "-acc",
                () -> fx.creditService.grant(new GrantCreditCommand("-acc", "grant-1", "1.00", "Reason")));
        assertRefused("NOT_FOUND", "-acc", () -> fx.creditService.history("-acc"));
        assertRefused("NOT_FOUND", "acc-404", () -> fx.creditService.history("acc-404"));
    }

    @Test
    void grantAfterSpendingStartsFromTheCurrentBalance() {
        fx.planService.create(new CreatePlanCommand("PLAN_A", "Plan A", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        grant("grant-1", "100.00", "Initial credit");
        fx.subscriptionService.create(new CreateSubscriptionCommand(account.id(), "PLAN_A", 2, "2027-03-01"));

        CreditEntry second = grant("grant-2", "5.00", "Top up").entry();

        assertEquals("15.00", second.balanceAfter().toString());
        assertEquals(List.of(CreditEntryType.GRANT, CreditEntryType.INVOICE_APPLIED, CreditEntryType.GRANT),
                fx.creditService.history(account.id()).stream().map(CreditEntry::type).toList());
    }

    @Test
    void sameKeyIsIndependentPerOrganizationAndCaseSensitive() {
        Account other = fx.accountService.create(new CreateAccountCommand("org-2", "Org Two"));
        grant("grant-1", "10.00", "SLA compensation");
        fx.creditService.grant(new GrantCreditCommand(other.id(), "grant-1", "20.00", "SLA compensation"));
        assertFalse(grant("GRANT-1", "30.00", "SLA compensation").replayed());
        assertEquals("40.00", balance());
        assertEquals("20.00", fx.accountService.getById(other.id()).creditBalance().toString());
    }

    private CreditGrantResult grant(String key, String amount, String reason) {
        return fx.creditService.grant(new GrantCreditCommand(account.id(), key, amount, reason));
    }

    private String balance() {
        return fx.accountService.getById(account.id()).creditBalance().toString();
    }

    private List<AuditEvent> accountEvents() {
        return fx.auditService.listByEntity("ACCOUNT", account.id());
    }

    private AuditEvent lastAccountEvent() {
        List<AuditEvent> events = accountEvents();
        return events.get(events.size() - 1);
    }

    static void assertRefused(String code, String detail, Runnable call) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(code, ex.code());
        assertEquals(detail, ex.detail());
    }
}
