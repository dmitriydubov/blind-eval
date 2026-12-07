package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.Subscription;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quotes and applies plan or seat changes inside the current billing period and lists the applied ones.
 *
 * <p>Refusals go in the order: invalid field, unknown subscription, idempotent replay (applying only), then the checks
 * of {@link PlanChangeEvaluator}. Applying locks the organization row and re-reads the subscription under the lock; a
 * subscription changed meanwhile by an operation that does not take the lock fails the optimistic version check with
 * CONCURRENT_MODIFICATION and the whole change rolls back.
 */
public class PlanChangeService {

    private final SubscriptionRepository subscriptions;
    private final AccountService accounts;
    private final PlanChangeRepository changes;
    private final PlanChangeEvaluator evaluator;
    private final PlanChangeRecorder recorder;

    public PlanChangeService(
            SubscriptionRepository subscriptions,
            AccountService accounts,
            PlanChangeRepository changes,
            PlanChangeEvaluator evaluator,
            PlanChangeRecorder recorder
    ) {
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.changes = changes;
        this.evaluator = evaluator;
        this.recorder = recorder;
    }

    public PlanChangeQuote quote(PlanChangeCommand cmd) {
        PlanChangeTarget target = PlanChangeInput.target(cmd);
        Subscription subscription = findByPathId(cmd.subscriptionId());
        Account account = accounts.getById(subscription.accountId());
        return evaluator.evaluate(subscription, account, target).quote();
    }

    @Transactional
    public PlanChangeResult apply(PlanChangeCommand cmd) {
        String key = PlanChangeInput.key(cmd);
        PlanChangeTarget target = PlanChangeInput.target(cmd);
        Account account = accounts.lockById(findByPathId(cmd.subscriptionId()).accountId());
        Subscription subscription = findByPathId(cmd.subscriptionId());
        Optional<PlanChange> existing = changes.findByIdempotencyKey(subscription.id(), key);
        if (existing.isPresent()) {
            return PlanChangeReplay.verify(existing.get(), target);
        }
        return new PlanChangeResult(recorder.record(key, evaluator.evaluate(subscription, account, target)), false);
    }

    public List<PlanChange> history(String rawSubscriptionId) {
        return changes.findByOwner(findByPathId(rawSubscriptionId).id());
    }

    private Subscription findByPathId(String rawId) {
        return InputValidator.asKey(rawId)
                .flatMap(subscriptions::findById)
                .orElseThrow(() -> BillingException.notFound(rawId));
    }
}
