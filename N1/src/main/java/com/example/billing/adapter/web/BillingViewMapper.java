package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.AuditEventView;
import com.example.billing.adapter.web.ApiViews.CreditEntryView;
import com.example.billing.adapter.web.ApiViews.InvoiceLineView;
import com.example.billing.adapter.web.ApiViews.InvoiceView;
import com.example.billing.adapter.web.ApiViews.PeriodCloseView;
import com.example.billing.adapter.web.ApiViews.PlanChangeQuoteView;
import com.example.billing.adapter.web.ApiViews.PlanChangeView;
import com.example.billing.adapter.web.ApiViews.SubscriptionCreatedView;
import com.example.billing.application.PeriodCloseResult;
import com.example.billing.application.SubscriptionCreationResult;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceLine;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.Proration;
import java.util.List;

/**
 * Maps invoice, period-close, credit, plan-change, and audit domain objects to HTTP views.
 */
public final class BillingViewMapper {

    private BillingViewMapper() {
    }

    public static SubscriptionCreatedView toCreatedView(SubscriptionCreationResult res) {
        return new SubscriptionCreatedView(
                ViewMapper.toSubscriptionView(res.subscription()),
                toInvoiceView(res.initialInvoice())
        );
    }

    public static InvoiceView toInvoiceView(Invoice invoice) {
        List<InvoiceLineView> lines = invoice.lines().stream()
                .map(BillingViewMapper::toLineView)
                .toList();
        return new InvoiceView(
                invoice.id(),
                invoice.subscriptionId(),
                invoice.accountId(),
                invoice.kind().name(),
                invoice.periodStart().toString(),
                invoice.periodEnd().toString(),
                lines,
                invoice.subtotal().toString(),
                invoice.creditApplied().toString(),
                invoice.total().toString(),
                invoice.status().name(),
                invoice.issuedAt().toString(),
                invoice.paidAt() == null ? null : invoice.paidAt().toString()
        );
    }

    public static PeriodCloseView toPeriodCloseView(PeriodCloseResult res) {
        InvoiceView overage = res.overageInvoice().map(BillingViewMapper::toInvoiceView).orElse(null);
        return new PeriodCloseView(
                ViewMapper.toSubscriptionView(res.subscription()),
                toInvoiceView(res.renewalInvoice()),
                overage
        );
    }

    public static CreditEntryView toCreditEntryView(CreditEntry entry, boolean replayed) {
        return new CreditEntryView(
                entry.id(),
                entry.accountId(),
                entry.type().name(),
                entry.amount().toString(),
                entry.balanceAfter().toString(),
                entry.referenceId(),
                entry.reason(),
                entry.createdAt().toString(),
                replayed
        );
    }

    public static PlanChangeQuoteView toQuoteView(Proration p) {
        return new PlanChangeQuoteView(
                p.subscriptionId(),
                p.fromPlanCode(),
                p.toPlanCode(),
                p.fromSeats(),
                p.toSeats(),
                p.effectiveDate().toString(),
                p.periodEnd().toString(),
                p.totalDays(),
                p.remainingDays(),
                p.unusedCredit().toString(),
                p.proratedCharge().toString(),
                p.netAmount().toString(),
                p.creditApplied().toString(),
                p.creditAdded().toString(),
                p.amountDue().toString()
        );
    }

    public static PlanChangeView toPlanChangeView(PlanChange change, boolean replayed) {
        Proration p = change.proration();
        return new PlanChangeView(
                change.id(),
                p.subscriptionId(),
                change.idempotencyKey(),
                p.fromPlanCode(),
                p.toPlanCode(),
                p.fromSeats(),
                p.toSeats(),
                p.effectiveDate().toString(),
                p.periodEnd().toString(),
                p.totalDays(),
                p.remainingDays(),
                p.unusedCredit().toString(),
                p.proratedCharge().toString(),
                p.netAmount().toString(),
                p.creditApplied().toString(),
                p.creditAdded().toString(),
                p.amountDue().toString(),
                change.prorationInvoiceId(),
                change.appliedAt().toString(),
                replayed
        );
    }

    public static AuditEventView toAuditView(AuditEvent event) {
        return new AuditEventView(
                event.id(),
                event.entityType(),
                event.entityId(),
                event.eventType(),
                event.payload(),
                event.occurredAt().toString()
        );
    }

    private static InvoiceLineView toLineView(InvoiceLine line) {
        return new InvoiceLineView(
                line.type().name(),
                line.description(),
                line.quantity(),
                line.unitPrice().toString(),
                line.amount().toString()
        );
    }
}
