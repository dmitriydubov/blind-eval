package com.example.billing.domain;

/**
 * Kind of a credit balance movement: a manual grant, credit earned on a plan change, credit applied to an invoice
 * or credit restored from a voided invoice.
 */
public enum CreditEntryType {
    GRANT,
    PLAN_CHANGE_CREDIT,
    INVOICE_APPLIED,
    INVOICE_VOID_RESTORED
}
