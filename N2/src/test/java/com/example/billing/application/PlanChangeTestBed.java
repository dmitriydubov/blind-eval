package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.util.List;

/**
 * Organization with a paid BASIC_M x 2 subscription for March 2027 and a set of plans for plan change unit tests.
 */
final class PlanChangeTestBed {

    static final String MOMENT = "2027-03-17T10:00:00Z";

    final BillingTestFixture fx = new BillingTestFixture();
    final Account account;
    final Subscription subscription;
    final Invoice initialInvoice;

    PlanChangeTestBed() {
        plan("BASIC_M", "MONTHLY", "50.00", 1000L);
        plan("PRO_M", "MONTHLY", "120.00", 1500L);
        plan("LITE_M", "MONTHLY", "25.00", 500L);
        plan("PRO_Y", "ANNUAL", "1200.00", 1500L);
        plan("OLD_M", "MONTHLY", "40.00", 1000L);
        plan("OLD_Y", "ANNUAL", "400.00", 1000L);
        fx.planService.deactivate("OLD_M");
        fx.planService.deactivate("OLD_Y");
        fx.setNow(Instant.parse("2027-03-10T08:00:00Z"));
        account = fx.accountService.create(new CreateAccountCommand("org-1", "Org One"));
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "BASIC_M", 2, "2027-03-01"));
        subscription = created.subscription();
        initialInvoice = created.initialInvoice();
    }

    PlanChangeTestBed paid() {
        fx.invoiceService.pay(initialInvoice.id());
        return this;
    }

    PlanChangeResult apply(String key, String plan, Integer seats, String effectiveAt) {
        return fx.planChangeService.apply(new PlanChangeCommand(subscription.id(), key, plan, seats, effectiveAt));
    }

    PlanChangeQuote quote(String plan, Integer seats, String effectiveAt) {
        return fx.planChangeService.quote(new PlanChangeCommand(subscription.id(), null, plan, seats, effectiveAt));
    }

    void grant(String amount) {
        fx.creditService.grant(new GrantCreditCommand(account.id(), "seed-1", amount, "Initial credit"));
    }

    String balance() {
        return fx.accountService.getById(account.id()).creditBalance().toString();
    }

    Subscription current() {
        return fx.subscriptionService.getById(subscription.id());
    }

    List<CreditEntry> journal() {
        return fx.creditService.history(account.id());
    }

    int invoiceCount() {
        return fx.invoiceService.listByAccount(account.id()).size();
    }

    private void plan(String code, String cycle, String price, long units) {
        fx.planService.create(new CreatePlanCommand(code, code, "GROWTH", cycle, price, units, "0.10"));
    }
}
