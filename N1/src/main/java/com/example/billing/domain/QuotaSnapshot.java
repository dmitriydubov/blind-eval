package com.example.billing.domain;

import java.time.LocalDate;

public record QuotaSnapshot(
        String subscriptionId,
        LocalDate periodStart,
        LocalDate periodEnd,
        long includedUnits,
        long usedUnits,
        long remainingUnits,
        long overageUnits,
        Money estimatedOverage
) {
}
