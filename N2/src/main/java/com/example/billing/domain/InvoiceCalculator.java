package com.example.billing.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Builds recurring base-fee, period-end overage and plan-change proration invoices and settles them with credit.
 *
 * <p>A new invoice starts open with no credit applied; {@link #applyCredit} spends the organization's credit balance
 * on it up to its subtotal and issues it paid at its issue time when nothing remains due.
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
        return openInvoice(draft, InvoiceKind.RECURRING, subscription.periodStart(), List.of(line));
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
        return Optional.of(openInvoice(draft, InvoiceKind.OVERAGE, draft.subscription().periodStart(), List.of(line)));
    }

    /** PRORATION invoice for the rest of the period: the unused time of the old plan as a credit line, then the charge. */
    public static Invoice prorationInvoice(InvoiceDraft draft, ProrationRequest request, PlanChangeQuote quote) {
        InvoiceLine unused = new InvoiceLine(
                InvoiceLineType.PRORATION_CREDIT,
                "Unused time on plan " + quote.fromPlanCode(),
                quote.remainingDays(),
                request.currentPlan().basePrice(),
                Money.ZERO.subtract(quote.unusedCredit())
        );
        InvoiceLine charge = new InvoiceLine(
                InvoiceLineType.PRORATION_CHARGE,
                "Remaining time on plan " + quote.toPlanCode(),
                quote.remainingDays(),
                request.targetPlan().basePrice(),
                quote.proratedCharge()
        );
        return openInvoice(draft, InvoiceKind.PRORATION, quote.effectiveDate(), List.of(unused, charge));
    }

    /** Spends credit up to the subtotal; an invoice with nothing left due is paid at its issue time. */
    public static Invoice applyCredit(Invoice invoice, Money creditBalance) {
        Money credit = CreditPolicy.applicable(creditBalance, invoice.subtotal());
        if (invoice.subtotal().subtract(credit).isPositive()) {
            return settled(invoice, credit, InvoiceStatus.OPEN, null);
        }
        return settled(invoice, credit, InvoiceStatus.PAID, invoice.issuedAt());
    }

    public static Invoice markPaid(Invoice invoice, Instant paidAt) {
        return settled(invoice, invoice.creditApplied(), InvoiceStatus.PAID, paidAt);
    }

    public static Invoice markVoid(Invoice invoice) {
        return settled(invoice, invoice.creditApplied(), InvoiceStatus.VOID, null);
    }

    private static Invoice openInvoice(InvoiceDraft draft, InvoiceKind kind, LocalDate periodStart, List<InvoiceLine> lines) {
        Subscription sub = draft.subscription();
        Money subtotal = sumAmounts(lines);
        return new Invoice(
                draft.id(),
                sub.id(),
                sub.accountId(),
                kind,
                periodStart,
                sub.periodEnd(),
                List.copyOf(lines),
                subtotal,
                Money.ZERO,
                subtotal,
                InvoiceStatus.OPEN,
                draft.issuedAt(),
                null
        );
    }

    /** Copy of the invoice with the given credit, total = subtotal - credit, status and payment time. */
    private static Invoice settled(Invoice invoice, Money creditApplied, InvoiceStatus status, Instant paidAt) {
        return new Invoice(
                invoice.id(),
                invoice.subscriptionId(),
                invoice.accountId(),
                invoice.kind(),
                invoice.periodStart(),
                invoice.periodEnd(),
                invoice.lines(),
                invoice.subtotal(),
                creditApplied,
                invoice.subtotal().subtract(creditApplied),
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
