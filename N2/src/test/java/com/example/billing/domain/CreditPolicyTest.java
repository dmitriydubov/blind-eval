package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class CreditPolicyTest {

    @Test
    void appliesTheSmallerOfBalanceAndAmount() {
        assertEquals("89.99", CreditPolicy.applicable(Money.parse("89.99"), Money.parse("90.00")).toString());
        assertEquals("90.00", CreditPolicy.applicable(Money.parse("90.00"), Money.parse("90.00")).toString());
        assertEquals("90.00", CreditPolicy.applicable(Money.parse("90.01"), Money.parse("90.00")).toString());
        assertEquals("0.00", CreditPolicy.applicable(Money.parse("5.00"), Money.ZERO).toString());
    }

    @Test
    void keepsOnlyPositiveAmounts() {
        assertEquals("0.01", CreditPolicy.positivePart(Money.parse("0.01")).toString());
        assertEquals("0.00", CreditPolicy.positivePart(Money.ZERO).toString());
        assertEquals("0.00", CreditPolicy.positivePart(Money.parse("-0.01")).toString());
    }

    @Test
    void onlyInvoiceApplicationLowersTheBalance() {
        Money balance = Money.parse("10.00");
        Money amount = Money.parse("2.50");
        assertEquals("7.50", CreditPolicy.balanceAfter(balance, CreditEntryType.INVOICE_APPLIED, amount).toString());
        assertEquals("12.50", CreditPolicy.balanceAfter(balance, CreditEntryType.GRANT, amount).toString());
        assertEquals("12.50", CreditPolicy.balanceAfter(balance, CreditEntryType.PLAN_CHANGE_CREDIT, amount).toString());
        assertEquals("12.50", CreditPolicy.balanceAfter(balance, CreditEntryType.INVOICE_VOID_RESTORED, amount).toString());
    }

    @Test
    void planChangeKeepsPeriodStatusAndBumpsVersion() {
        Subscription current = new Subscription("sub-1", "acc-1", "BASIC", 2, SubscriptionStatus.ACTIVE,
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1), Instant.parse("2027-03-01T00:00:00Z"), 4L);
        Subscription changed = SubscriptionPolicy.changePlan(current, "PRO", 5);
        assertEquals(new Subscription("sub-1", "acc-1", "PRO", 5, SubscriptionStatus.ACTIVE,
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1), Instant.parse("2027-03-01T00:00:00Z"), 5L), changed);
    }

    @Test
    void readsTheUtcCalendarDateOfAnInstant() {
        assertEquals(LocalDate.of(2027, 4, 1), SubscriptionPolicy.utcDate(Instant.parse("2027-04-01T00:30:00Z")));
        assertEquals(LocalDate.of(2027, 3, 31), SubscriptionPolicy.utcDate(Instant.parse("2027-03-31T23:59:59Z")));
    }
}
