package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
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
        assertEquals(Money.parse("12.00"), over.total());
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
}
