package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class CreditServiceTest {

    private static final Instant NOW = Instant.parse("2027-03-10T12:00:00Z");

    @Test
    void grantsCreditJournalsItAndAudits() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-c1", "Credit Org"));
        assertEquals(Money.ZERO, account.creditBalance());

        CreditGrantResult first = fx.creditService.grant(
                new GrantCreditCommand(account.id(), " grant-1 ", "50", "  SLA compensation "));

        assertFalse(first.replayed());
        CreditEntry entry = first.entry();
        assertEquals(account.id(), entry.accountId());
        assertEquals(CreditEntryType.GRANT, entry.type());
        assertEquals(Money.parse("50.00"), entry.amount());
        assertEquals(Money.parse("50.00"), entry.balanceAfter());
        assertNull(entry.referenceId());
        assertEquals("SLA compensation", entry.reason());
        assertEquals("grant-1", entry.idempotencyKey());
        assertEquals(NOW, entry.createdAt());
        assertEquals(Money.parse("50.00"), fx.balanceOf(account.id()));

        CreditGrantResult second = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-2", "30.25", "Goodwill"));
        assertEquals(Money.parse("80.25"), second.entry().balanceAfter());
        assertEquals(Money.parse("80.25"), fx.balanceOf(account.id()));

        List<AuditEvent> events = fx.auditService.listByEntity("ACCOUNT", account.id());
        assertEquals(List.of("ACCOUNT_CREATED", "CREDITS_GRANTED", "CREDITS_GRANTED"),
                events.stream().map(AuditEvent::eventType).toList());
        assertEquals("entryId=" + entry.id() + ",type=GRANT,amount=50.00,balanceAfter=50.00", events.get(1).payload());
    }

    @Test
    void replaysSameGrantAndRejectsConflictingReuseOfKey() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-c2", "Replay Org"));
        CreditEntry original = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50.00", "SLA compensation")).entry();
        fx.grant(account.id(), "grant-2", "10.00");

        CreditGrantResult replay = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50", " SLA compensation  "));
        assertTrue(replay.replayed());
        assertEquals(original, replay.entry());
        assertEquals(Money.parse("50.00"), replay.entry().balanceAfter());
        assertEquals(Money.parse("60.00"), fx.balanceOf(account.id()));
        assertEquals(2, fx.creditService.listByAccount(account.id()).size());

        BillingException amountConflict = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50.01", "SLA compensation")));
        assertEquals(BillingException.Kind.CONFLICT, amountConflict.kind());
        assertEquals("IDEMPOTENCY_CONFLICT", amountConflict.code());
        assertEquals("grant-1", amountConflict.detail());

        BillingException reasonConflict = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "grant-1", "50.00", "Other reason")));
        assertEquals("IDEMPOTENCY_CONFLICT", reasonConflict.code());
        assertEquals(Money.parse("60.00"), fx.balanceOf(account.id()));
        assertEquals(3, fx.auditService.listByEntity("ACCOUNT", account.id()).size());
    }

    @Test
    void validatesFieldsInOrderBeforeLookingUpTheAccount() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-c3", "Validation Org"));
        String id = account.id();

        assertInvalid(fx, new GrantCreditCommand("missing", null, null, null), "idempotencyKey");
        assertInvalid(fx, new GrantCreditCommand(id, "k".repeat(65), "1.00", "ok"), "idempotencyKey");
        assertInvalid(fx, new GrantCreditCommand(id, "bad key", "1.00", "ok"), "idempotencyKey");
        assertInvalid(fx, new GrantCreditCommand("missing", "k1", null, null), "amount");
        assertInvalid(fx, new GrantCreditCommand(id, "k1", "0.00", "ok"), "amount");
        assertInvalid(fx, new GrantCreditCommand(id, "k1", "-5.00", "ok"), "amount");
        assertInvalid(fx, new GrantCreditCommand(id, "k1", "1.001", "ok"), "amount");
        assertInvalid(fx, new GrantCreditCommand(id, "k1", "ten", "ok"), "amount");
        assertInvalid(fx, new GrantCreditCommand("missing", "k1", "1.00", "   "), "reason");
        assertInvalid(fx, new GrantCreditCommand(id, "k1", "1.00", null), "reason");
        assertInvalid(fx, new GrantCreditCommand(id, "k1", "1.00", "r".repeat(201)), "reason");

        CreditEntry longest = fx.creditService.grant(
                new GrantCreditCommand(id, "k".repeat(64), "0.01", "r".repeat(200))).entry();
        assertEquals(Money.parse("0.01"), longest.amount());

        BillingException missing = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand("missing", "k1", "1.00", "ok")));
        assertEquals(BillingException.Kind.NOT_FOUND, missing.kind());
        assertEquals("missing", missing.detail());
        assertEquals(Money.parse("0.01"), fx.balanceOf(id));
    }

    @Test
    void refusesNewGrantsForSuspendedAccountsButStillReplays() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-c4", "Suspended Org"));
        fx.grant(account.id(), "before", "20.00");
        fx.accountService.suspend(account.id());

        BillingException suspended = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "after", "5.00", "test grant")));
        assertEquals(BillingException.Kind.UNPROCESSABLE, suspended.kind());
        assertEquals("ACCOUNT_SUSPENDED", suspended.code());
        assertEquals(account.id(), suspended.detail());

        CreditGrantResult replay = fx.creditService.grant(
                new GrantCreditCommand(account.id(), "before", "20.00", "test grant"));
        assertTrue(replay.replayed());

        BillingException conflict = assertThrows(BillingException.class, () -> fx.creditService.grant(
                new GrantCreditCommand(account.id(), "before", "21.00", "test grant")));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());

        assertEquals(Money.parse("20.00"), fx.balanceOf(account.id()));
        assertEquals(1, fx.creditService.listByAccount(account.id()).size());
        assertEquals(Money.parse("20.00"), fx.accountService.activate(account.id()).creditBalance());
    }

    @Test
    void listsMovementsAndRejectsUnknownAccounts() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-c5", "List Org"));
        assertTrue(fx.creditService.listByAccount(account.id()).isEmpty());
        fx.grant(account.id(), "g1", "1.00");
        fx.grant(account.id(), "g2", "2.00");

        List<CreditEntry> entries = fx.creditService.listByAccount(account.id());
        assertEquals(List.of("g1", "g2"), entries.stream().map(CreditEntry::idempotencyKey).toList());

        BillingException missing = assertThrows(BillingException.class, () -> fx.creditService.listByAccount("nope"));
        assertEquals(BillingException.Kind.NOT_FOUND, missing.kind());
    }

    @Test
    void failsWithoutSideEffectsWhenBalanceChangedConcurrentlyOrWouldOverflowStorage() {
        BillingTestFixture fx = new BillingTestFixture();
        Account account = fx.accountService.create(new CreateAccountCommand("org-c6", "Race Org"));

        fx.setForceCreditBalanceConflict(true);
        BillingException race = assertThrows(BillingException.class, () -> fx.grant(account.id(), "g1", "5.00"));
        assertEquals(BillingException.Kind.CONFLICT, race.kind());
        assertEquals("CONCURRENT_MODIFICATION", race.code());
        assertEquals(account.id(), race.detail());
        fx.setForceCreditBalanceConflict(false);
        assertEquals(Money.ZERO, fx.balanceOf(account.id()));
        assertTrue(fx.creditService.listByAccount(account.id()).isEmpty());

        assertEquals(Money.MAX_STORABLE, fx.grant(account.id(), "max", "999999999999.99"));
        BillingException overflow = assertThrows(BillingException.class, () -> fx.grant(account.id(), "more", "0.01"));
        assertEquals(BillingException.Kind.UNPROCESSABLE, overflow.kind());
        assertEquals("CREDIT_BALANCE_LIMIT_EXCEEDED", overflow.code());
        assertEquals(account.id(), overflow.detail());
        assertEquals(Money.MAX_STORABLE, fx.balanceOf(account.id()));
    }

    @Test
    void appliesCreditToInitialInvoicePartiallyOrFully() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account partialOrg = fx.accountService.create(new CreateAccountCommand("org-p", "Partial"));
        Account fullOrg = fx.accountService.create(new CreateAccountCommand("org-f", "Full"));
        Account noCreditOrg = fx.accountService.create(new CreateAccountCommand("org-n", "None"));
        fx.grant(partialOrg.id(), "g", "50.00");
        fx.grant(fullOrg.id(), "g", "200.00");

        Invoice partial = fx.subscriptionService.create(
                new CreateSubscriptionCommand(partialOrg.id(), "PRO", 2, "2027-03-01")).initialInvoice();
        assertEquals(Money.parse("80.00"), partial.subtotal());
        assertEquals(Money.parse("50.00"), partial.creditApplied());
        assertEquals(Money.parse("30.00"), partial.total());
        assertEquals(InvoiceStatus.OPEN, partial.status());
        assertNull(partial.paidAt());
        assertEquals(partial, fx.invoiceService.getById(partial.id()));
        assertEquals(Money.ZERO, fx.balanceOf(partialOrg.id()));
        CreditEntry applied = fx.creditService.listByAccount(partialOrg.id()).get(1);
        assertEquals(CreditEntryType.INVOICE_APPLIED, applied.type());
        assertEquals(Money.parse("50.00"), applied.amount());
        assertEquals(Money.ZERO, applied.balanceAfter());
        assertEquals(partial.id(), applied.referenceId());
        assertEquals("Applied to invoice " + partial.id(), applied.reason());
        assertNull(applied.idempotencyKey());
        List<AuditEvent> accountEvents = fx.auditService.listByEntity("ACCOUNT", partialOrg.id());
        AuditEvent appliedEvent = accountEvents.get(accountEvents.size() - 1);
        assertEquals("CREDITS_APPLIED", appliedEvent.eventType());
        assertEquals("entryId=" + applied.id() + ",type=INVOICE_APPLIED,amount=50.00,balanceAfter=0.00,referenceId="
                + partial.id(), appliedEvent.payload());
        assertEquals("kind=RECURRING,total=30.00",
                fx.auditService.listByEntity("INVOICE", partial.id()).get(0).payload());

        Invoice full = fx.subscriptionService.create(
                new CreateSubscriptionCommand(fullOrg.id(), "PRO", 2, "2027-03-01")).initialInvoice();
        assertEquals(Money.parse("80.00"), full.creditApplied());
        assertEquals(Money.ZERO, full.total());
        assertEquals(InvoiceStatus.PAID, full.status());
        assertEquals(full.issuedAt(), full.paidAt());
        assertEquals(NOW, full.paidAt());
        assertEquals(Money.parse("120.00"), fx.balanceOf(fullOrg.id()));
        assertEquals(1, fx.auditService.listByEntity("INVOICE", full.id()).size());

        Invoice unpaid = fx.subscriptionService.create(
                new CreateSubscriptionCommand(noCreditOrg.id(), "PRO", 1, "2027-03-01")).initialInvoice();
        assertEquals(Money.ZERO, unpaid.creditApplied());
        assertEquals(Money.parse("40.00"), unpaid.total());
        assertEquals(InvoiceStatus.OPEN, unpaid.status());
        assertTrue(fx.creditService.listByAccount(noCreditOrg.id()).isEmpty());
        assertEquals(1, fx.auditService.listByEntity("ACCOUNT", noCreditOrg.id()).size());
    }

    @Test
    void appliesCreditToOverageBeforeRenewalWhenClosingPeriod() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-close", "Close Org"));
        Subscription sub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 2, "2027-03-01")).subscription();
        Invoice initial = fx.invoiceService.listByAccount(account.id()).get(0);
        fx.invoiceService.pay(initial.id());
        fx.usageService.record(new RecordUsageCommand(sub.id(), "u1", "API", 250L, "2027-03-20T12:00:00Z"));
        fx.grant(account.id(), "g", "15.00");
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));

        PeriodCloseResult closed = fx.invoiceService.closePeriod(sub.id());

        Invoice overage = closed.overageInvoice().orElseThrow();
        assertEquals(Money.parse("10.00"), overage.subtotal());
        assertEquals(Money.parse("10.00"), overage.creditApplied());
        assertEquals(Money.ZERO, overage.total());
        assertEquals(InvoiceStatus.PAID, overage.status());
        assertEquals(Instant.parse("2027-04-01T00:00:00Z"), overage.paidAt());

        Invoice renewal = closed.renewalInvoice();
        assertEquals(Money.parse("80.00"), renewal.subtotal());
        assertEquals(Money.parse("5.00"), renewal.creditApplied());
        assertEquals(Money.parse("75.00"), renewal.total());
        assertEquals(InvoiceStatus.OPEN, renewal.status());
        assertEquals(Money.ZERO, fx.balanceOf(account.id()));

        List<CreditEntry> entries = fx.creditService.listByAccount(account.id());
        assertEquals(List.of(overage.id(), renewal.id()),
                entries.subList(1, 3).stream().map(CreditEntry::referenceId).toList());
        assertEquals(List.of(Money.parse("5.00"), Money.ZERO),
                entries.subList(1, 3).stream().map(CreditEntry::balanceAfter).toList());
    }

    @Test
    void settlesZeroPricedOverageWithoutTouchingCredit() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("FREE_OVER", "Free", "STARTER", "MONTHLY", "10.00", 10L, "0.00"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-free", "Free Org"));
        Subscription sub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "FREE_OVER", 1, "2027-03-01")).subscription();
        fx.usageService.record(new RecordUsageCommand(sub.id(), "u1", "API", 50L, "2027-03-20T12:00:00Z"));
        fx.grant(account.id(), "g", "3.00");
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));

        Invoice overage = fx.invoiceService.closePeriod(sub.id()).overageInvoice().orElseThrow();

        assertEquals(InvoiceKind.OVERAGE, overage.kind());
        assertEquals(Money.ZERO, overage.creditApplied());
        assertEquals(Money.ZERO, overage.total());
        assertEquals(InvoiceStatus.PAID, overage.status());
        assertEquals(Money.ZERO, fx.balanceOf(account.id()));
        assertEquals(Money.parse("3.00"), fx.creditService.listByAccount(account.id()).get(1).amount());
    }

    @Test
    void restoresAppliedCreditWhenVoidingAnOpenInvoiceOnly() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-void", "Void Org"));
        fx.grant(account.id(), "g", "30.00");
        Invoice partial = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 2, "2027-03-01")).initialInvoice();
        assertEquals(Money.parse("30.00"), partial.creditApplied());
        assertEquals(Money.ZERO, fx.balanceOf(account.id()));

        Invoice voided = fx.invoiceService.voidInvoice(partial.id());

        assertEquals(InvoiceStatus.VOID, voided.status());
        assertEquals(Money.parse("30.00"), voided.creditApplied());
        assertEquals(Money.parse("30.00"), fx.balanceOf(account.id()));
        CreditEntry restored = fx.creditService.listByAccount(account.id()).get(2);
        assertEquals(CreditEntryType.INVOICE_VOID_RESTORED, restored.type());
        assertEquals(Money.parse("30.00"), restored.amount());
        assertEquals(Money.parse("30.00"), restored.balanceAfter());
        assertEquals(partial.id(), restored.referenceId());
        assertEquals("Restored from voided invoice " + partial.id(), restored.reason());
        List<AuditEvent> accountEvents = fx.auditService.listByEntity("ACCOUNT", account.id());
        assertEquals("CREDITS_RESTORED", accountEvents.get(accountEvents.size() - 1).eventType());
        assertEquals("INVOICE_VOIDED", fx.auditService.listByEntity("INVOICE", partial.id()).get(1).eventType());

        BillingException again = assertThrows(BillingException.class, () -> fx.invoiceService.voidInvoice(partial.id()));
        assertEquals("INVOICE_NOT_OPEN", again.code());
        assertEquals("VOID", again.detail());
        assertEquals(Money.parse("30.00"), fx.balanceOf(account.id()));
    }

    @Test
    void doesNotRestoreCreditForFullyCoveredOrCreditFreeInvoices() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account covered = fx.accountService.create(new CreateAccountCommand("org-cov", "Covered"));
        Account plain = fx.accountService.create(new CreateAccountCommand("org-plain", "Plain"));
        fx.grant(covered.id(), "g", "100.00");
        Invoice paid = fx.subscriptionService.create(
                new CreateSubscriptionCommand(covered.id(), "PRO", 1, "2027-03-01")).initialInvoice();

        BillingException notOpen = assertThrows(BillingException.class, () -> fx.invoiceService.voidInvoice(paid.id()));
        assertEquals("INVOICE_NOT_OPEN", notOpen.code());
        assertEquals("PAID", notOpen.detail());
        assertEquals(Money.parse("60.00"), fx.balanceOf(covered.id()));

        Invoice open = fx.subscriptionService.create(
                new CreateSubscriptionCommand(plain.id(), "PRO", 1, "2027-03-01")).initialInvoice();
        fx.invoiceService.voidInvoice(open.id());
        assertEquals(Money.ZERO, fx.balanceOf(plain.id()));
        assertTrue(fx.creditService.listByAccount(plain.id()).isEmpty());
    }

    @Test
    void payingKeepsCreditAndStatusRacesFailWithoutRestoring() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-pay-c", "Pay Org"));
        fx.grant(account.id(), "g", "10.00");
        Invoice invoice = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 1, "2027-03-01")).initialInvoice();

        fx.setForceInvoiceStatusConflict(true);
        BillingException payRace = assertThrows(BillingException.class, () -> fx.invoiceService.pay(invoice.id()));
        assertEquals("CONCURRENT_MODIFICATION", payRace.code());
        assertEquals(invoice.id(), payRace.detail());
        BillingException voidRace = assertThrows(BillingException.class, () -> fx.invoiceService.voidInvoice(invoice.id()));
        assertEquals("CONCURRENT_MODIFICATION", voidRace.code());
        fx.setForceInvoiceStatusConflict(false);
        assertEquals(Money.ZERO, fx.balanceOf(account.id()));
        assertEquals(InvoiceStatus.OPEN, fx.invoiceService.getById(invoice.id()).status());

        Invoice paid = fx.invoiceService.pay(invoice.id());
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(Money.parse("10.00"), paid.creditApplied());
        assertEquals(Money.parse("30.00"), paid.total());
        assertEquals(Money.ZERO, fx.balanceOf(account.id()));
        assertEquals("total=30.00", fx.auditService.listByEntity("INVOICE", invoice.id()).get(1).payload());
    }

    private static void assertInvalid(BillingTestFixture fx, GrantCreditCommand cmd, String field) {
        BillingException ex = assertThrows(BillingException.class, () -> fx.creditService.grant(cmd));
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals("VALIDATION", ex.code());
        assertEquals(field, ex.detail());
    }
}
