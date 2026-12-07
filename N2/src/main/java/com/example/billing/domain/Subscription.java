package com.example.billing.domain;

import java.time.Instant;
import java.time.LocalDate;

public record Subscription(
        String id,
        String accountId,
        String planCode,
        int seats,
        SubscriptionStatus status,
        LocalDate periodStart,
        LocalDate periodEnd,
        Instant createdAt,
        long version
) {
}
