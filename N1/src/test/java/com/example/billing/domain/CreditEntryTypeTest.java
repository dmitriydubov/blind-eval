package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CreditEntryTypeTest {

    @Test
    void onlyInvoiceApplicationDebitsTheBalance() {
        assertFalse(CreditEntryType.GRANT.isDebit());
        assertFalse(CreditEntryType.PLAN_CHANGE_CREDIT.isDebit());
        assertTrue(CreditEntryType.INVOICE_APPLIED.isDebit());
        assertFalse(CreditEntryType.INVOICE_VOID_RESTORED.isDebit());
    }

    @Test
    void appliesMovementsToTheBalance() {
        Money balance = Money.parse("30.00");
        Money amount = Money.parse("12.50");

        assertEquals(Money.parse("42.50"), CreditEntryType.GRANT.applyTo(balance, amount));
        assertEquals(Money.parse("42.50"), CreditEntryType.PLAN_CHANGE_CREDIT.applyTo(balance, amount));
        assertEquals(Money.parse("42.50"), CreditEntryType.INVOICE_VOID_RESTORED.applyTo(balance, amount));
        assertEquals(Money.parse("17.50"), CreditEntryType.INVOICE_APPLIED.applyTo(balance, amount));
        assertEquals(Money.ZERO, CreditEntryType.INVOICE_APPLIED.applyTo(balance, balance));
    }

    @Test
    void rejectsNonPositiveAmountsAndOverdrafts() {
        Money balance = Money.parse("10.00");

        assertThrows(IllegalArgumentException.class, () -> CreditEntryType.GRANT.applyTo(balance, Money.ZERO));
        assertThrows(IllegalArgumentException.class, () -> CreditEntryType.GRANT.applyTo(balance, Money.parse("-1.00")));
        assertThrows(IllegalStateException.class,
                () -> CreditEntryType.INVOICE_APPLIED.applyTo(balance, Money.parse("10.01")));
    }
}
