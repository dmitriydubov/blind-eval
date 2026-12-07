package com.example.billing.application;

/**
 * Validates a manual credit grant field by field in the order idempotencyKey, amount, reason.
 */
public final class CreditInput {

    private CreditInput() {
    }

    public static CreditGrant grant(GrantCreditCommand cmd) {
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        return new CreditGrant(
                key,
                ScalarValidator.requirePositiveMoney(cmd.amount(), "amount"),
                InputValidator.requireCodePointText(cmd.reason(), "reason")
        );
    }
}
