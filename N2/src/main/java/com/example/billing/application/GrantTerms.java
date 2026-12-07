package com.example.billing.application;

import com.example.billing.domain.Money;

/**
 * Terms a repeated credit grant must match to be a replay: the amount by value and the trimmed reason.
 */
record GrantTerms(
        Money amount,
        String reason
) {
}
