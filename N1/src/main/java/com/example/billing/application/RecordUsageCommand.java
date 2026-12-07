package com.example.billing.application;

public record RecordUsageCommand(
        String subscriptionId,
        String idempotencyKey,
        String metric,
        Long units,
        String recordedAt
) {
}
