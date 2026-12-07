package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.Plan;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.Proration;
import com.example.billing.domain.ProrationCalculator;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import com.example.billing.domain.SubscriptionStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Quotes and applies mid-period plan and/or seat changes with proration against the current billing period.
 *
 * <p>Quotes and applications run the same ordered checks; applying additionally resolves idempotent replays,
 * switches the subscription (optimistic version), issues a {@code PRORATION} invoice for a positive net amount
 * or credits the organization for a negative one, all in one transaction under the organization lock.
 */
public class PlanChangeService {

    private final PlanChangeRepository planChanges;
    private final SubscriptionService subscriptions;
    private final AccountService accounts;
    private final PlanService plans;
    private final UsageService usage;
    private final InvoiceRepository invoices;
    private final CreditService credits;
    private final IdGenerator ids;
    private final Clock clock;

    public PlanChangeService(
            PlanChangeRepository planChanges,
            SubscriptionService subscriptions,
            AccountService accounts,
            PlanService plans,
            UsageService usage,
            InvoiceRepository invoices,
            CreditService credits,
            IdGenerator ids,
            Clock clock
    ) {
        this.planChanges = planChanges;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.plans = plans;
        this.usage = usage;
        this.invoices = invoices;
        this.credits = credits;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Proration quote(PlanChangeCommand cmd) {
        ChangeRequest request = parse(cmd, false);
        Subscription subscription = subscriptions.getById(cmd.subscriptionId());
        Account account = accounts.getById(subscription.accountId());
        return evaluate(subscription, account, request).proration();
    }

    @Transactional
    public PlanChangeResult apply(PlanChangeCommand cmd) {
        ChangeRequest request = parse(cmd, true);
        Subscription subscription = subscriptions.lockForUpdate(cmd.subscriptionId());
        Optional<PlanChange> existing = planChanges.findByIdempotencyKey(subscription.id(), request.idempotencyKey());
        if (existing.isPresent()) {
            return verifyReplay(existing.get(), request);
        }
        Account account = accounts.lockById(subscription.accountId());
        Evaluation evaluation = evaluate(subscription, account, request);
        return new PlanChangeResult(persist(subscription, request, evaluation), false);
    }

    public List<PlanChange> listBySubscription(String rawSubscriptionId) {
        Subscription subscription = subscriptions.getById(rawSubscriptionId);
        return planChanges.findBySubscription(subscription.id());
    }

    private ChangeRequest parse(PlanChangeCommand cmd, boolean keyed) {
        String key = keyed ? InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey") : null;
        String targetPlanCode = InputValidator.requireCode(cmd.targetPlanCode(), "targetPlanCode");
        int targetSeats = ScalarValidator.requireSeats(cmd.targetSeats(), "targetSeats");
        Instant requestedAt = ScalarValidator.optionalInstant(cmd.effectiveAt(), "effectiveAt");
        Instant effectiveAt = requestedAt == null ? clock.instant() : requestedAt;
        return new ChangeRequest(key, targetPlanCode, targetSeats, requestedAt, effectiveAt);
    }

    private Evaluation evaluate(Subscription subscription, Account account, ChangeRequest request) {
        Plan target = plans.getByCode(request.targetPlanCode());
        if (subscription.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", subscription.status().name());
        }
        if (account.status() == AccountStatus.SUSPENDED) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }
        boolean samePlan = target.code().equals(subscription.planCode());
        if (!target.active() && !samePlan) {
            throw BillingException.unprocessable("PLAN_INACTIVE", target.code());
        }
        Plan current = samePlan ? target : plans.getByCode(subscription.planCode());
        if (target.cycle() != current.cycle()) {
            throw BillingException.unprocessable(
                    "CYCLE_CHANGE_NOT_SUPPORTED", current.cycle().name() + "->" + target.cycle().name());
        }
        if (samePlan && request.targetSeats() == subscription.seats()) {
            throw BillingException.unprocessable("NO_EFFECTIVE_CHANGE", subscription.id());
        }
        LocalDate effectiveDate = SubscriptionPolicy.utcDate(request.effectiveAt());
        if (!SubscriptionPolicy.isWithinPeriod(effectiveDate, subscription.periodStart(), subscription.periodEnd())) {
            throw BillingException.unprocessable("CHANGE_OUTSIDE_PERIOD", effectiveDate.toString());
        }
        invoices.findFirstOpenBySubscription(subscription.id()).ifPresent(open -> {
            throw BillingException.unprocessable("UNPAID_INVOICE_EXISTS", open.id());
        });
        long usedUnits = usage.sumUsedUnits(subscription.id(), subscription.periodStart(), subscription.periodEnd());
        if (usedUnits > Math.multiplyExact(target.includedUnits(), request.targetSeats())) {
            throw BillingException.unprocessable("QUOTA_ALREADY_EXCEEDED", String.valueOf(usedUnits));
        }
        Proration proration = ProrationCalculator.quote(
                subscription, current, target, request.targetSeats(), effectiveDate, account.creditBalance());
        return new Evaluation(proration, current, target, request.effectiveAt());
    }

    private PlanChange persist(Subscription subscription, ChangeRequest request, Evaluation evaluation) {
        Proration proration = evaluation.proration();
        String invoiceId = proration.netAmount().isPositive() ? ids.nextId() : null;
        PlanChange change = new PlanChange(ids.nextId(), request.idempotencyKey(), proration, invoiceId, clock.instant());
        subscriptions.applyPlanChange(subscription, change);
        if (invoiceId != null) {
            credits.issueInvoice(InvoiceCalculator.prorationInvoice(
                    new InvoiceDraft(invoiceId, subscription, evaluation.effectiveAt()),
                    proration,
                    evaluation.currentPlan(),
                    evaluation.targetPlan()));
        }
        planChanges.insert(change);
        if (proration.creditAdded().isPositive()) {
            credits.creditPlanChange(subscription.accountId(), proration.creditAdded(), change.id(), subscription.id());
        }
        return change;
    }

    private static PlanChangeResult verifyReplay(PlanChange existing, ChangeRequest request) {
        Proration stored = existing.proration();
        boolean sameDate = request.requestedAt() == null
                || SubscriptionPolicy.utcDate(request.requestedAt()).equals(stored.effectiveDate());
        boolean samePlan = stored.toPlanCode().equals(request.targetPlanCode());
        if (!samePlan || stored.toSeats() != request.targetSeats() || !sameDate) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new PlanChangeResult(existing, true);
    }

    private record ChangeRequest(
            String idempotencyKey,
            String targetPlanCode,
            int targetSeats,
            Instant requestedAt,
            Instant effectiveAt
    ) {
    }

    private record Evaluation(Proration proration, Plan currentPlan, Plan targetPlan, Instant effectiveAt) {
    }
}
