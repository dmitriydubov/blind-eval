package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ProrationCalculatorTest {

    private static final LocalDate MARCH_1 = LocalDate.of(2027, 3, 1);
    private static final LocalDate APRIL_1 = LocalDate.of(2027, 4, 1);

    @Test
    void computesUpgradeExampleWithSeparateRounding() {
        PlanChangeQuote quote = quote(plan("BASIC", "50.00"), 2, plan("PRO", "120.00"), 4, LocalDate.of(2027, 3, 17), "0.00");
        assertEquals(31L, quote.totalDays());
        assertEquals(15L, quote.remainingDays());
        assertEquals("48.39", quote.unusedCredit().toString());
        assertEquals("232.26", quote.proratedCharge().toString());
        assertEquals("183.87", quote.netAmount().toString());
        assertEquals("0.00", quote.creditApplied().toString());
        assertEquals("0.00", quote.creditAdded().toString());
        assertEquals("183.87", quote.amountDue().toString());
        assertEquals("BASIC", quote.fromPlanCode());
        assertEquals("PRO", quote.toPlanCode());
        assertEquals(2, quote.fromSeats());
        assertEquals(4, quote.toSeats());
        assertEquals(LocalDate.of(2027, 3, 17), quote.effectiveDate());
        assertEquals(APRIL_1, quote.periodEnd());
        assertEquals("sub-1", quote.subscriptionId());
    }

    @Test
    void roundsHalfAPennyToEvenInsteadOfUp() {
        PlanChangeQuote quote = quote(plan("OLD", "10.01"), 1, plan("NEW", "20.03"), 1, LocalDate.of(2027, 3, 15),
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 29));
        assertEquals("5.00", quote.unusedCredit().toString());
        assertEquals("10.02", quote.proratedCharge().toString());
        assertEquals("5.02", quote.netAmount().toString());
    }

    @Test
    void roundsEachShareBeforeSubtracting() {
        PlanChangeQuote quote = quote(plan("OLD", "100.00"), 1, plan("NEW", "100.14"), 1, LocalDate.of(2027, 3, 17), "0.00");
        assertEquals("48.39", quote.unusedCredit().toString());
        assertEquals("48.45", quote.proratedCharge().toString());
        assertEquals("0.06", quote.netAmount().toString());
    }

    @Test
    void countsDaysFromEffectiveDateToExclusivePeriodEnd() {
        PlanChangeQuote first = quote(plan("OLD", "100.00"), 1, plan("NEW", "480.00"), 1, MARCH_1, "0.00");
        assertEquals(31L, first.remainingDays());
        assertEquals("100.00", first.unusedCredit().toString());
        PlanChangeQuote last = quote(plan("BASIC", "50.00"), 2, plan("PRO", "120.00"), 4, LocalDate.of(2027, 3, 31), "0.00");
        assertEquals(1L, last.remainingDays());
        assertEquals("3.23", last.unusedCredit().toString());
        assertEquals("15.48", last.proratedCharge().toString());
    }

    @Test
    void countsLeapYearAndShortMonthPeriodLengths() {
        PlanChangeQuote annual = quote(plan("OLD", "900.01"), 1, plan("NEW", "1800.05"), 1, LocalDate.of(2027, 10, 1),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 4, 1));
        assertEquals(366L, annual.totalDays());
        assertEquals(183L, annual.remainingDays());
        assertEquals("450.00", annual.unusedCredit().toString());
        assertEquals("900.02", annual.proratedCharge().toString());
    }

    @Test
    void appliesBalanceUpToTheChargeAndLeavesTheRestDue() {
        assertDue("183.86", "183.86", "0.01");
        assertDue("183.87", "183.87", "0.00");
        assertDue("200.00", "183.87", "0.00");
    }

    @Test
    void turnsNegativeDifferenceIntoAddedCreditWithoutApplyingBalance() {
        PlanChangeQuote quote = quote(plan("PRO", "120.00"), 4, plan("BASIC", "50.00"), 2, LocalDate.of(2027, 3, 17), "10.00");
        assertEquals("-183.87", quote.netAmount().toString());
        assertEquals("183.87", quote.creditAdded().toString());
        assertEquals("0.00", quote.creditApplied().toString());
        assertEquals("0.00", quote.amountDue().toString());
    }

    @Test
    void leavesEverythingZeroWhenRoundedSharesAreEqual() {
        PlanChangeQuote quote = quote(plan("OLD", "100.00"), 1, plan("NEW", "100.01"), 1, LocalDate.of(2027, 3, 17), "10.00");
        assertEquals("0.00", quote.netAmount().toString());
        assertEquals("0.00", quote.creditApplied().toString());
        assertEquals("0.00", quote.creditAdded().toString());
        assertEquals("0.00", quote.amountDue().toString());
    }

    private static void assertDue(String balance, String applied, String due) {
        PlanChangeQuote quote = quote(plan("BASIC", "50.00"), 2, plan("PRO", "120.00"), 4, LocalDate.of(2027, 3, 17), balance);
        assertEquals(applied, quote.creditApplied().toString());
        assertEquals(due, quote.amountDue().toString());
        assertEquals("0.00", quote.creditAdded().toString());
    }

    private static PlanChangeQuote quote(Plan from, int fromSeats, Plan to, int toSeats, LocalDate effective, String balance) {
        Subscription sub = subscription(from, fromSeats, MARCH_1, APRIL_1);
        return ProrationCalculator.quote(new ProrationRequest(sub, from, to, toSeats, effective), Money.parse(balance));
    }

    private static PlanChangeQuote quote(Plan from, int fromSeats, Plan to, int toSeats, LocalDate effective,
                                         LocalDate start, LocalDate end) {
        Subscription sub = subscription(from, fromSeats, start, end);
        return ProrationCalculator.quote(new ProrationRequest(sub, from, to, toSeats, effective), Money.ZERO);
    }

    private static Subscription subscription(Plan plan, int seats, LocalDate start, LocalDate end) {
        return new Subscription("sub-1", "acc-1", plan.code(), seats, SubscriptionStatus.ACTIVE, start, end,
                Instant.parse("2027-03-01T00:00:00Z"), 3L);
    }

    static Plan plan(String code, String basePrice) {
        return new Plan(code, code, PlanTier.GROWTH, BillingCycle.MONTHLY, Money.parse(basePrice), 1000L,
                Money.parse("0.10"), true);
    }
}
