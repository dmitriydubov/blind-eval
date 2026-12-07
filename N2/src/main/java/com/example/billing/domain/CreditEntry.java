package com.example.billing.domain;

import java.time.Instant;
import java.util.Optional;

/**
 * One movement of an organization's credit balance with the balance after it; only grants carry an idempotency key.
 */
public record CreditEntry(
        String id,
        String accountId,
        CreditEntryType type,
        Money amount,
        Money balanceAfter,
        Optional<String> referenceId,
        String reason,
        Optional<String> idempotencyKey,
        Instant createdAt
) {
}
