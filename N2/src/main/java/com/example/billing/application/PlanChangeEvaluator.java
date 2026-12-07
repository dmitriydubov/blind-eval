package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.ProrationCalculator;
import com.example.billing.domain.ProrationRequest;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import java.time.Clock;
import java.time.Instant;

/**
 * Checks a requested plan change against the business rules and prorates it against the organization's balance.
 *
 * <p>The target plan is looked up first (404 for an unknown normalized code), then {@link PlanChangeEligibility}
 * applies its rules; a request without effectiveAt takes effect at the service clock time.
 */
public class PlanChangeEvaluator {

    private final PlanService plans;
    private final PlanChangeEligibility eligibility;
    private final Clock clock;

    public PlanChangeEvaluator(PlanService plans, PlanChangeEligibility eligibility, Clock clock) {
        this.plans = plans;
        this.eligibility = eligibility;
        this.clock = clock;
    }

    PlanChangeEvaluation evaluate(Subscription subscription, Account account, PlanChangeTarget target) {
        Instant effectiveAt = target.effectiveAt().orElseGet(clock::instant);
        ProrationRequest request = new ProrationRequest(
                subscription,
                plans.getByCode(subscription.planCode()),
                plans.getByCode(target.planCode()),
                target.seats(),
                SubscriptionPolicy.utcDate(effectiveAt)
        );
        eligibility.verify(request, account);
        return new PlanChangeEvaluation(request, ProrationCalculator.quote(request, account.creditBalance()), effectiveAt);
    }
}
