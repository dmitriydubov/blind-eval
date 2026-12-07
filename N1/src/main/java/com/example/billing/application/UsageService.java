package com.example.billing.application;

import com.example.billing.domain.Plan;
import com.example.billing.domain.QuotaSnapshot;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import com.example.billing.domain.SubscriptionStatus;
import com.example.billing.domain.UsageRecord;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records idempotent usage events and computes live quota snapshots.
 */
public class UsageService {

    private final UsageRepository usage;
    private final SubscriptionService subscriptions;
    private final PlanService plans;
    private final IdGenerator ids;
    private final Clock clock;

    public UsageService(
            UsageRepository usage,
            SubscriptionService subscriptions,
            PlanService plans,
            IdGenerator ids,
            Clock clock
    ) {
        this.usage = usage;
        this.subscriptions = subscriptions;
        this.plans = plans;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public UsageWriteResult record(RecordUsageCommand cmd) {
        Subscription subscription = subscriptions.getById(cmd.subscriptionId());
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        String metric = InputValidator.requireCode(cmd.metric(), "metric");
        long units = ScalarValidator.requirePositiveLong(cmd.units(), "units");
        Instant recordedAt = ScalarValidator.requireInstant(cmd.recordedAt(), "recordedAt");
        Optional<UsageRecord> existing = usage.findByIdempotencyKey(subscription.id(), key);
        if (existing.isPresent()) {
            return verifyReplay(existing.get(), metric, units, recordedAt);
        }
        ensureEligibleForUsage(subscription, recordedAt);
        UsageRecord candidate = new UsageRecord(ids.nextId(), subscription.id(), key, metric, units, recordedAt, clock.instant());
        if (!usage.insertIfAbsent(candidate)) {
            UsageRecord raced = usage.findByIdempotencyKey(subscription.id(), key)
                    .orElseThrow(() -> BillingException.conflict("IDEMPOTENCY_CONFLICT", key));
            return verifyReplay(raced, metric, units, recordedAt);
        }
        return new UsageWriteResult(candidate, false);
    }

    public QuotaSnapshot getQuota(String rawSubscriptionId) {
        Subscription subscription = subscriptions.getById(rawSubscriptionId);
        Plan plan = plans.getByCode(subscription.planCode());
        long used = sumUsedUnits(subscription.id(), subscription.periodStart(), subscription.periodEnd());
        return SubscriptionPolicy.evaluateQuota(subscription, plan, used);
    }

    public List<UsageRecord> listBySubscription(String rawSubscriptionId) {
        Subscription subscription = subscriptions.getById(rawSubscriptionId);
        return usage.findBySubscription(subscription.id());
    }

    public long sumUsedUnits(String subscriptionId, LocalDate periodStart, LocalDate periodEnd) {
        Instant startInclusive = periodStart.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant endExclusive = periodEnd.atStartOfDay().toInstant(ZoneOffset.UTC);
        return usage.sumUnitsInPeriod(subscriptionId, startInclusive, endExclusive);
    }

    private static void ensureEligibleForUsage(Subscription subscription, Instant recordedAt) {
        if (subscription.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", subscription.status().name());
        }
        if (!SubscriptionPolicy.isWithinPeriod(recordedAt, subscription.periodStart(), subscription.periodEnd())) {
            throw BillingException.unprocessable("USAGE_OUTSIDE_PERIOD", recordedAt.toString());
        }
    }

    private static UsageWriteResult verifyReplay(UsageRecord existing, String metric, long units, Instant recordedAt) {
        List<Object> stored = List.of(existing.metric(), existing.units(), existing.recordedAt());
        List<Object> incoming = List.of(metric, units, recordedAt);
        if (!stored.equals(incoming)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new UsageWriteResult(existing, true);
    }
}
