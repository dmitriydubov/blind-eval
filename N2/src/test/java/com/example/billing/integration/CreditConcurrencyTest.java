package com.example.billing.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.application.AccountService;
import com.example.billing.application.CreateAccountCommand;
import com.example.billing.application.CreatePlanCommand;
import com.example.billing.application.CreateSubscriptionCommand;
import com.example.billing.application.CreditGrantResult;
import com.example.billing.application.CreditService;
import com.example.billing.application.GrantCreditCommand;
import com.example.billing.application.InvoiceService;
import com.example.billing.application.PlanService;
import com.example.billing.application.SubscriptionService;
import com.example.billing.domain.Account;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.CreditPolicy;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Money;
import com.example.billing.integration.Concurrently.Outcome;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Concurrent credit grants, invoice issues and invoice status changes of one organization on the real relational
 * store: the balance never goes negative, credit is spent or returned once and the journal adds up to the balance.
 */
@Tag("no-mutate")
@SpringBootTest
class CreditConcurrencyTest {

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

    @Test
    void grantsWithDistinctKeysAllLandInJournalOrder() throws Exception {
        Account account = newAccount();
        List<Callable<CreditGrantResult>> tasks = new ArrayList<>();
        for (int i = 1; i <= Concurrently.MAX_THREADS; i++) {
            String key = "grant-" + i;
            tasks.add(() -> credits.grant(new GrantCreditCommand(account.id(), key, "10.00", "Parallel grant")));
        }

        List<Outcome<CreditGrantResult>> outcomes = Concurrently.run(tasks);

        assertTrue(outcomes.stream().allMatch(o -> o.value() != null && !o.value().replayed()));
        assertEquals("100.00", balance(account));
        List<CreditEntry> journal = credits.history(account.id());
        assertEquals(Concurrently.MAX_THREADS, journal.size());
        assertJournalAddsUp(journal, account);
    }

    @Test
    void grantsWithOneKeyChangeTheBalanceOnce() throws Exception {
        Account account = newAccount();
        List<Callable<CreditGrantResult>> same = new ArrayList<>();
        for (int i = 0; i < Concurrently.MAX_THREADS; i++) {
            same.add(() -> credits.grant(new GrantCreditCommand(account.id(), "grant-1", "25.00", "SLA compensation")));
        }
        List<Outcome<CreditGrantResult>> replays = Concurrently.run(same);
        assertEquals(1, replays.stream().filter(o -> o.value() != null && !o.value().replayed()).count());
        assertEquals(Concurrently.MAX_THREADS - 1, replays.stream().filter(o -> o.value() != null && o.value().replayed()).count());

        List<Callable<CreditGrantResult>> conflicting = new ArrayList<>();
        for (int i = 1; i <= Concurrently.MAX_THREADS; i++) {
            String amount = i + ".00";
            conflicting.add(() -> credits.grant(new GrantCreditCommand(account.id(), "grant-2", amount, "Other")));
        }
        List<Outcome<CreditGrantResult>> conflicts = Concurrently.run(conflicting);
        assertEquals(1, conflicts.stream().filter(o -> o.value() != null).count());
        assertEquals(Concurrently.MAX_THREADS - 1, conflicts.stream().filter(o -> "IDEMPOTENCY_CONFLICT".equals(o.failure())).count());
        assertEquals(2, credits.history(account.id()).size());
        assertJournalAddsUp(credits.history(account.id()), account);
    }

    @Test
    void parallelIssuesAndGrantsNeverOverspendTheBalance() throws Exception {
        String plan = newPlan("45.00", "0.10");
        List<Account> owners = new ArrayList<>();
        List<Callable<Object>> tasks = new ArrayList<>();
        Account shared = newAccount();
        credits.grant(new GrantCreditCommand(shared.id(), "seed-1", "100.00", "Initial credit"));
        subscriptions.create(new CreateSubscriptionCommand(shared.id(), plan, 2, "2025-01-01"));
        for (int i = 0; i < 5; i++) {
            String key = "top-up-" + i;
            tasks.add(() -> credits.grant(new GrantCreditCommand(shared.id(), key, "30.00", "Top up")));
        }
        String subscriptionId = invoices.listByAccount(shared.id()).get(0).subscriptionId();
        tasks.add(() -> invoices.closePeriod(subscriptionId));
        tasks.add(() -> invoices.closePeriod(subscriptionId));
        owners.add(shared);

        List<Outcome<Object>> outcomes = Concurrently.run(tasks);

        assertTrue(outcomes.stream().noneMatch(o -> o.value() == null && !o.failure().equals("PERIOD_NOT_ENDED")),
                outcomes.toString());
        for (Account owner : owners) {
            assertFalse(Money.parse(balance(owner)).isNegative());
            assertJournalAddsUp(credits.history(owner.id()), owner);
            Money applied = Money.ZERO;
            for (Invoice invoice : invoices.listByAccount(owner.id())) {
                applied = applied.add(invoice.creditApplied());
            }
            assertEquals(applied, sumOf(credits.history(owner.id()), CreditEntryType.INVOICE_APPLIED));
        }
    }

    @Test
    void racingVoidsAndPaymentsSettleAnInvoiceOnce() throws Exception {
        String plan = newPlan("45.00", "0.10");
        Account account = newAccount();
        credits.grant(new GrantCreditCommand(account.id(), "seed-1", "60.00", "Initial credit"));
        Invoice invoice = subscriptions.create(new CreateSubscriptionCommand(account.id(), plan, 2, "2025-01-01"))
                .initialInvoice();
        List<Callable<Invoice>> tasks = new ArrayList<>();
        for (int i = 0; i < Concurrently.MAX_THREADS; i++) {
            tasks.add(i % 2 == 0 ? () -> invoices.voidInvoice(invoice.id()) : () -> invoices.pay(invoice.id()));
        }

        List<Outcome<Invoice>> outcomes = Concurrently.run(tasks);

        assertEquals(1, outcomes.stream().filter(o -> o.value() != null).count(), outcomes.toString());
        assertEquals(Concurrently.MAX_THREADS - 1, outcomes.stream().filter(o -> "INVOICE_NOT_OPEN".equals(o.failure())).count());
        List<CreditEntry> journal = credits.history(account.id());
        assertTrue(sumOf(journal, CreditEntryType.INVOICE_VOID_RESTORED).compareTo(Money.parse("60.00")) <= 0);
        assertJournalAddsUp(journal, account);
    }

    @Test
    void grantRacingSuspensionEitherLandsBeforeOrIsRefused() throws Exception {
        Account account = newAccount();
        List<Callable<Object>> tasks = List.of(
                () -> credits.grant(new GrantCreditCommand(account.id(), "grant-1", "15.00", "SLA compensation")),
                () -> accounts.suspend(account.id()));

        List<Outcome<Object>> outcomes = Concurrently.run(tasks);

        assertTrue(outcomes.get(1).value() != null);
        String expected = outcomes.get(0).value() != null ? "15.00" : "0.00";
        assertEquals(expected, balance(account));
        assertTrue(outcomes.get(0).value() != null || "ACCOUNT_SUSPENDED".equals(outcomes.get(0).failure()));
        assertEquals("SUSPENDED", accounts.getById(account.id()).status().name());
    }

    private Account newAccount() {
        return accounts.create(new CreateAccountCommand("org-" + UUID.randomUUID(), "Concurrent Org"));
    }

    private String newPlan(String price, String overagePrice) {
        String code = "P_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        plans.create(new CreatePlanCommand(code, "Plan", "GROWTH", "MONTHLY", price, 500L, overagePrice));
        return code;
    }

    private String balance(Account account) {
        return accounts.getById(account.id()).creditBalance().toString();
    }

    static Money sumOf(List<CreditEntry> journal, CreditEntryType type) {
        Money sum = Money.ZERO;
        for (CreditEntry entry : journal) {
            if (entry.type() == type) {
                sum = sum.add(entry.amount());
            }
        }
        return sum;
    }

    /** Each entry moves the previous balance by its amount, and the last balance is the organization's balance. */
    private void assertJournalAddsUp(List<CreditEntry> journal, Account account) {
        Money running = Money.ZERO;
        for (CreditEntry entry : journal) {
            running = CreditPolicy.balanceAfter(running, entry.type(), entry.amount());
            assertEquals(running, entry.balanceAfter());
            assertFalse(running.isNegative());
        }
        assertEquals(running.toString(), balance(account));
    }
}
