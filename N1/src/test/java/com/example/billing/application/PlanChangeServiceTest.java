package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceLineType;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.Proration;
import com.example.billing.domain.QuotaSnapshot;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanChangeServiceTest {

    private static final Instant NOW = Instant.parse("2027-03-10T12:00:00Z");
    private static final String EFFECTIVE_AT = "2027-03-17T10:00:00Z";

    @Test
    void quotesWithoutChangingAnyState() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "50.00");
        int auditCount = s.fx.allAuditEvents().size();

        Proration quote = s.fx.planChangeService.quote(
                new PlanChangeCommand(s.sub.id(), null, "enterprise_m", 4, EFFECTIVE_AT));

        assertEquals(s.sub.id(), quote.subscriptionId());
        assertEquals("PRO", quote.fromPlanCode());
        assertEquals("ENTERPRISE_M", quote.toPlanCode());
        assertEquals(2, quote.fromSeats());
        assertEquals(4, quote.toSeats());
        assertEquals(LocalDate.of(2027, 3, 17), quote.effectiveDate());
        assertEquals(LocalDate.of(2027, 4, 1), quote.periodEnd());
        assertEquals(31L, quote.totalDays());
        assertEquals(15L, quote.remainingDays());
        assertEquals(Money.parse("38.71"), quote.unusedCredit());
        assertEquals(Money.parse("193.55"), quote.proratedCharge());
        assertEquals(Money.parse("154.84"), quote.netAmount());
        assertEquals(Money.parse("50.00"), quote.creditApplied());
        assertEquals(Money.ZERO, quote.creditAdded());
        assertEquals(Money.parse("104.84"), quote.amountDue());

        assertEquals(s.sub, s.fx.subscriptionService.getById(s.sub.id()));
        assertEquals(Money.parse("50.00"), s.fx.balanceOf(s.account.id()));
        assertEquals(1, s.fx.invoiceService.listByAccount(s.account.id()).size());
        assertTrue(s.fx.planChangeService.listBySubscription(s.sub.id()).isEmpty());
        assertEquals(auditCount, s.fx.allAuditEvents().size());
    }

    @Test
    void quoteDefaultsEffectiveTimeToNowAndAcceptsTheWholePeriod() {
        Setup s = setup("PRO", 2);

        Proration today = s.fx.planChangeService.quote(new PlanChangeCommand(s.sub.id(), null, "ENTERPRISE_M", 4, null));
        assertEquals(LocalDate.of(2027, 3, 10), today.effectiveDate());
        assertEquals(22L, today.remainingDays());
        assertEquals(Money.parse("56.77"), today.unusedCredit());
        assertEquals(Money.parse("283.87"), today.proratedCharge());
        assertEquals(Money.parse("227.10"), today.netAmount());
        assertEquals(Money.ZERO, today.creditApplied());
        assertEquals(Money.parse("227.10"), today.amountDue());

        Proration first = s.fx.planChangeService.quote(
                new PlanChangeCommand(s.sub.id(), null, "PRO", 1, "2027-03-01T00:00:00Z"));
        assertEquals(31L, first.remainingDays());
        assertEquals(Money.parse("-40.00"), first.netAmount());
        assertEquals(Money.parse("40.00"), first.creditAdded());

        Proration last = s.fx.planChangeService.quote(
                new PlanChangeCommand(s.sub.id(), null, "PRO", 10_000, "2027-03-31T23:59:59Z"));
        assertEquals(1L, last.remainingDays());
        assertEquals(10_000, last.toSeats());
    }

    @Test
    void appliesUpgradeIssuingOpenProrationInvoiceAfterPartialCredit() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "50.00");

        PlanChangeResult result = s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), " chg-1 ", "enterprise_m", 4, EFFECTIVE_AT));

        assertFalse(result.replayed());
        PlanChange change = result.change();
        assertEquals("chg-1", change.idempotencyKey());
        assertEquals(s.sub.id(), change.subscriptionId());
        assertEquals(NOW, change.appliedAt());
        Proration p = change.proration();
        assertEquals("PRO", p.fromPlanCode());
        assertEquals("ENTERPRISE_M", p.toPlanCode());
        assertEquals(Money.parse("154.84"), p.netAmount());
        assertEquals(Money.parse("50.00"), p.creditApplied());
        assertEquals(Money.parse("104.84"), p.amountDue());

        Subscription changed = s.fx.subscriptionService.getById(s.sub.id());
        assertEquals("ENTERPRISE_M", changed.planCode());
        assertEquals(4, changed.seats());
        assertEquals(s.sub.version() + 1L, changed.version());
        assertEquals(s.sub.periodStart(), changed.periodStart());
        assertEquals(s.sub.periodEnd(), changed.periodEnd());

        Invoice invoice = s.fx.invoiceService.getById(change.prorationInvoiceId());
        assertEquals(InvoiceKind.PRORATION, invoice.kind());
        assertEquals(LocalDate.of(2027, 3, 17), invoice.periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), invoice.periodEnd());
        assertEquals(Money.parse("154.84"), invoice.subtotal());
        assertEquals(Money.parse("50.00"), invoice.creditApplied());
        assertEquals(Money.parse("104.84"), invoice.total());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals(Instant.parse(EFFECTIVE_AT), invoice.issuedAt());
        assertNull(invoice.paidAt());
        assertEquals(List.of(InvoiceLineType.PRORATION_CREDIT, InvoiceLineType.PRORATION_CHARGE),
                invoice.lines().stream().map(l -> l.type()).toList());
        assertEquals(Money.parse("-38.71"), invoice.lines().get(0).amount());
        assertEquals("Unused time on plan PRO", invoice.lines().get(0).description());
        assertEquals("Remaining time on plan ENTERPRISE_M", invoice.lines().get(1).description());

        assertEquals(Money.ZERO, s.fx.balanceOf(s.account.id()));
        CreditEntry applied = s.fx.creditService.listByAccount(s.account.id()).get(1);
        assertEquals(CreditEntryType.INVOICE_APPLIED, applied.type());
        assertEquals(invoice.id(), applied.referenceId());
        assertEquals(Money.parse("50.00"), applied.amount());

        List<AuditEvent> subEvents = s.fx.auditService.listByEntity("SUBSCRIPTION", s.sub.id());
        assertEquals(List.of("SUBSCRIPTION_CREATED", "SUBSCRIPTION_PLAN_CHANGED"),
                subEvents.stream().map(AuditEvent::eventType).toList());
        assertEquals("planChangeId=" + change.id() + ",plan=PRO->ENTERPRISE_M,seats=2->4,effectiveDate=2027-03-17",
                subEvents.get(1).payload());
        assertEquals("kind=PRORATION,total=104.84",
                s.fx.auditService.listByEntity("INVOICE", invoice.id()).get(0).payload());
        assertEquals(List.of(change), s.fx.planChangeService.listBySubscription(s.sub.id()));
    }

    @Test
    void newPlanAndSeatsDriveQuotaAndNextPeriodClose() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "1000.00");
        s.fx.planChangeService.apply(new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 4, EFFECTIVE_AT));

        QuotaSnapshot quota = s.fx.usageService.getQuota(s.sub.id());
        assertEquals(2000L, quota.includedUnits());

        s.fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        Invoice renewal = s.fx.invoiceService.closePeriod(s.sub.id()).renewalInvoice();
        assertEquals("Base fee for plan ENTERPRISE_M", renewal.lines().get(0).description());
        assertEquals(4L, renewal.lines().get(0).quantity());
        assertEquals(Money.parse("400.00"), renewal.subtotal());
    }

    @Test
    void fullyCoveredUpgradeIsPaidAtTheEffectiveTime() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "200.00");

        PlanChange change = s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 4, EFFECTIVE_AT)).change();

        assertEquals(Money.parse("154.84"), change.proration().creditApplied());
        assertEquals(Money.ZERO, change.proration().amountDue());
        Invoice invoice = s.fx.invoiceService.getById(change.prorationInvoiceId());
        assertEquals(InvoiceStatus.PAID, invoice.status());
        assertEquals(Instant.parse(EFFECTIVE_AT), invoice.paidAt());
        assertEquals(invoice.issuedAt(), invoice.paidAt());
        assertEquals(Money.ZERO, invoice.total());
        assertEquals(Money.parse("45.16"), s.fx.balanceOf(s.account.id()));
    }

    @Test
    void downgradeCreditsTheBalanceWithoutIssuingAnInvoice() {
        Setup s = setup("ENTERPRISE_M", 4);
        s.fx.grant(s.account.id(), "g", "10.00");

        PlanChange change = s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "down-1", "PRO", 1, EFFECTIVE_AT)).change();

        Proration p = change.proration();
        assertEquals(Money.parse("193.55"), p.unusedCredit());
        assertEquals(Money.parse("19.35"), p.proratedCharge());
        assertEquals(Money.parse("-174.20"), p.netAmount());
        assertEquals(Money.ZERO, p.creditApplied());
        assertEquals(Money.parse("174.20"), p.creditAdded());
        assertEquals(Money.ZERO, p.amountDue());
        assertNull(change.prorationInvoiceId());
        assertEquals(1, s.fx.invoiceService.listByAccount(s.account.id()).size());

        assertEquals(Money.parse("184.20"), s.fx.balanceOf(s.account.id()));
        CreditEntry earned = s.fx.creditService.listByAccount(s.account.id()).get(1);
        assertEquals(CreditEntryType.PLAN_CHANGE_CREDIT, earned.type());
        assertEquals(Money.parse("174.20"), earned.amount());
        assertEquals(Money.parse("184.20"), earned.balanceAfter());
        assertEquals(change.id(), earned.referenceId());
        assertEquals("Proration credit for subscription " + s.sub.id(), earned.reason());
        List<AuditEvent> accountEvents = s.fx.auditService.listByEntity("ACCOUNT", s.account.id());
        assertEquals("CREDITS_EARNED", accountEvents.get(accountEvents.size() - 1).eventType());
        assertEquals("PRO", s.fx.subscriptionService.getById(s.sub.id()).planCode());
    }

    @Test
    void zeroNetChangeSwitchesPlanWithoutMoneyMovement() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "10.00");

        PlanChange change = s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "flat", "DOUBLE", 1, EFFECTIVE_AT)).change();

        assertEquals(Money.ZERO, change.proration().netAmount());
        assertEquals(Money.ZERO, change.proration().creditApplied());
        assertEquals(Money.ZERO, change.proration().creditAdded());
        assertEquals(Money.ZERO, change.proration().amountDue());
        assertNull(change.prorationInvoiceId());
        assertEquals(Money.parse("10.00"), s.fx.balanceOf(s.account.id()));
        assertEquals(1, s.fx.creditService.listByAccount(s.account.id()).size());
        assertEquals(1, s.fx.invoiceService.listByAccount(s.account.id()).size());
        Subscription changed = s.fx.subscriptionService.getById(s.sub.id());
        assertEquals("DOUBLE", changed.planCode());
        assertEquals(1, changed.seats());
    }

    @Test
    void allowsSeatChangesOnArchivedCurrentPlanButNotSwitchingToArchivedPlans() {
        Setup s = setup("LEGACY", 2);
        s.fx.planService.deactivate("LEGACY");

        PlanChange seats = s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "seats", "legacy", 3, EFFECTIVE_AT)).change();
        assertEquals("LEGACY", seats.proration().toPlanCode());
        assertEquals(3, s.fx.subscriptionService.getById(s.sub.id()).seats());
        s.fx.invoiceService.pay(seats.prorationInvoiceId());

        s.fx.planService.deactivate("LITE");
        assertRefusal(s.fx, new PlanChangeCommand(s.sub.id(), "to-lite", "LITE", 9, EFFECTIVE_AT),
                BillingException.Kind.UNPROCESSABLE, "PLAN_INACTIVE", "LITE");
    }

    @Test
    void replaysAppliedChangesAndRejectsConflictingKeyReuse() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "1000.00");
        PlanChange original = s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 4, EFFECTIVE_AT)).change();
        Money balance = s.fx.balanceOf(s.account.id());
        long version = s.fx.subscriptionService.getById(s.sub.id()).version();

        for (String effectiveAt : new String[] {EFFECTIVE_AT, null, "2027-03-17T23:59:59Z", "2027-03-17T00:00:00Z"}) {
            PlanChangeResult replay = s.fx.planChangeService.apply(
                    new PlanChangeCommand(s.sub.id(), "chg-1", "enterprise_m", 4, effectiveAt));
            assertTrue(replay.replayed());
            assertEquals(original, replay.change());
        }

        assertConflict(s, new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 4, "2027-03-18T00:00:00Z"));
        assertConflict(s, new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 4, "2027-03-16T23:59:59Z"));
        assertConflict(s, new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 5, EFFECTIVE_AT));
        assertConflict(s, new PlanChangeCommand(s.sub.id(), "chg-1", "PRO", 4, EFFECTIVE_AT));
        assertConflict(s, new PlanChangeCommand(s.sub.id(), "chg-1", "GHOST", 4, EFFECTIVE_AT));

        s.fx.subscriptionService.pause(s.sub.id());
        s.fx.accountService.suspend(s.account.id());
        assertTrue(s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 4, null)).replayed());

        assertEquals(List.of(original), s.fx.planChangeService.listBySubscription(s.sub.id()));
        assertEquals(balance, s.fx.balanceOf(s.account.id()));
        assertEquals(version + 1L, s.fx.subscriptionService.getById(s.sub.id()).version());
    }

    @Test
    void replayWithoutStoredEffectiveTimeComparesAgainstTheDefaultedDate() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "1000.00");
        PlanChange original = s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "now", "PRO", 3, null)).change();
        assertEquals(LocalDate.of(2027, 3, 10), original.proration().effectiveDate());

        s.fx.setNow(Instant.parse("2027-03-12T08:00:00Z"));
        assertTrue(s.fx.planChangeService.apply(new PlanChangeCommand(s.sub.id(), "now", "PRO", 3, null)).replayed());
        assertTrue(s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "now", "PRO", 3, "2027-03-10T00:00:00Z")).replayed());
        assertConflict(s, new PlanChangeCommand(s.sub.id(), "now", "PRO", 3, "2027-03-12T08:00:00Z"));
    }

    @Test
    void validatesFieldsInOrderBeforeAnyLookup() {
        Setup s = setup("PRO", 2);
        String id = s.sub.id();

        assertInvalidApply(s.fx, new PlanChangeCommand("missing", null, null, null, ""), "idempotencyKey");
        assertInvalidApply(s.fx, new PlanChangeCommand(id, "bad key", "PRO", 1, null), "idempotencyKey");
        assertInvalidApply(s.fx, new PlanChangeCommand(id, "k".repeat(65), "PRO", 1, null), "idempotencyKey");
        assertInvalidBoth(s.fx, new PlanChangeCommand("missing", "k", null, null, ""), "targetPlanCode");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "-pro", 1, null), "targetPlanCode");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "P".repeat(65), 1, null), "targetPlanCode");
        assertInvalidBoth(s.fx, new PlanChangeCommand("missing", "k", "PRO", null, ""), "targetSeats");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "PRO", 0, null), "targetSeats");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "PRO", 10_001, null), "targetSeats");
        assertInvalidBoth(s.fx, new PlanChangeCommand("missing", "k", "PRO", 1, ""), "effectiveAt");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "PRO", 1, "   "), "effectiveAt");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "PRO", 1, "2027-03-17"), "effectiveAt");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "PRO", 1, "2027-02-30T10:00:00Z"), "effectiveAt");
        assertInvalidBoth(s.fx, new PlanChangeCommand(id, "k", "PRO", 1, "soon"), "effectiveAt");

        assertRefusal(s.fx, new PlanChangeCommand("missing", "k", "ghost", 1, null),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "missing");
        assertTrue(s.fx.planChangeService.listBySubscription(id).isEmpty());
        assertEquals(s.sub, s.fx.subscriptionService.getById(id));
    }

    @Test
    void enforcesBusinessRulesInTheDocumentedOrder() {
        Setup s = setup("PRO", 2, false);
        s.fx.planService.create(new CreatePlanCommand("OLD_Y", "Old annual", "GROWTH", "ANNUAL", "300.00", 1000L, "0.10"));
        s.fx.planService.deactivate("OLD_Y");
        s.fx.usageService.record(new RecordUsageCommand(s.sub.id(), "u1", "API", 250L, "2027-03-05T00:00:00Z"));
        s.fx.subscriptionService.pause(s.sub.id());
        s.fx.accountService.suspend(s.account.id());
        String sid = s.sub.id();
        Invoice initial = s.fx.invoiceService.listByAccount(s.account.id()).get(0);

        assertRefusal(s.fx, new PlanChangeCommand(sid, "r1", "ghost", 2, "2027-05-01T00:00:00Z"),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "GHOST");
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r2", "OLD_Y", 2, "2027-05-01T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "SUBSCRIPTION_NOT_ACTIVE", "PAUSED");
        s.fx.subscriptionService.resume(sid);
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r3", "OLD_Y", 2, "2027-05-01T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "ACCOUNT_SUSPENDED", s.account.id());
        s.fx.accountService.activate(s.account.id());
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r4", "OLD_Y", 2, "2027-05-01T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "PLAN_INACTIVE", "OLD_Y");
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r5", "PRO_Y", 2, "2027-05-01T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "CYCLE_CHANGE_NOT_SUPPORTED", "MONTHLY->ANNUAL");
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r6", "pro", 2, "2027-05-01T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "NO_EFFECTIVE_CHANGE", sid);
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r7", "LITE", 1, "2027-04-01T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "CHANGE_OUTSIDE_PERIOD", "2027-04-01");
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r8", "LITE", 1, "2027-02-28T23:59:59Z"),
                BillingException.Kind.UNPROCESSABLE, "CHANGE_OUTSIDE_PERIOD", "2027-02-28");
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r9", "LITE", 1, "2027-03-31T23:30:00-01:00"),
                BillingException.Kind.UNPROCESSABLE, "CHANGE_OUTSIDE_PERIOD", "2027-04-01");
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r10", "LITE", 1, "2027-03-31T23:59:59Z"),
                BillingException.Kind.UNPROCESSABLE, "UNPAID_INVOICE_EXISTS", initial.id());
        s.fx.invoiceService.pay(initial.id());
        assertRefusal(s.fx, new PlanChangeCommand(sid, "r11", "LITE", 4, "2027-03-01T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "QUOTA_ALREADY_EXCEEDED", "250");

        Proration atQuotaQuote = s.fx.planChangeService.quote(new PlanChangeCommand(sid, null, "LITE", 5, null));
        assertEquals(5, atQuotaQuote.toSeats());
        PlanChange atQuota = s.fx.planChangeService.apply(new PlanChangeCommand(sid, "r12", "LITE", 5, null)).change();
        assertEquals("LITE", atQuota.proration().toPlanCode());
        assertEquals(s.sub.version() + 3L, s.fx.subscriptionService.getById(sid).version());
    }

    @Test
    void reportsTheFirstIssuedOpenInvoiceAsUnpaid() {
        Setup s = setup("PRO", 2);
        s.fx.usageService.record(new RecordUsageCommand(s.sub.id(), "u1", "API", 250L, "2027-03-05T00:00:00Z"));
        s.fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        PeriodCloseResult closed = s.fx.invoiceService.closePeriod(s.sub.id());
        String overageId = closed.overageInvoice().orElseThrow().id();

        assertRefusal(s.fx, new PlanChangeCommand(s.sub.id(), "c1", "ENTERPRISE_M", 2, "2027-04-02T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "UNPAID_INVOICE_EXISTS", overageId);
        s.fx.invoiceService.voidInvoice(overageId);
        assertRefusal(s.fx, new PlanChangeCommand(s.sub.id(), "c2", "ENTERPRISE_M", 2, "2027-04-02T00:00:00Z"),
                BillingException.Kind.UNPROCESSABLE, "UNPAID_INVOICE_EXISTS", closed.renewalInvoice().id());
        s.fx.invoiceService.pay(closed.renewalInvoice().id());
        assertNotNull(s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "c3", "ENTERPRISE_M", 2, "2027-04-02T00:00:00Z")).change());
    }

    @Test
    void versionConflictLeavesNoPartialChanges() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "50.00");
        int auditCount = s.fx.allAuditEvents().size();

        s.fx.setForceSubscriptionUpdateConflict(true);
        BillingException conflict = assertThrows(BillingException.class, () -> s.fx.planChangeService.apply(
                new PlanChangeCommand(s.sub.id(), "chg-1", "ENTERPRISE_M", 4, EFFECTIVE_AT)));
        s.fx.setForceSubscriptionUpdateConflict(false);

        assertEquals(BillingException.Kind.CONFLICT, conflict.kind());
        assertEquals("CONCURRENT_MODIFICATION", conflict.code());
        assertEquals(s.sub.id(), conflict.detail());
        assertTrue(s.fx.planChangeService.listBySubscription(s.sub.id()).isEmpty());
        assertEquals(1, s.fx.invoiceService.listByAccount(s.account.id()).size());
        assertEquals(1, s.fx.creditService.listByAccount(s.account.id()).size());
        assertEquals(Money.parse("50.00"), s.fx.balanceOf(s.account.id()));
        assertEquals(auditCount, s.fx.allAuditEvents().size());
    }

    @Test
    void listsChangesInApplicationOrder() {
        Setup s = setup("PRO", 2);
        s.fx.grant(s.account.id(), "g", "1000.00");
        PlanChange first = s.fx.planChangeService.apply(new PlanChangeCommand(s.sub.id(), "a", "PRO", 3, EFFECTIVE_AT)).change();
        PlanChange second = s.fx.planChangeService.apply(new PlanChangeCommand(s.sub.id(), "b", "PRO", 1, EFFECTIVE_AT)).change();

        assertEquals(List.of(first, second), s.fx.planChangeService.listBySubscription(s.sub.id()));
        assertEquals(3, second.proration().fromSeats());
        BillingException missing = assertThrows(BillingException.class,
                () -> s.fx.planChangeService.listBySubscription("missing"));
        assertEquals(BillingException.Kind.NOT_FOUND, missing.kind());
    }

    private static Setup setup(String planCode, int seats) {
        return setup(planCode, seats, true);
    }

    private static Setup setup(String planCode, int seats, boolean payInitial) {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        fx.planService.create(new CreatePlanCommand("ENTERPRISE_M", "Enterprise", "ENTERPRISE", "MONTHLY", "100.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("DOUBLE", "Double", "GROWTH", "MONTHLY", "80.00", 200L, "0.20"));
        fx.planService.create(new CreatePlanCommand("LEGACY", "Legacy", "STARTER", "MONTHLY", "30.00", 100L, "0.20"));
        fx.planService.create(new CreatePlanCommand("LITE", "Lite", "STARTER", "MONTHLY", "10.00", 50L, "0.50"));
        fx.planService.create(new CreatePlanCommand("PRO_Y", "Pro annual", "GROWTH", "ANNUAL", "400.00", 1200L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-pc", "Plan Change Org"));
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), planCode, seats, "2027-03-01"));
        if (payInitial) {
            fx.invoiceService.pay(created.initialInvoice().id());
        }
        return new Setup(fx, account, fx.subscriptionService.getById(created.subscription().id()));
    }

    private static void assertConflict(Setup s, PlanChangeCommand cmd) {
        BillingException ex = assertThrows(BillingException.class, () -> s.fx.planChangeService.apply(cmd));
        assertEquals(BillingException.Kind.CONFLICT, ex.kind());
        assertEquals("IDEMPOTENCY_CONFLICT", ex.code());
        assertEquals(cmd.idempotencyKey(), ex.detail());
    }

    private static void assertInvalidApply(BillingTestFixture fx, PlanChangeCommand cmd, String field) {
        BillingException ex = assertThrows(BillingException.class, () -> fx.planChangeService.apply(cmd));
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals(field, ex.detail());
    }

    private static void assertInvalidBoth(BillingTestFixture fx, PlanChangeCommand cmd, String field) {
        assertInvalidApply(fx, cmd, field);
        PlanChangeCommand quote = new PlanChangeCommand(cmd.subscriptionId(), null, cmd.targetPlanCode(),
                cmd.targetSeats(), cmd.effectiveAt());
        BillingException ex = assertThrows(BillingException.class, () -> fx.planChangeService.quote(quote));
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals(field, ex.detail());
    }

    private static void assertRefusal(
            BillingTestFixture fx,
            PlanChangeCommand cmd,
            BillingException.Kind kind,
            String code,
            String detail
    ) {
        PlanChangeCommand quote = new PlanChangeCommand(cmd.subscriptionId(), null, cmd.targetPlanCode(),
                cmd.targetSeats(), cmd.effectiveAt());
        for (Runnable call : List.<Runnable>of(() -> fx.planChangeService.quote(quote), () -> fx.planChangeService.apply(cmd))) {
            BillingException ex = assertThrows(BillingException.class, call::run);
            assertEquals(kind, ex.kind());
            assertEquals(code, ex.code());
            assertEquals(detail, ex.detail());
        }
    }

    private record Setup(BillingTestFixture fx, Account account, Subscription sub) {
    }
}
