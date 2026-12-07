package com.example.billing.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Computes recurring base-fee invoices and period-end overage invoices.
 */
public final class InvoiceCalculator {

    private InvoiceCalculator() {
    }

    public static Invoice recurringInvoice(InvoiceDraft draft, Plan plan) {
        Subscription subscription = draft.subscription();
        Money amount = plan.basePrice().multiply(subscription.seats());
        InvoiceLine line = new InvoiceLine(
                InvoiceLineType.BASE_FEE,
                "Base fee for plan " + plan.code(),
                subscription.seats(),
                plan.basePrice(),
                amount
        );
        return openInvoice(draft, InvoiceKind.RECURRING, List.of(line));
    }

    public static Optional<Invoice> overageInvoice(InvoiceDraft draft, Plan plan, long usedUnits) {
        QuotaSnapshot quota = SubscriptionPolicy.evaluateQuota(draft.subscription(), plan, usedUnits);
        if (quota.overageUnits() == 0L) {
            return Optional.empty();
        }
        InvoiceLine line = new InvoiceLine(
                InvoiceLineType.OVERAGE,
                "Usage overage for plan " + plan.code(),
                quota.overageUnits(),
                plan.overageUnitPrice(),
                quota.estimatedOverage()
        );
        return Optional.of(openInvoice(draft, InvoiceKind.OVERAGE, List.of(line)));
    }

    public static Invoice markPaid(Invoice invoice, Instant paidAt) {
        return withStatus(invoice, InvoiceStatus.PAID, paidAt);
    }

    public static Invoice markVoid(Invoice invoice) {
        return withStatus(invoice, InvoiceStatus.VOID, null);
    }

    private static Invoice openInvoice(InvoiceDraft draft, InvoiceKind kind, List<InvoiceLine> lines) {
        Subscription sub = draft.subscription();
        Money subtotal = sumAmounts(lines);
        return new Invoice(
                draft.id(),
                sub.id(),
                sub.accountId(),
                kind,
                sub.periodStart(),
                sub.periodEnd(),
                List.copyOf(lines),
                subtotal,
                subtotal,
                InvoiceStatus.OPEN,
                draft.issuedAt(),
                null
        );
    }

    private static Invoice withStatus(Invoice invoice, InvoiceStatus status, Instant paidAt) {
        return new Invoice(
                invoice.id(),
                invoice.subscriptionId(),
                invoice.accountId(),
                invoice.kind(),
                invoice.periodStart(),
                invoice.periodEnd(),
                invoice.lines(),
                invoice.subtotal(),
                invoice.total(),
                status,
                invoice.issuedAt(),
                paidAt
        );
    }

    private static Money sumAmounts(List<InvoiceLine> lines) {
        Money sum = Money.ZERO;
        for (InvoiceLine line : lines) {
            sum = sum.add(line.amount());
        }
        return sum;
    }
}
