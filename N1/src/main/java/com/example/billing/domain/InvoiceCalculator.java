package com.example.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Computes recurring base-fee, period-end overage, and mid-period proration invoices, and settles them
 * against the organization's credit balance.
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
        return openInvoice(draft, InvoiceKind.RECURRING, subscription.periodStart(), subscription.periodEnd(), List.of(line));
    }

    public static Optional<Invoice> overageInvoice(InvoiceDraft draft, Plan plan, long usedUnits) {
        Subscription subscription = draft.subscription();
        QuotaSnapshot quota = SubscriptionPolicy.evaluateQuota(subscription, plan, usedUnits);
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
        return Optional.of(openInvoice(
                draft, InvoiceKind.OVERAGE, subscription.periodStart(), subscription.periodEnd(), List.of(line)));
    }

    /**
     * Builds the invoice for a positive proration net amount over {@code [effectiveDate, periodEnd)}: a negative
     * line crediting unused time on the old plan and a line charging the remaining time on the new plan.
     */
    public static Invoice prorationInvoice(InvoiceDraft draft, Proration proration, Plan fromPlan, Plan toPlan) {
        if (!proration.netAmount().isPositive()) {
            throw new IllegalArgumentException("proration invoice requires a positive net amount");
        }
        InvoiceLine credit = new InvoiceLine(
                InvoiceLineType.PRORATION_CREDIT,
                "Unused time on plan " + proration.fromPlanCode(),
                proration.remainingDays(),
                fromPlan.basePrice(),
                proration.unusedCredit().negate()
        );
        InvoiceLine charge = new InvoiceLine(
                InvoiceLineType.PRORATION_CHARGE,
                "Remaining time on plan " + proration.toPlanCode(),
                proration.remainingDays(),
                toPlan.basePrice(),
                proration.proratedCharge()
        );
        return openInvoice(
                draft, InvoiceKind.PRORATION, proration.effectiveDate(), proration.periodEnd(), List.of(credit, charge));
    }

    /**
     * Applies {@code min(availableCredit, subtotal)} to a freshly built invoice. A fully covered invoice
     * ({@code total == 0.00}) is issued as {@code PAID} at its issue time, otherwise it stays {@code OPEN}.
     */
    public static Invoice applyCredit(Invoice invoice, Money availableCredit) {
        if (availableCredit.isNegative() || invoice.subtotal().isNegative()) {
            throw new IllegalArgumentException("credit and subtotal must not be negative");
        }
        Money applied = availableCredit.min(invoice.subtotal());
        Money total = invoice.subtotal().subtract(applied);
        boolean settled = !total.isPositive();
        return new Invoice(
                invoice.id(),
                invoice.subscriptionId(),
                invoice.accountId(),
                invoice.kind(),
                invoice.periodStart(),
                invoice.periodEnd(),
                invoice.lines(),
                invoice.subtotal(),
                applied,
                total,
                settled ? InvoiceStatus.PAID : InvoiceStatus.OPEN,
                invoice.issuedAt(),
                settled ? invoice.issuedAt() : null
        );
    }

    public static Invoice markPaid(Invoice invoice, Instant paidAt) {
        return withStatus(invoice, InvoiceStatus.PAID, paidAt);
    }

    public static Invoice markVoid(Invoice invoice) {
        return withStatus(invoice, InvoiceStatus.VOID, null);
    }

    private static Invoice openInvoice(
            InvoiceDraft draft,
            InvoiceKind kind,
            LocalDate periodStart,
            LocalDate periodEnd,
            List<InvoiceLine> lines
    ) {
        Subscription sub = draft.subscription();
        Money subtotal = sumAmounts(lines);
        return new Invoice(
                draft.id(),
                sub.id(),
                sub.accountId(),
                kind,
                periodStart,
                periodEnd,
                List.copyOf(lines),
                subtotal,
                Money.ZERO,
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
                invoice.creditApplied(),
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
