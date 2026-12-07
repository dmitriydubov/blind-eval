package com.example.billing.application;

import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Money;
import java.util.Optional;

/**
 * Credit balance movement to be journaled: its kind, positive amount, reference, reason and grant key.
 */
record CreditMovement(
        String accountId,
        CreditEntryType type,
        Money amount,
        Optional<CreditReference> reference,
        String reason,
        Optional<String> idempotencyKey
) {
}
