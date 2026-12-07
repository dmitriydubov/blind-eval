package com.example.billing.application;

import java.time.Instant;
import java.util.Optional;

/**
 * Validates a plan change request: idempotencyKey (applying only), then targetPlanCode, targetSeats and effectiveAt.
 */
public final class PlanChangeInput {

    private PlanChangeInput() {
    }

    public static String key(PlanChangeCommand cmd) {
        return InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
    }

    /** An absent or null effectiveAt stays empty: the service takes its clock time instead. */
    public static PlanChangeTarget target(PlanChangeCommand cmd) {
        String planCode = InputValidator.requireCode(cmd.targetPlanCode(), "targetPlanCode");
        int seats = ScalarValidator.requireSeats(cmd.targetSeats(), "targetSeats");
        Optional<Instant> effectiveAt = Optional.ofNullable(cmd.effectiveAt())
                .map(raw -> ScalarValidator.requireInstant(raw, "effectiveAt"));
        return new PlanChangeTarget(planCode, seats, effectiveAt);
    }
}
