package com.example.billing.domain;

import java.time.LocalDate;

/**
 * Result of prorating a mid-period plan and/or seat change over {@code [effectiveDate, periodEnd)}.
 */
public record Proration(
        String subscriptionId,
        String fromPlanCode,
        String toPlanCode,
        int fromSeats,
        int toSeats,
        LocalDate effectiveDate,
        LocalDate periodEnd,
        long totalDays,
        long remainingDays,
        Money unusedCredit,
        Money proratedCharge,
        Money netAmount,
        Money creditApplied,
        Money creditAdded,
        Money amountDue
) {
}
