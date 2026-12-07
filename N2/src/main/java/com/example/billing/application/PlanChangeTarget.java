package com.example.billing.application;

import java.time.Instant;
import java.util.Optional;

/**
 * Validated target of a plan change: normalized plan code, seat count and the moment, when the request names it.
 */
public record PlanChangeTarget(
        String planCode,
        int seats,
        Optional<Instant> effectiveAt
) {
}
