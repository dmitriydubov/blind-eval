package com.example.billing.domain;

import java.time.Instant;

/**
 * Immutable credit-ledger movement with the organization's balance right after it was posted.
 */
public record CreditEntry(
        String id,
        String accountId,
        CreditEntryType type,
        Money amount,
        Money balanceAfter,
        String referenceId,
        String reason,
        String idempotencyKey,
        Instant createdAt
) {
}
