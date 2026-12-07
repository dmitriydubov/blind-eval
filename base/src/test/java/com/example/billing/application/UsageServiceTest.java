package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.QuotaSnapshot;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.UsageRecord;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class UsageServiceTest {

    @Test
    void recordsIdempotentlyRejectsConflictsAndComputesQuota() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "50.00", 500L, "0.10"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-u", "Usage Org"));
        Subscription sub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 2, "2027-03-01")).subscription();

        UsageWriteResult first = fx.usageService.record(new RecordUsageCommand(
                sub.id(), "idem-1", "api_calls", 600L, "2027-03-10T10:00:00Z"));
        assertFalse(first.replayed());
        assertEquals("API_CALLS", first.record().metric());
        assertEquals(600L, first.record().units());

        UsageWriteResult replay = fx.usageService.record(new RecordUsageCommand(
                sub.id(), "idem-1", "API_CALLS", 600L, "2027-03-10T10:00:00Z"));
        assertTrue(replay.replayed());
        assertEquals(first.record().id(), replay.record().id());

        assertThrows(BillingException.class, () -> fx.usageService.record(new RecordUsageCommand(
                sub.id(), "idem-1", "STORAGE", 600L, "2027-03-10T10:00:00Z")));
        assertThrows(BillingException.class, () -> fx.usageService.record(new RecordUsageCommand(
                sub.id(), "idem-1", "API_CALLS", 601L, "2027-03-10T10:00:00Z")));
        BillingException tsConflict = assertThrows(BillingException.class, () -> fx.usageService.record(
                new RecordUsageCommand(sub.id(), "idem-1", "API_CALLS", 600L, "2027-03-10T10:00:01Z")));
        assertEquals("IDEMPOTENCY_CONFLICT", tsConflict.code());

        fx.usageService.record(new RecordUsageCommand(
                sub.id(), "idem-2", "API_CALLS", 550L, "2027-03-15T00:00:00Z"));
        assertEquals(2, fx.usageService.listBySubscription(sub.id()).size());

        QuotaSnapshot quota = fx.usageService.getQuota(sub.id());
        assertEquals(1000L, quota.includedUnits());
        assertEquals(1150L, quota.usedUnits());
        assertEquals(150L, quota.overageUnits());
        assertEquals("15.00", quota.estimatedOverage().toString());
    }

    @Test
    void rejectsOutsidePeriodPausedSubscriptionsAndHandlesConcurrentInsertRace() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "50.00", 500L, "0.10"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-r", "Race Org"));
        Subscription sub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 1, "2027-03-01")).subscription();

        BillingException outside = assertThrows(BillingException.class, () -> fx.usageService.record(
                new RecordUsageCommand(sub.id(), "k-out", "API_CALLS", 10L, "2027-04-01T00:00:00Z")));
        assertEquals("USAGE_OUTSIDE_PERIOD", outside.code());

        fx.usageService.record(new RecordUsageCommand(
                sub.id(), "k-before-pause", "API_CALLS", 5L, "2027-03-04T00:00:00Z"));
        fx.subscriptionService.pause(sub.id());
        UsageWriteResult replayWhilePaused = fx.usageService.record(new RecordUsageCommand(
                sub.id(), "k-before-pause", "API_CALLS", 5L, "2027-03-04T00:00:00Z"));
        assertTrue(replayWhilePaused.replayed());

        BillingException paused = assertThrows(BillingException.class, () -> fx.usageService.record(
                new RecordUsageCommand(sub.id(), "k-paused", "API_CALLS", 10L, "2027-03-05T00:00:00Z")));
        assertEquals("SUBSCRIPTION_NOT_ACTIVE", paused.code());
        fx.subscriptionService.resume(sub.id());

        UsageRecord winner = new UsageRecord(
                "won-1", sub.id(), "k-race", "API_CALLS", 25L,
                Instant.parse("2027-03-06T00:00:00Z"), Instant.parse("2027-03-06T00:00:01Z"));
        fx.simulateUsageInsertRace(winner);
        UsageWriteResult raced = fx.usageService.record(
                new RecordUsageCommand(sub.id(), "k-race", "API_CALLS", 25L, "2027-03-06T00:00:00Z"));
        assertTrue(raced.replayed());
        assertEquals("won-1", raced.record().id());

        fx.simulateUsageInsertRace(null);
        BillingException missingWinner = assertThrows(BillingException.class, () -> fx.usageService.record(
                new RecordUsageCommand(sub.id(), "k-race-2", "API_CALLS", 25L, "2027-03-06T00:00:00Z")));
        assertEquals("IDEMPOTENCY_CONFLICT", missingWinner.code());
    }
}
