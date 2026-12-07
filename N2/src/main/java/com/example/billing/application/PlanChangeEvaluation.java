package com.example.billing.application;

import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.ProrationRequest;
import java.time.Instant;

/**
 * Plan change that passed every eligibility check, with its proration and the moment it takes effect.
 */
record PlanChangeEvaluation(
        ProrationRequest request,
        PlanChangeQuote quote,
        Instant effectiveAt
) {
}
