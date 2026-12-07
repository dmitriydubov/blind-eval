package com.example.billing.application;

import com.example.billing.domain.Money;

/**
 * Validated manual credit grant: trimmed key, positive amount and trimmed reason.
 */
public record CreditGrant(
        String idempotencyKey,
        Money amount,
        String reason
) {
}
