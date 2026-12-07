package com.example.billing.domain;

/**
 * Kinds of credit-balance movements; each kind either raises or lowers the organization's balance.
 */
public enum CreditEntryType {
    GRANT(false),
    PLAN_CHANGE_CREDIT(false),
    INVOICE_APPLIED(true),
    INVOICE_VOID_RESTORED(false);

    private final boolean debit;

    CreditEntryType(boolean debit) {
        this.debit = debit;
    }

    public boolean isDebit() {
        return debit;
    }

    /**
     * Returns the balance after posting a movement of this kind; a credit balance can never become negative.
     */
    public Money applyTo(Money balance, Money amount) {
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("credit movement amount must be positive");
        }
        Money next = debit ? balance.subtract(amount) : balance.add(amount);
        if (next.isNegative()) {
            throw new IllegalStateException("credit balance cannot become negative");
        }
        return next;
    }
}
