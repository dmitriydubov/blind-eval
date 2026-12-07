package com.example.billing.domain;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * Prorates a plan and/or seat change inside the current billing period without moving its boundaries.
 */
public final class ProrationCalculator {

    private ProrationCalculator() {
    }

    /**
     * Computes unused credit for the old plan, the prorated charge for the new one, and how the net amount
     * is settled: a positive net is covered by {@code availableCredit} first, a negative net becomes credit.
     */
    public static Proration quote(
            Subscription subscription,
            Plan currentPlan,
            Plan targetPlan,
            int targetSeats,
            LocalDate effectiveDate,
            Money availableCredit
    ) {
        LocalDate periodStart = subscription.periodStart();
        LocalDate periodEnd = subscription.periodEnd();
        if (!SubscriptionPolicy.isWithinPeriod(effectiveDate, periodStart, periodEnd)) {
            throw new IllegalArgumentException("effective date " + effectiveDate + " is outside the billing period");
        }
        long totalDays = ChronoUnit.DAYS.between(periodStart, periodEnd);
        long remainingDays = ChronoUnit.DAYS.between(effectiveDate, periodEnd);
        Money oldPeriodCost = currentPlan.basePrice().multiply(subscription.seats());
        Money newPeriodCost = targetPlan.basePrice().multiply(targetSeats);
        Money unusedCredit = oldPeriodCost.prorate(remainingDays, totalDays);
        Money proratedCharge = newPeriodCost.prorate(remainingDays, totalDays);
        Money netAmount = proratedCharge.subtract(unusedCredit);
        Money creditApplied = netAmount.isPositive() ? availableCredit.min(netAmount) : Money.ZERO;
        Money creditAdded = netAmount.isNegative() ? netAmount.negate() : Money.ZERO;
        Money amountDue = netAmount.isPositive() ? netAmount.subtract(creditApplied) : Money.ZERO;
        return new Proration(
                subscription.id(),
                subscription.planCode(),
                targetPlan.code(),
                subscription.seats(),
                targetSeats,
                effectiveDate,
                periodEnd,
                totalDays,
                remainingDays,
                unusedCredit,
                proratedCharge,
                netAmount,
                creditApplied,
                creditAdded,
                amountDue
        );
    }
}
