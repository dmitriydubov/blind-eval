package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class InvoiceCalculatorTest {

    private static final Plan PLAN = new Plan(
            "PRO",
            "Pro Monthly",
            PlanTier.GROWTH,
            BillingCycle.MONTHLY,
            Money.parse("40.00"),
            500L,
            Money.parse("0.10"),
            true
    );

    private static final Subscription SUB = new Subscription(
            "sub-10",
            "acc-20",
            "PRO",
            3,
            SubscriptionStatus.ACTIVE,
            LocalDate.of(2027, 5, 1),
            LocalDate.of(2027, 6, 1),
            Instant.parse("2027-05-01T00:00:00Z"),
            1L
    );

    @Test
    void buildsRecurringInvoiceFromSeatsAndBasePrice() {
        Instant issuedAt = Instant.parse("2027-05-01T00:00:00Z");
        Invoice invoice = InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-1", SUB, issuedAt), PLAN);

        assertEquals("inv-1", invoice.id());
        assertEquals("sub-10", invoice.subscriptionId());
        assertEquals("acc-20", invoice.accountId());
        assertEquals(InvoiceKind.RECURRING, invoice.kind());
        assertEquals(LocalDate.of(2027, 5, 1), invoice.periodStart());
        assertEquals(LocalDate.of(2027, 6, 1), invoice.periodEnd());
        assertEquals(Money.parse("120.00"), invoice.subtotal());
        assertEquals(Money.ZERO, invoice.creditApplied());
        assertEquals(Money.parse("120.00"), invoice.total());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals(issuedAt, invoice.issuedAt());
        assertNull(invoice.paidAt());
        assertEquals(1, invoice.lines().size());
        InvoiceLine line = invoice.lines().get(0);
        assertEquals(InvoiceLineType.BASE_FEE, line.type());
        assertEquals("Base fee for plan PRO", line.description());
        assertEquals(3L, line.quantity());
        assertEquals(Money.parse("40.00"), line.unitPrice());
        assertEquals(Money.parse("120.00"), line.amount());
    }

    @Test
    void buildsOverageInvoiceOnlyWhenUsageExceedsQuota() {
        Instant issuedAt = Instant.parse("2027-06-01T00:00:00Z");
        InvoiceDraft draft = new InvoiceDraft("inv-over", SUB, issuedAt);

        assertTrue(InvoiceCalculator.overageInvoice(draft, PLAN, 1500L).isEmpty());

        Optional<Invoice> overOpt = InvoiceCalculator.overageInvoice(draft, PLAN, 1620L);
        assertTrue(overOpt.isPresent());
        Invoice over = overOpt.get();
        assertEquals(InvoiceKind.OVERAGE, over.kind());
        assertEquals(Money.parse("12.00"), over.subtotal());
        assertEquals(Money.ZERO, over.creditApplied());
        assertEquals(Money.parse("12.00"), over.total());
        assertEquals(LocalDate.of(2027, 5, 1), over.periodStart());
        assertEquals(LocalDate.of(2027, 6, 1), over.periodEnd());
        InvoiceLine line = over.lines().get(0);
        assertEquals(InvoiceLineType.OVERAGE, line.type());
        assertEquals("Usage overage for plan PRO", line.description());
        assertEquals(120L, line.quantity());
        assertEquals(Money.parse("0.10"), line.unitPrice());
    }

    @Test
    void marksInvoicePaidOrVoidPreservingMetadata() {
        Instant issuedAt = Instant.parse("2027-05-01T00:00:00Z");
        Instant paidAt = Instant.parse("2027-05-02T12:30:00Z");
        Invoice open = InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-2", SUB, issuedAt), PLAN);

        Invoice paid = InvoiceCalculator.markPaid(open, paidAt);
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(paidAt, paid.paidAt());
        assertEquals(open.id(), paid.id());
        assertEquals(open.total(), paid.total());

        Invoice voided = InvoiceCalculator.markVoid(open);
        assertEquals(InvoiceStatus.VOID, voided.status());
        assertNull(voided.paidAt());
        assertEquals(open.id(), voided.id());
    }

    @Test
    void appliesNoPartialOrFullCreditAndSettlesFullyCoveredInvoices() {
        Instant issuedAt = Instant.parse("2027-05-01T00:00:00Z");
        Invoice draft = InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-3", SUB, issuedAt), PLAN);

        Invoice none = InvoiceCalculator.applyCredit(draft, Money.ZERO);
        assertEquals(Money.ZERO, none.creditApplied());
        assertEquals(Money.parse("120.00"), none.total());
        assertEquals(InvoiceStatus.OPEN, none.status());
        assertNull(none.paidAt());

        Invoice partial = InvoiceCalculator.applyCredit(draft, Money.parse("119.99"));
        assertEquals(Money.parse("120.00"), partial.subtotal());
        assertEquals(Money.parse("119.99"), partial.creditApplied());
        assertEquals(Money.parse("0.01"), partial.total());
        assertEquals(InvoiceStatus.OPEN, partial.status());
        assertNull(partial.paidAt());

        Invoice exact = InvoiceCalculator.applyCredit(draft, Money.parse("120.00"));
        assertEquals(Money.parse("120.00"), exact.creditApplied());
        assertEquals(Money.ZERO, exact.total());
        assertEquals(InvoiceStatus.PAID, exact.status());
        assertEquals(issuedAt, exact.paidAt());

        Invoice surplus = InvoiceCalculator.applyCredit(draft, Money.parse("500.00"));
        assertEquals(Money.parse("120.00"), surplus.creditApplied());
        assertEquals(Money.ZERO, surplus.total());
        assertEquals(InvoiceStatus.PAID, surplus.status());
        assertEquals(draft.id(), surplus.id());
        assertEquals(draft.kind(), surplus.kind());
        assertEquals(draft.lines(), surplus.lines());
        assertEquals(draft.issuedAt(), surplus.issuedAt());
        assertEquals(draft.periodStart(), surplus.periodStart());
        assertEquals(draft.periodEnd(), surplus.periodEnd());
        assertEquals(draft.subscriptionId(), surplus.subscriptionId());
        assertEquals(draft.accountId(), surplus.accountId());
    }

    @Test
    void settlesZeroSubtotalInvoicesWithoutCreditAndRejectsNegativeInputs() {
        Plan free = new Plan("FREE_OVER", "Free overage", PlanTier.STARTER, BillingCycle.MONTHLY,
                Money.parse("10.00"), 100L, Money.ZERO, true);
        Instant issuedAt = Instant.parse("2027-06-01T00:00:00Z");
        Invoice zero = InvoiceCalculator.overageInvoice(new InvoiceDraft("inv-z", SUB, issuedAt), free, 400L).orElseThrow();

        Invoice settled = InvoiceCalculator.applyCredit(zero, Money.parse("5.00"));
        assertEquals(Money.ZERO, settled.creditApplied());
        assertEquals(Money.ZERO, settled.total());
        assertEquals(InvoiceStatus.PAID, settled.status());
        assertEquals(issuedAt, settled.paidAt());

        Invoice draft = InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-n", SUB, issuedAt), PLAN);
        assertThrows(IllegalArgumentException.class, () -> InvoiceCalculator.applyCredit(draft, Money.parse("-0.01")));
    }

    @Test
    void buildsProrationInvoiceWithCreditAndChargeLinesOverRemainingPeriod() {
        Plan enterprise = new Plan("ENT", "Enterprise", PlanTier.ENTERPRISE, BillingCycle.MONTHLY,
                Money.parse("100.00"), 5000L, Money.parse("0.05"), true);
        Instant effectiveAt = Instant.parse("2027-05-17T10:00:00Z");
        Proration proration = ProrationCalculator.quote(
                SUB, PLAN, enterprise, 4, LocalDate.of(2027, 5, 17), Money.parse("20.00"));

        Invoice invoice = InvoiceCalculator.prorationInvoice(
                new InvoiceDraft("inv-p", SUB, effectiveAt), proration, PLAN, enterprise);

        assertEquals("inv-p", invoice.id());
        assertEquals("sub-10", invoice.subscriptionId());
        assertEquals("acc-20", invoice.accountId());
        assertEquals(InvoiceKind.PRORATION, invoice.kind());
        assertEquals(LocalDate.of(2027, 5, 17), invoice.periodStart());
        assertEquals(LocalDate.of(2027, 6, 1), invoice.periodEnd());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals(effectiveAt, invoice.issuedAt());
        assertNull(invoice.paidAt());
        assertEquals(2, invoice.lines().size());

        InvoiceLine credit = invoice.lines().get(0);
        assertEquals(InvoiceLineType.PRORATION_CREDIT, credit.type());
        assertEquals("Unused time on plan PRO", credit.description());
        assertEquals(15L, credit.quantity());
        assertEquals(Money.parse("40.00"), credit.unitPrice());
        assertEquals(Money.parse("-58.06"), credit.amount());

        InvoiceLine charge = invoice.lines().get(1);
        assertEquals(InvoiceLineType.PRORATION_CHARGE, charge.type());
        assertEquals("Remaining time on plan ENT", charge.description());
        assertEquals(15L, charge.quantity());
        assertEquals(Money.parse("100.00"), charge.unitPrice());
        assertEquals(Money.parse("193.55"), charge.amount());

        assertEquals(Money.parse("135.49"), invoice.subtotal());
        assertEquals(proration.netAmount(), invoice.subtotal());
        assertEquals(Money.ZERO, invoice.creditApplied());
        assertEquals(Money.parse("135.49"), invoice.total());
    }

    @Test
    void refusesProrationInvoiceForNonPositiveNetAmounts() {
        Instant effectiveAt = Instant.parse("2027-05-17T10:00:00Z");
        Plan cheaper = new Plan("LITE", "Lite", PlanTier.STARTER, BillingCycle.MONTHLY,
                Money.parse("10.00"), 100L, Money.parse("0.05"), true);
        Proration downgrade = ProrationCalculator.quote(SUB, PLAN, cheaper, 1, LocalDate.of(2027, 5, 17), Money.ZERO);
        Proration flat = ProrationCalculator.quote(SUB, PLAN, PLAN, 3, LocalDate.of(2027, 5, 17), Money.ZERO);
        InvoiceDraft draft = new InvoiceDraft("inv-x", SUB, effectiveAt);

        assertThrows(IllegalArgumentException.class,
                () -> InvoiceCalculator.prorationInvoice(draft, downgrade, PLAN, cheaper));
        assertThrows(IllegalArgumentException.class,
                () -> InvoiceCalculator.prorationInvoice(draft, flat, PLAN, PLAN));
    }

    @Test
    void keepsAppliedCreditWhenPayingOrVoiding() {
        Instant issuedAt = Instant.parse("2027-05-01T00:00:00Z");
        Invoice open = InvoiceCalculator.applyCredit(
                InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-c", SUB, issuedAt), PLAN), Money.parse("20.00"));

        Invoice paid = InvoiceCalculator.markPaid(open, Instant.parse("2027-05-03T00:00:00Z"));
        assertEquals(Money.parse("20.00"), paid.creditApplied());
        assertEquals(Money.parse("100.00"), paid.total());
        assertEquals(Money.parse("120.00"), paid.subtotal());

        Invoice voided = InvoiceCalculator.markVoid(open);
        assertEquals(Money.parse("20.00"), voided.creditApplied());
        assertEquals(Money.parse("100.00"), voided.total());
    }
}
