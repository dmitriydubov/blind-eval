package com.example.billing.domain;

import java.time.LocalDate;

/**
 * Inputs of a plan or seat change inside the current billing period of a subscription.
 */
public record ProrationRequest(
        Subscription subscription,
        Plan currentPlan,
        Plan targetPlan,
        int targetSeats,
        LocalDate effectiveDate
) {
}
