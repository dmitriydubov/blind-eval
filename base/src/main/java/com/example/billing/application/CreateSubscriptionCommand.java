package com.example.billing.application;

public record CreateSubscriptionCommand(
        String accountId,
        String planCode,
        Integer seats,
        String startDate
) {
}
