package com.example.billing.application;

/**
 * Plan and/or seat change request; {@code idempotencyKey} is ignored by quotes and {@code effectiveAt} may be null.
 */
public record PlanChangeCommand(
        String subscriptionId,
        String idempotencyKey,
        String targetPlanCode,
        Integer targetSeats,
        String effectiveAt
) {
}
