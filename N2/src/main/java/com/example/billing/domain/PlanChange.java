package com.example.billing.domain;

import java.time.Instant;
import java.util.Optional;

/**
 * Applied plan or seat change with its stored proration result and the PRORATION invoice, if one was issued.
 */
public record PlanChange(
        String id,
        String idempotencyKey,
        PlanChangeQuote quote,
        Optional<String> prorationInvoiceId,
        Instant appliedAt
) {
}
