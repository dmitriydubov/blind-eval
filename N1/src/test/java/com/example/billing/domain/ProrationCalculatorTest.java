package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ProrationCalculatorTest {

    private static final LocalDate START = LocalDate.of(2027, 3, 1);
    private static final LocalDate END = LocalDate.of(2027, 4, 1);

    private static final Plan PRO = plan("PRO", "40.00", BillingCycle.MONTHLY);
    private static final Plan ENTERPRISE = plan("ENTERPRISE_M", "100.00", BillingCycle.MONTHLY);

    @Test
    void upgradeChargesProratedDifferenceCoveredByAvailableCredit() {
        Subscription sub = subscription("PRO", 2, START, END);

        Proration p = ProrationCalculator.quote(sub, PRO, ENTERPRISE, 4, LocalDate.of(2027, 3, 17), Money.parse("50.00"));

        assertEquals("sub-1", p.subscriptionId());
        assertEquals("PRO", p.fromPlanCode());
        assertEquals("ENTERPRISE_M", p.toPlanCode());
        assertEquals(2, p.fromSeats());
        assertEquals(4, p.toSeats());
        assertEquals(LocalDate.of(2027, 3, 17), p.effectiveDate());
        assertEquals(END, p.periodEnd());
        assertEquals(31L, p.totalDays());
        assertEquals(15L, p.remainingDays());
        assertEquals(Money.parse("38.71"), p.unusedCredit());
        assertEquals(Money.parse("193.55"), p.proratedCharge());
        assertEquals(Money.parse("154.84"), p.netAmount());
        assertEquals(Money.parse("50.00"), p.creditApplied());
        assertEquals(Money.ZERO, p.creditAdded());
        assertEquals(Money.parse("104.84"), p.amountDue());
    }

    @Test
    void positiveNetUsesAtMostTheNetAmountOfCreditAndNoneWhenBalanceIsEmpty() {
        Subscription sub = subscription("PRO", 2, START, END);
        LocalDate day = LocalDate.of(2027, 3, 17);

        Proration rich = ProrationCalculator.quote(sub, PRO, ENTERPRISE, 4, day, Money.parse("1000.00"));
        assertEquals(Money.parse("154.84"), rich.creditApplied());
        assertEquals(Money.ZERO, rich.amountDue());

        Proration exact = ProrationCalculator.quote(sub, PRO, ENTERPRISE, 4, day, Money.parse("154.84"));
        assertEquals(Money.parse("154.84"), exact.creditApplied());
        assertEquals(Money.ZERO, exact.amountDue());

        Proration broke = ProrationCalculator.quote(sub, PRO, ENTERPRISE, 4, day, Money.ZERO);
        assertEquals(Money.ZERO, broke.creditApplied());
        assertEquals(Money.parse("154.84"), broke.amountDue());
        assertEquals(Money.ZERO, broke.creditAdded());
    }

    @Test
    void downgradeTurnsNegativeNetIntoCreditWithoutApplyingBalance() {
        Subscription sub = subscription("ENTERPRISE_M", 4, START, END);

        Proration p = ProrationCalculator.quote(sub, ENTERPRISE, PRO, 1, LocalDate.of(2027, 3, 17), Money.parse("75.00"));

        assertEquals(Money.parse("193.55"), p.unusedCredit());
        assertEquals(Money.parse("19.35"), p.proratedCharge());
        assertEquals(Money.parse("-174.20"), p.netAmount());
        assertEquals(Money.ZERO, p.creditApplied());
        assertEquals(Money.parse("174.20"), p.creditAdded());
        assertEquals(Money.ZERO, p.amountDue());
    }

    @Test
    void zeroNetNeitherChargesNorCredits() {
        Subscription sub = subscription("PRO", 2, START, END);
        Plan double40 = plan("DOUBLE", "80.00", BillingCycle.MONTHLY);

        Proration p = ProrationCalculator.quote(sub, PRO, double40, 1, LocalDate.of(2027, 3, 10), Money.parse("10.00"));

        assertEquals(p.unusedCredit(), p.proratedCharge());
        assertEquals(Money.ZERO, p.netAmount());
        assertEquals(Money.ZERO, p.creditApplied());
        assertEquals(Money.ZERO, p.creditAdded());
        assertEquals(Money.ZERO, p.amountDue());
    }

    @Test
    void roundsEachProratedAmountSeparatelyWithHalfEven() {
        Subscription sub = subscription("TEN", 1, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 4));
        Plan ten = plan("TEN", "10.00", BillingCycle.MONTHLY);
        Plan twenty = plan("TWENTY", "20.00", BillingCycle.MONTHLY);

        Proration p = ProrationCalculator.quote(sub, ten, twenty, 1, LocalDate.of(2027, 3, 3), Money.ZERO);

        assertEquals(3L, p.totalDays());
        assertEquals(1L, p.remainingDays());
        assertEquals(Money.parse("3.33"), p.unusedCredit());
        assertEquals(Money.parse("6.67"), p.proratedCharge());
        assertEquals(Money.parse("3.34"), p.netAmount());

        Subscription halves = subscription("QUARTER", 1, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 3));
        Plan quarter = plan("QUARTER", "0.25", BillingCycle.MONTHLY);
        Plan threeQuarters = plan("THREE_Q", "0.35", BillingCycle.MONTHLY);
        Proration even = ProrationCalculator.quote(halves, quarter, threeQuarters, 1, LocalDate.of(2027, 3, 2), Money.ZERO);
        assertEquals(Money.parse("0.12"), even.unusedCredit());
        assertEquals(Money.parse("0.18"), even.proratedCharge());
    }

    @Test
    void coversWholePeriodFromStartAndSingleDayBeforeEnd() {
        Subscription sub = subscription("PRO", 1, START, END);

        Proration fromStart = ProrationCalculator.quote(sub, PRO, ENTERPRISE, 1, START, Money.ZERO);
        assertEquals(31L, fromStart.remainingDays());
        assertEquals(Money.parse("40.00"), fromStart.unusedCredit());
        assertEquals(Money.parse("100.00"), fromStart.proratedCharge());
        assertEquals(Money.parse("60.00"), fromStart.netAmount());

        Proration lastDay = ProrationCalculator.quote(sub, PRO, ENTERPRISE, 1, END.minusDays(1), Money.ZERO);
        assertEquals(1L, lastDay.remainingDays());
        assertEquals(Money.parse("1.29"), lastDay.unusedCredit());
        assertEquals(Money.parse("3.23"), lastDay.proratedCharge());
    }

    @Test
    void usesCalendarDaysOfAnnualPeriods() {
        Plan annual = plan("ANNUAL", "365.00", BillingCycle.ANNUAL);
        Plan bigger = plan("ANNUAL_XL", "730.00", BillingCycle.ANNUAL);
        Subscription leap = subscription("ANNUAL", 1, LocalDate.of(2028, 1, 1), LocalDate.of(2029, 1, 1));

        Proration p = ProrationCalculator.quote(leap, annual, bigger, 1, LocalDate.of(2028, 12, 31), Money.ZERO);

        assertEquals(366L, p.totalDays());
        assertEquals(1L, p.remainingDays());
        assertEquals(Money.parse("1.00"), p.unusedCredit());
        assertEquals(Money.parse("1.99"), p.proratedCharge());
    }

    @Test
    void rejectsEffectiveDatesOutsideTheBillingPeriod() {
        Subscription sub = subscription("PRO", 1, START, END);

        assertThrows(IllegalArgumentException.class,
                () -> ProrationCalculator.quote(sub, PRO, ENTERPRISE, 1, START.minusDays(1), Money.ZERO));
        assertThrows(IllegalArgumentException.class,
                () -> ProrationCalculator.quote(sub, PRO, ENTERPRISE, 1, END, Money.ZERO));
    }

    private static Plan plan(String code, String basePrice, BillingCycle cycle) {
        return new Plan(code, code, PlanTier.GROWTH, cycle, Money.parse(basePrice), 1000L, Money.parse("0.10"), true);
    }

    private static Subscription subscription(String planCode, int seats, LocalDate start, LocalDate end) {
        return new Subscription("sub-1", "acc-1", planCode, seats, SubscriptionStatus.ACTIVE, start, end,
                Instant.parse("2027-03-01T00:00:00Z"), 3L);
    }
}
