package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class InvoiceCreditTest {

    private static final Instant ISSUED = Instant.parse("2027-03-01T08:00:00Z");
    private static final Plan BASIC = ProrationCalculatorTest.plan("BASIC", "45.00");
    private static final Subscription SUB = new Subscription("sub-1", "acc-1", "BASIC", 2, SubscriptionStatus.ACTIVE,
            LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1), ISSUED, 1L);

    @Test
    void newInvoicesStartWithoutCredit() {
        Invoice invoice = recurring();
        assertEquals("0.00", invoice.creditApplied().toString());
        assertEquals("90.00", invoice.total().toString());
    }

    @Test
    void creditBelowSubtotalLeavesInvoiceOpen() {
        Invoice invoice = InvoiceCalculator.applyCredit(recurring(), Money.parse("89.99"));
        assertEquals("89.99", invoice.creditApplied().toString());
        assertEquals("0.01", invoice.total().toString());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertNull(invoice.paidAt());
        assertEquals("90.00", invoice.subtotal().toString());
    }

    @Test
    void creditEqualToSubtotalIssuesInvoicePaidAtIssueTime() {
        Invoice invoice = InvoiceCalculator.applyCredit(recurring(), Money.parse("90.00"));
        assertEquals("90.00", invoice.creditApplied().toString());
        assertEquals("0.00", invoice.total().toString());
        assertEquals(InvoiceStatus.PAID, invoice.status());
        assertEquals(ISSUED, invoice.paidAt());
    }

    @Test
    void creditAboveSubtotalIsCappedBySubtotal() {
        Invoice invoice = InvoiceCalculator.applyCredit(recurring(), Money.parse("90.01"));
        assertEquals("90.00", invoice.creditApplied().toString());
        assertEquals(InvoiceStatus.PAID, invoice.status());
    }

    @Test
    void zeroSubtotalInvoiceIsPaidWithoutCredit() {
        Plan free = new Plan("FREE", "Free", PlanTier.GROWTH, BillingCycle.MONTHLY, Money.parse("45.00"), 10L,
                Money.ZERO, true);
        Invoice overage = InvoiceCalculator.overageInvoice(new InvoiceDraft("inv-2", SUB, ISSUED), free, 50L).orElseThrow();
        Invoice settled = InvoiceCalculator.applyCredit(overage, Money.parse("10.00"));
        assertEquals("0.00", settled.creditApplied().toString());
        assertEquals("0.00", settled.total().toString());
        assertEquals(InvoiceStatus.PAID, settled.status());
        assertEquals(ISSUED, settled.paidAt());
    }

    @Test
    void statusChangesKeepCreditAndTotal() {
        Invoice credited = InvoiceCalculator.applyCredit(recurring(), Money.parse("60.00"));
        Invoice voided = InvoiceCalculator.markVoid(credited);
        assertEquals("60.00", voided.creditApplied().toString());
        assertEquals("30.00", voided.total().toString());
        Invoice paid = InvoiceCalculator.markPaid(credited, Instant.parse("2027-03-05T10:00:00Z"));
        assertEquals("60.00", paid.creditApplied().toString());
        assertEquals("30.00", paid.total().toString());
    }

    @Test
    void prorationInvoiceCoversRemainingPeriodWithCreditAndChargeLines() {
        Plan pro = ProrationCalculatorTest.plan("PRO", "120.00");
        Plan basic = ProrationCalculatorTest.plan("BASIC", "50.00");
        LocalDate effective = LocalDate.of(2027, 3, 17);
        ProrationRequest request = new ProrationRequest(SUB, basic, pro, 4, effective);
        PlanChangeQuote quote = ProrationCalculator.quote(request, Money.ZERO);
        Instant effectiveAt = Instant.parse("2027-03-17T10:00:00Z");

        Invoice invoice = InvoiceCalculator.prorationInvoice(new InvoiceDraft("inv-9", SUB, effectiveAt), request, quote);

        assertEquals(InvoiceKind.PRORATION, invoice.kind());
        assertEquals(effective, invoice.periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), invoice.periodEnd());
        assertEquals(effectiveAt, invoice.issuedAt());
        assertEquals("183.87", invoice.subtotal().toString());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals(List.of(
                new InvoiceLine(InvoiceLineType.PRORATION_CREDIT, "Unused time on plan BASIC", 15L,
                        Money.parse("50.00"), Money.parse("-48.39")),
                new InvoiceLine(InvoiceLineType.PRORATION_CHARGE, "Remaining time on plan PRO", 15L,
                        Money.parse("120.00"), Money.parse("232.26"))), invoice.lines());
    }

    @Test
    void zeroUnusedCreditLineAmountHasNoSign() {
        Plan tiny = ProrationCalculatorTest.plan("TINY", "0.15");
        Plan basic = ProrationCalculatorTest.plan("BASIC", "50.00");
        Subscription sub = new Subscription("sub-2", "acc-1", "TINY", 1, SubscriptionStatus.ACTIVE,
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1), ISSUED, 1L);
        ProrationRequest request = new ProrationRequest(sub, tiny, basic, 1, LocalDate.of(2027, 3, 31));
        PlanChangeQuote quote = ProrationCalculator.quote(request, Money.ZERO);

        Invoice invoice = InvoiceCalculator.prorationInvoice(new InvoiceDraft("inv-3", sub, ISSUED), request, quote);

        assertEquals("0.00", invoice.lines().get(0).amount().toString());
        assertEquals("1.61", invoice.subtotal().toString());
    }

    private static Invoice recurring() {
        return InvoiceCalculator.recurringInvoice(new InvoiceDraft("inv-1", SUB, ISSUED), BASIC);
    }
}
