package com.example.billing.application;

import com.example.billing.domain.PlanChange;
import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.ProrationRequest;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import java.time.Clock;
import java.util.Optional;

/**
 * Applies an eligible plan change: moves the subscription to the target plan and seats under its optimistic version,
 * settles the prorated difference, stores the change and audits it.
 *
 * <p>The subscription update goes first, so a lost version race refuses the change before any other write.
 */
public class PlanChangeRecorder {

    private final SubscriptionRepository subscriptions;
    private final PlanChangeSettlement settlement;
    private final PlanChangeRepository changes;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public PlanChangeRecorder(
            SubscriptionRepository subscriptions,
            PlanChangeSettlement settlement,
            PlanChangeRepository changes,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.subscriptions = subscriptions;
        this.settlement = settlement;
        this.changes = changes;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    PlanChange record(String idempotencyKey, PlanChangeEvaluation evaluation) {
        ProrationRequest request = evaluation.request();
        Subscription current = request.subscription();
        Subscription changed = SubscriptionPolicy.changePlan(current, request.targetPlan().code(), request.targetSeats());
        if (!subscriptions.update(changed, current.version())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", current.id());
        }
        String changeId = ids.nextId();
        Optional<String> invoiceId = settlement.settle(changeId, evaluation);
        PlanChange change = new PlanChange(changeId, idempotencyKey, evaluation.quote(), invoiceId, clock.instant());
        changes.insert(change);
        audit.append("SUBSCRIPTION", current.id(), "SUBSCRIPTION_PLAN_CHANGED", payload(evaluation.quote()));
        return change;
    }

    private static String payload(PlanChangeQuote quote) {
        return "fromPlan=" + quote.fromPlanCode() + ",toPlan=" + quote.toPlanCode()
                + ",fromSeats=" + quote.fromSeats() + ",toSeats=" + quote.toSeats()
                + ",effectiveDate=" + quote.effectiveDate() + ",netAmount=" + quote.netAmount();
    }
}
