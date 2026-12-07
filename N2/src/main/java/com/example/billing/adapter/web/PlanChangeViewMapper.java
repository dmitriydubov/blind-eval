package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PlanChangeViews.PlanChangeQuoteView;
import com.example.billing.adapter.web.PlanChangeViews.PlanChangeView;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.PlanChangeQuote;
import java.util.List;

/**
 * Maps plan change quotes and applied plan changes to HTTP views; a change without a PRORATION invoice shows
 * prorationInvoiceId as JSON null.
 */
public final class PlanChangeViewMapper {

    private PlanChangeViewMapper() {
    }

    public static PlanChangeView toChangeView(PlanChange change, boolean replayed) {
        return new PlanChangeView(
                change.id(),
                change.idempotencyKey(),
                toQuoteView(change.quote()),
                change.prorationInvoiceId().orElse(null),
                change.appliedAt().toString(),
                replayed
        );
    }

    public static List<PlanChangeView> toHistoryViews(List<PlanChange> changes) {
        return changes.stream().map(change -> toChangeView(change, false)).toList();
    }

    public static PlanChangeQuoteView toQuoteView(PlanChangeQuote quote) {
        return new PlanChangeQuoteView(
                quote.subscriptionId(),
                quote.fromPlanCode(),
                quote.toPlanCode(),
                quote.fromSeats(),
                quote.toSeats(),
                quote.effectiveDate().toString(),
                quote.periodEnd().toString(),
                quote.totalDays(),
                quote.remainingDays(),
                quote.unusedCredit().toString(),
                quote.proratedCharge().toString(),
                quote.netAmount().toString(),
                quote.creditApplied().toString(),
                quote.creditAdded().toString(),
                quote.amountDue().toString()
        );
    }
}
