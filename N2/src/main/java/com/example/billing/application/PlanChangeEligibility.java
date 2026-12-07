package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Plan;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.ProrationRequest;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Refuses a plan change that breaks a business rule, checking the rules in a fixed order and failing on the first.
 *
 * <p>Order: subscription ACTIVE, organization not SUSPENDED, target plan active unless it is the current plan, same
 * billing cycle, plan or seats actually change, effective date inside the change window, no OPEN invoice of the
 * subscription, usage of the period not above the new quota. The change window is
 * [max(periodStart, effective date of the last applied change), periodEnd): days before the last change were paid at
 * the earlier plan, and prorating from an earlier date would reprice them at the current plan they were never paid at.
 */
public class PlanChangeEligibility {

    private final InvoiceRepository invoices;
    private final UsageService usage;
    private final PlanChangeRepository changes;

    public PlanChangeEligibility(InvoiceRepository invoices, UsageService usage, PlanChangeRepository changes) {
        this.invoices = invoices;
        this.usage = usage;
        this.changes = changes;
    }

    public void verify(ProrationRequest request, Account account) {
        requireActiveSubscription(request.subscription());
        requireActiveAccount(account);
        requireAvailablePlan(request);
        requireSameCycle(request);
        requireEffectiveChange(request);
        requireWithinWindow(request);
        requireNoOpenInvoice(request.subscription());
        requireQuotaFits(request);
    }

    private static void requireActiveSubscription(Subscription subscription) {
        if (subscription.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", subscription.status().name());
        }
    }

    private static void requireActiveAccount(Account account) {
        if (account.status() == AccountStatus.SUSPENDED) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }
    }

    private static void requireAvailablePlan(ProrationRequest request) {
        Plan target = request.targetPlan();
        if (!target.active() && !target.code().equals(request.subscription().planCode())) {
            throw BillingException.unprocessable("PLAN_INACTIVE", target.code());
        }
    }

    private static void requireSameCycle(ProrationRequest request) {
        if (request.targetPlan().cycle() != request.currentPlan().cycle()) {
            throw BillingException.unprocessable("CYCLE_CHANGE_NOT_SUPPORTED",
                    request.currentPlan().cycle() + "->" + request.targetPlan().cycle());
        }
    }

    private static void requireEffectiveChange(ProrationRequest request) {
        Subscription subscription = request.subscription();
        if (request.targetPlan().code().equals(subscription.planCode()) && request.targetSeats() == subscription.seats()) {
            throw BillingException.unprocessable("NO_EFFECTIVE_CHANGE", subscription.id());
        }
    }

    private void requireWithinWindow(ProrationRequest request) {
        LocalDate date = request.effectiveDate();
        Subscription subscription = request.subscription();
        if (date.isBefore(windowStart(subscription)) || !date.isBefore(subscription.periodEnd())) {
            throw BillingException.unprocessable("CHANGE_OUTSIDE_PERIOD", date.toString());
        }
    }

    private LocalDate windowStart(Subscription subscription) {
        List<PlanChange> history = changes.findByOwner(subscription.id());
        if (history.isEmpty()) {
            return subscription.periodStart();
        }
        LocalDate lastChange = history.get(history.size() - 1).quote().effectiveDate();
        return lastChange.isAfter(subscription.periodStart()) ? lastChange : subscription.periodStart();
    }

    private void requireNoOpenInvoice(Subscription subscription) {
        Optional<Invoice> open = invoices.findFirstOpenBySubscription(subscription.id());
        if (open.isPresent()) {
            throw BillingException.unprocessable("UNPAID_INVOICE_EXISTS", open.get().id());
        }
    }

    private void requireQuotaFits(ProrationRequest request) {
        Subscription subscription = request.subscription();
        long used = usage.sumUsedUnits(subscription.id(), subscription.periodStart(), subscription.periodEnd());
        long quota = Math.multiplyExact(request.targetPlan().includedUnits(), request.targetSeats());
        if (used > quota) {
            throw BillingException.unprocessable("QUOTA_ALREADY_EXCEEDED", String.valueOf(used));
        }
    }
}
