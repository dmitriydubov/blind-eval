package com.example.billing.domain;

import java.time.Instant;

public record UsageRecord(
        String id,
        String subscriptionId,
        String idempotencyKey,
        String metric,
        long units,
        Instant recordedAt,
        Instant createdAt
) {
}
