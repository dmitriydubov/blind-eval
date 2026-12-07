package com.example.billing.adapter.web;

/**
 * HTTP request and response payload records of the credit balance endpoints.
 */
public final class CreditViews {

    private CreditViews() {
    }

    public record CreditGrantRequest(
            String idempotencyKey,
            String amount,
            String reason
    ) {
    }

    public record CreditEntryView(
            String id,
            String accountId,
            String type,
            String amount,
            String balanceAfter,
            String referenceId,
            String reason,
            String createdAt,
            boolean replayed
    ) {
    }
}
