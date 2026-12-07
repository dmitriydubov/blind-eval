package com.example.billing.application;

/**
 * Invoice or plan change a credit movement points to, with the name of the audit payload field that carries its id.
 */
record CreditReference(
        String field,
        String id
) {
}
