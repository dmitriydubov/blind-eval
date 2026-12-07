package com.example.billing.domain;

import java.time.Instant;

/**
 * Applied mid-period plan and/or seat change, keyed by {@code (subscriptionId, idempotencyKey)}.
 */
public record PlanChange(
        String id,
        String idempotencyKey,
        Proration proration,
        String prorationInvoiceId,
        Instant appliedAt
) {

    public String subscriptionId() {
        return proration.subscriptionId();
    }
}
