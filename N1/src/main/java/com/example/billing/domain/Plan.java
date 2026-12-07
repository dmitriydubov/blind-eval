package com.example.billing.domain;

public record Plan(
        String code,
        String name,
        PlanTier tier,
        BillingCycle cycle,
        Money basePrice,
        long includedUnits,
        Money overageUnitPrice,
        boolean active
) {
}
