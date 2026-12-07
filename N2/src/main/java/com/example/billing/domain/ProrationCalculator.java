package com.example.billing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.temporal.ChronoUnit;

/**
 * Prorates a plan or seat change by days of the unchanged billing period.
 *
 * <p>The unused part of the current period cost and the remaining part of the new period cost are each rounded
 * HALF_EVEN to cents before the difference is taken. A positive difference is charged and covered by the credit
 * balance as far as it goes; a negative difference becomes credit added to the balance.
 */
public final class ProrationCalculator {

    private static final int CENTS = 2;

    private ProrationCalculator() {
    }

    public static PlanChangeQuote quote(ProrationRequest request, Money creditBalance) {
        Subscription sub = request.subscription();
        long totalDays = ChronoUnit.DAYS.between(sub.periodStart(), sub.periodEnd());
        long remainingDays = ChronoUnit.DAYS.between(request.effectiveDate(), sub.periodEnd());
        Money unused = share(request.currentPlan().basePrice().multiply(sub.seats()), remainingDays, totalDays);
        Money charge = share(request.targetPlan().basePrice().multiply(request.targetSeats()), remainingDays, totalDays);
        Money net = charge.subtract(unused);
        Money payable = CreditPolicy.positivePart(net);
        Money applied = CreditPolicy.applicable(creditBalance, payable);
        Money added = CreditPolicy.positivePart(Money.ZERO.subtract(net));
        return new PlanChangeQuote(sub.id(), sub.planCode(), request.targetPlan().code(), sub.seats(),
                request.targetSeats(), request.effectiveDate(), sub.periodEnd(), totalDays, remainingDays,
                unused, charge, net, applied, added, payable.subtract(applied));
    }

    private static Money share(Money periodCost, long days, long periodDays) {
        BigDecimal part = periodCost.asBigDecimal()
                .multiply(BigDecimal.valueOf(days))
                .divide(BigDecimal.valueOf(periodDays), CENTS, RoundingMode.HALF_EVEN);
        return Money.ofDecimal(part);
    }
}
