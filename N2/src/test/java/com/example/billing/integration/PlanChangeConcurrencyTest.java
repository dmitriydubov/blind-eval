package com.example.billing.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.application.AccountService;
import com.example.billing.application.CreateAccountCommand;
import com.example.billing.application.CreatePlanCommand;
import com.example.billing.application.CreateSubscriptionCommand;
import com.example.billing.application.CreditService;
import com.example.billing.application.GrantCreditCommand;
import com.example.billing.application.InvoiceService;
import com.example.billing.application.PlanChangeCommand;
import com.example.billing.application.PlanChangeResult;
import com.example.billing.application.PlanChangeService;
import com.example.billing.application.PlanService;
import com.example.billing.application.SubscriptionService;
import com.example.billing.domain.Account;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.Subscription;
import com.example.billing.integration.Concurrently.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Concurrent plan changes of one subscription and their races with other subscription and invoice operations on the
 * real relational store: changes apply one after another, a lost race leaves no partial writes and nothing ends in 500.
 */
@Tag("no-mutate")
@SpringBootTest
class PlanChangeConcurrencyTest {

    private static final String MOMENT = "2025-01-15T10:00:00Z";
    private static final Set<String> ORDERLY_REFUSALS = Set.of(
            "CONCURRENT_MODIFICATION", "SUBSCRIPTION_NOT_ACTIVE", "CHANGE_OUTSIDE_PERIOD", "UNPAID_INVOICE_EXISTS",
            "INVOICE_NOT_OPEN", "PERIOD_NOT_ENDED", "NO_EFFECTIVE_CHANGE");

    @Autowired
    private AccountService accounts;
    @Autowired
    private PlanService plans;
    @Autowired
    private SubscriptionService subscriptions;
    @Autowired
    private InvoiceService invoices;
    @Autowired
    private CreditService credits;
    @Autowired
    private PlanChangeService changes;

    @Test
    void changesWithDistinctKeysApplyOneAfterAnother() throws Exception {
        Subscription sub = subscribe("10000.00");
        List<Callable<PlanChangeResult>> tasks = new ArrayList<>();
        for (int i = 0; i < Concurrently.MAX_THREADS; i++) {
            int seats = 3 + i;
            tasks.add(() -> changes.apply(new PlanChangeCommand(sub.id(), "chg-" + seats, sub.planCode(), seats, MOMENT)));
        }

        List<Outcome<PlanChangeResult>> outcomes = Concurrently.run(tasks);

        assertTrue(outcomes.stream().allMatch(o -> o.value() != null), outcomes.toString());
        List<PlanChange> history = changes.history(sub.id());
        assertEquals(Concurrently.MAX_THREADS, history.size());
        int seats = 2;
        for (PlanChange change : history) {
            assertEquals(seats, change.quote().fromSeats());
            seats = change.quote().toSeats();
        }
        Subscription current = subscriptions.getById(sub.id());
        assertEquals(seats, current.seats());
        assertEquals(sub.version() + Concurrently.MAX_THREADS, current.version());
        assertFalse(accounts.getById(sub.accountId()).creditBalance().isNegative());
    }

    @Test
    void oneKeyAppliesOnceAndConflictsOnOtherData() throws Exception {
        Subscription sub = subscribe("10000.00");
        List<Callable<PlanChangeResult>> same = new ArrayList<>();
        List<Callable<PlanChangeResult>> different = new ArrayList<>();
        for (int i = 0; i < Concurrently.MAX_THREADS; i++) {
            int seats = 3 + i;
            same.add(() -> changes.apply(new PlanChangeCommand(sub.id(), "chg-1", sub.planCode(), 4, MOMENT)));
            different.add(() -> changes.apply(new PlanChangeCommand(sub.id(), "chg-2", sub.planCode(), seats + 10, MOMENT)));
        }

        List<Outcome<PlanChangeResult>> replays = Concurrently.run(same);
        assertEquals(1, replays.stream().filter(o -> o.value() != null && !o.value().replayed()).count());
        assertEquals(Concurrently.MAX_THREADS - 1, replays.stream().filter(o -> o.value() != null && o.value().replayed()).count());

        List<Outcome<PlanChangeResult>> conflicts = Concurrently.run(different);
        assertEquals(1, conflicts.stream().filter(o -> o.value() != null).count());
        assertEquals(Concurrently.MAX_THREADS - 1, conflicts.stream().filter(o -> "IDEMPOTENCY_CONFLICT".equals(o.failure())).count());
        assertEquals(2, changes.history(sub.id()).size());
    }

    @Test
    void changeRacingPauseLeavesNoPartialChange() throws Exception {
        Subscription sub = subscribe("0.00");
        List<Callable<Object>> tasks = List.of(
                () -> changes.apply(new PlanChangeCommand(sub.id(), "chg-1", sub.planCode(), 1, MOMENT)),
                () -> subscriptions.pause(sub.id()));

        List<Outcome<Object>> outcomes = Concurrently.run(tasks);

        assertOrderly(outcomes);
        boolean changed = outcomes.get(0).value() != null;
        assertEquals(changed ? 1 : 0, changes.history(sub.id()).size());
        assertEquals(changed ? 1 : 2, subscriptions.getById(sub.id()).seats());
        String expectedBalance = changed ? changes.history(sub.id()).get(0).quote().creditAdded().toString() : "0.00";
        assertEquals(expectedBalance, accounts.getById(sub.accountId()).creditBalance().toString());
    }

    @Test
    void closingRacingChangeOrAnotherCloseRunsOneAtATime() throws Exception {
        Subscription sub = subscribe("10000.00");
        List<Callable<Object>> tasks = List.of(
                () -> invoices.closePeriod(sub.id()),
                () -> changes.apply(new PlanChangeCommand(sub.id(), "chg-1", sub.planCode(), 4, MOMENT)),
                () -> invoices.closePeriod(sub.id()),
                () -> invoices.voidInvoice(invoices.listByAccount(sub.accountId()).get(0).id()));

        List<Outcome<Object>> outcomes = Concurrently.run(tasks);

        assertOrderly(outcomes);
        assertFalse(accounts.getById(sub.accountId()).creditBalance().isNegative());
        Subscription current = subscriptions.getById(sub.id());
        long closes = outcomes.stream().limit(3).filter(o -> o.value() != null).count() - (outcomes.get(1).value() != null ? 1 : 0);
        assertEquals(sub.version() + closes + changes.history(sub.id()).size(), current.version());
        for (Invoice invoice : invoices.listByAccount(sub.accountId())) {
            assertEquals(invoice.subtotal().subtract(invoice.creditApplied()), invoice.total());
        }
    }

    private void assertOrderly(List<? extends Outcome<?>> outcomes) {
        for (Outcome<?> outcome : outcomes) {
            assertTrue(outcome.value() != null || ORDERLY_REFUSALS.contains(outcome.failure()), outcomes.toString());
        }
    }

    private Subscription subscribe(String credit) {
        String code = "P_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        plans.create(new CreatePlanCommand(code, "Plan", "GROWTH", "MONTHLY", "50.00", 1000L, "0.10"));
        Account account = accounts.create(new CreateAccountCommand("org-" + UUID.randomUUID(), "Concurrent Org"));
        if (!"0.00".equals(credit)) {
            credits.grant(new GrantCreditCommand(account.id(), "seed-1", credit, "Initial credit"));
        }
        Subscription sub = subscriptions.create(new CreateSubscriptionCommand(account.id(), code, 2, "2025-01-01"))
                .subscription();
        invoices.listByAccount(account.id()).stream()
                .filter(i -> i.status().name().equals("OPEN"))
                .forEach(i -> invoices.pay(i.id()));
        return subscriptions.getById(sub.id());
    }
}
