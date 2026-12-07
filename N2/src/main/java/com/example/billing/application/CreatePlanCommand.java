package com.example.billing.application;

public record CreatePlanCommand(
        String code,
        String name,
        String tier,
        String cycle,
        String basePrice,
        Long includedUnits,
        String overageUnitPrice
) {
}
