package com.example.billing.adapter.web;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * HTTP request and response payload records of the plan change endpoints.
 */
public final class PlanChangeViews {

    private PlanChangeViews() {
    }

    public record PlanChangeRequest(
            String idempotencyKey,
            String targetPlanCode,
            Integer targetSeats,
            String effectiveAt
    ) {
    }

    public record PlanChangeQuoteView(
            String subscriptionId,
            String fromPlanCode,
            String toPlanCode,
            int fromSeats,
            int toSeats,
            String effectiveDate,
            String periodEnd,
            long totalDays,
            long remainingDays,
            String unusedCredit,
            String proratedCharge,
            String netAmount,
            String creditApplied,
            String creditAdded,
            String amountDue
    ) {
    }

    /** Applied plan change; the proration fields of {@code quote} appear at the top level of the JSON object. */
    public record PlanChangeView(
            String id,
            String idempotencyKey,
            @JsonUnwrapped PlanChangeQuoteView quote,
            String prorationInvoiceId,
            String appliedAt,
            boolean replayed
    ) {
    }
}
