package com.example.billing.application;

import static com.example.billing.application.CreditServiceTest.assertRefused;
import static com.example.billing.application.PlanChangeTestBed.MOMENT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PlanChangeServiceTest {

    private final PlanChangeTestBed bed = new PlanChangeTestBed().paid();

    @Test
    void quoteComputesTheChangeAndStoresNothing() {
        bed.grant("100.00");
        int events = subscriptionEvents().size();

        PlanChangeQuote quote = bed.quote("pro_m", 4, MOMENT);

        assertEquals("PRO_M", quote.toPlanCode());
        assertEquals("183.87", quote.netAmount().toString());
        assertEquals("100.00", quote.creditApplied().toString());
        assertEquals("83.87", quote.amountDue().toString());
        assertEquals(bed.subscription, bed.current());
        assertEquals("100.00", bed.balance());
        assertEquals(1, bed.journal().size());
        assertEquals(1, bed.invoiceCount());
        assertEquals(List.of(), bed.fx.planChangeService.history(bed.subscription.id()));
        assertEquals(events, subscriptionEvents().size());
    }

    @Test
    void surchargeIssuesProrationInvoiceAtTheEffectiveMomentAndSpendsCredit() {
        bed.grant("100.00");
        bed.fx.setNow(Instant.parse("2027-03-12T09:00:00Z"));

        PlanChangeResult result = bed.apply(" chg-1 ", "PRO_M", 4, MOMENT);

        PlanChange change = result.change();
        assertFalse(result.replayed());
        assertEquals("chg-1", change.idempotencyKey());
        assertEquals(Instant.parse("2027-03-12T09:00:00Z"), change.appliedAt());
        Invoice invoice = bed.fx.invoiceService.getById(change.prorationInvoiceId().orElseThrow());
        assertEquals(InvoiceKind.PRORATION, invoice.kind());
        assertEquals(Instant.parse(MOMENT), invoice.issuedAt());
        assertEquals("100.00", invoice.creditApplied().toString());
        assertEquals("83.87", invoice.total().toString());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals("100.00", change.quote().creditApplied().toString());
        assertEquals("0.00", bed.balance());
        Subscription changed = bed.current();
        assertEquals("PRO_M", changed.planCode());
        assertEquals(4, changed.seats());
        assertEquals(bed.subscription.version() + 1, changed.version());
        assertEquals(bed.subscription.periodStart(), changed.periodStart());
        assertEquals(bed.subscription.periodEnd(), changed.periodEnd());
        assertEquals(List.of(change), bed.fx.planChangeService.history(bed.subscription.id()));
        AuditEvent event = lastSubscriptionEvent();
        assertEquals("SUBSCRIPTION_PLAN_CHANGED", event.eventType());
        assertEquals("fromPlan=BASIC_M,toPlan=PRO_M,fromSeats=2,toSeats=4,effectiveDate=2027-03-17,netAmount=183.87",
                event.payload());
    }

    @Test
    void refundAddsCreditReferencingTheChangeWithoutAnInvoice() {
        bed.grant("10.00");
        PlanChange change = bed.apply("chg-1", "BASIC_M", 1, MOMENT).change();

        assertEquals(Optional.empty(), change.prorationInvoiceId());
        assertEquals("-24.20", change.quote().netAmount().toString());
        assertEquals("24.20", change.quote().creditAdded().toString());
        assertEquals("34.20", bed.balance());
        assertEquals(1, bed.invoiceCount());
        CreditEntry earned = bed.journal().get(1);
        assertEquals(CreditEntryType.PLAN_CHANGE_CREDIT, earned.type());
        assertEquals("24.20", earned.amount().toString());
        assertEquals("34.20", earned.balanceAfter().toString());
        assertEquals(Optional.of(change.id()), earned.referenceId());
        assertEquals("Proration credit for subscription " + bed.subscription.id(), earned.reason());
        List<AuditEvent> accountEvents = bed.fx.auditService.listByEntity("ACCOUNT", bed.account.id());
        AuditEvent event = accountEvents.get(accountEvents.size() - 1);
        assertEquals("CREDITS_EARNED", event.eventType());
        assertEquals("planChangeId=" + change.id() + ",amount=24.20,balanceAfter=34.20", event.payload());
    }

    @Test
    void zeroDifferenceChangesPlanOnly() {
        bed.grant("10.00");
        PlanChange change = bed.apply("chg-1", "LITE_M", 4, MOMENT).change();
        assertEquals(Optional.empty(), change.prorationInvoiceId());
        assertEquals("10.00", bed.balance());
        assertEquals(1, bed.journal().size());
        assertEquals("LITE_M", bed.current().planCode());
    }

    @Test
    void missingMomentFallsBackToTheServiceClock() {
        bed.fx.setNow(Instant.parse("2027-03-20T23:59:59Z"));
        assertEquals(LocalDate.of(2027, 3, 20), bed.quote("PRO_M", 4, null).effectiveDate());
        PlanChange change = bed.apply("chg-1", "PRO_M", 4, null).change();
        assertEquals(12L, change.quote().remainingDays());
        Invoice invoice = bed.fx.invoiceService.getById(change.prorationInvoiceId().orElseThrow());
        assertEquals(Instant.parse("2027-03-20T23:59:59Z"), invoice.issuedAt());
    }

    @Test
    void lostVersionRaceRollsNothingForward() {
        bed.grant("10.00");
        bed.fx.setForceSubscriptionUpdateConflict(true);
        assertRefused("CONCURRENT_MODIFICATION", bed.subscription.id(), () -> bed.apply("chg-1", "PRO_M", 4, MOMENT));
        assertEquals(1, bed.invoiceCount());
        assertEquals("10.00", bed.balance());
        assertEquals(List.of(), bed.fx.planChangeService.history(bed.subscription.id()));
    }

    @Test
    void historyListsChangesInApplicationOrder() {
        PlanChange first = bed.apply("chg-1", "LITE_M", 4, MOMENT).change();
        PlanChange second = bed.apply("chg-2", "BASIC_M", 2, "2027-03-20T10:00:00Z").change();
        assertEquals(List.of(first, second), bed.fx.planChangeService.history(bed.subscription.id()));
        assertRefused("NOT_FOUND", "sub-missing", () -> bed.fx.planChangeService.history("sub-missing"));
        assertRefused("NOT_FOUND", "-sub", () -> bed.fx.planChangeService.history("-sub"));
    }

    private List<AuditEvent> subscriptionEvents() {
        return bed.fx.auditService.listByEntity("SUBSCRIPTION", bed.subscription.id());
    }

    private AuditEvent lastSubscriptionEvent() {
        List<AuditEvent> events = subscriptionEvents();
        return events.get(events.size() - 1);
    }
}
