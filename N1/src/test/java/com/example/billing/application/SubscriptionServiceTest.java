package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.Account;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionStatus;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class SubscriptionServiceTest {

    @Test
    void createsSubscriptionWithInitialRecurringInvoiceAndEnforcesGuards() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "50.00", 1000L, "0.05"));
        fx.planService.create(new CreatePlanCommand("OLD", "Old", "STARTER", "MONTHLY", "15.00", 100L, "0.10"));
        fx.planService.deactivate("OLD");
        Account account = fx.accountService.create(new CreateAccountCommand("org-1", "Org One"));

        fx.accountService.suspend(account.id());
        BillingException suspendedErr = assertThrows(BillingException.class, () -> fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 2, "2027-03-01")));
        assertEquals("ACCOUNT_SUSPENDED", suspendedErr.code());
        fx.accountService.activate(account.id());

        BillingException inactiveErr = assertThrows(BillingException.class, () -> fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "OLD", 2, "2027-03-01")));
        assertEquals("PLAN_INACTIVE", inactiveErr.code());

        SubscriptionCreationResult res = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "pro", 3, "2027-03-01"));
        assertEquals(SubscriptionStatus.ACTIVE, res.subscription().status());
        assertEquals(LocalDate.of(2027, 3, 1), res.subscription().periodStart());
        assertEquals(LocalDate.of(2027, 4, 1), res.subscription().periodEnd());
        assertEquals(1L, res.subscription().version());
        assertEquals(InvoiceKind.RECURRING, res.initialInvoice().kind());
        assertEquals(InvoiceStatus.OPEN, res.initialInvoice().status());
        assertEquals("150.00", res.initialInvoice().total().toString());
        assertEquals(1, fx.auditService.listByEntity("SUBSCRIPTION", res.subscription().id()).size());
        assertEquals(1, fx.auditService.listByEntity("INVOICE", res.initialInvoice().id()).size());

        BillingException dupActive = assertThrows(BillingException.class, () -> fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 1, "2027-03-01")));
        assertEquals("ACTIVE_SUBSCRIPTION_EXISTS", dupActive.code());
    }

    @Test
    void pausesResumesCancelsAndHandlesOptimisticLockFailures() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "50.00", 1000L, "0.05"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-2", "Org Two"));
        Subscription sub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 2, "2027-03-01")).subscription();

        BillingException missingSub = assertThrows(
                BillingException.class, () -> fx.subscriptionService.getById("missing-sub"));
        assertEquals(BillingException.Kind.NOT_FOUND, missingSub.kind());

        BillingException notPaused = assertThrows(BillingException.class, () -> fx.subscriptionService.resume(sub.id()));
        assertEquals("SUBSCRIPTION_NOT_PAUSED", notPaused.code());

        Subscription paused = fx.subscriptionService.pause(sub.id());
        assertEquals(SubscriptionStatus.PAUSED, paused.status());
        assertEquals(2L, paused.version());

        BillingException notActive = assertThrows(BillingException.class, () -> fx.subscriptionService.pause(sub.id()));
        assertEquals("SUBSCRIPTION_NOT_ACTIVE", notActive.code());

        Subscription resumed = fx.subscriptionService.resume(sub.id());
        assertEquals(SubscriptionStatus.ACTIVE, resumed.status());
        assertEquals(3L, resumed.version());

        fx.setForceSubscriptionUpdateConflict(true);
        BillingException conflict = assertThrows(BillingException.class, () -> fx.subscriptionService.cancel(sub.id()));
        assertEquals("CONCURRENT_MODIFICATION", conflict.code());
        fx.setForceSubscriptionUpdateConflict(false);

        Subscription canceled = fx.subscriptionService.cancel(sub.id());
        assertEquals(SubscriptionStatus.CANCELED, canceled.status());

        BillingException alreadyCanceled = assertThrows(BillingException.class, () -> fx.subscriptionService.cancel(sub.id()));
        assertEquals("SUBSCRIPTION_ALREADY_CANCELED", alreadyCanceled.code());

        assertEquals(4, fx.auditService.listByEntity("SUBSCRIPTION", sub.id()).size());
    }
}
