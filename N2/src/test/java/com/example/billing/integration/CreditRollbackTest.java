package com.example.billing.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.example.billing.application.AccountService;
import com.example.billing.application.CreateAccountCommand;
import com.example.billing.application.CreatePlanCommand;
import com.example.billing.application.CreateSubscriptionCommand;
import com.example.billing.application.CreditEntryRepository;
import com.example.billing.application.CreditService;
import com.example.billing.application.GrantCreditCommand;
import com.example.billing.application.InvoiceService;
import com.example.billing.application.PlanService;
import com.example.billing.application.SubscriptionService;
import com.example.billing.domain.Account;
import com.example.billing.domain.CreditEntry;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * A failed credit journal write rolls back the whole transaction on the real relational store: the subscription, its
 * invoice and the balance change written before the failure disappear.
 */
@Tag("no-mutate")
@SpringBootTest
class CreditRollbackTest {

    @MockitoSpyBean
    private CreditEntryRepository entries;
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
    private JdbcClient jdbc;

    @Test
    void failedJournalWriteRollsBackSubscriptionInvoiceAndBalance() {
        String plan = "P_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        plans.create(new CreatePlanCommand(plan, "Plan", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        Account account = accounts.create(new CreateAccountCommand("org-" + UUID.randomUUID(), "Rollback Org"));
        credits.grant(new GrantCreditCommand(account.id(), "seed-1", "50.00", "Initial credit"));
        doThrow(new DataAccessResourceFailureException("journal unavailable")).when(entries).insert(any(CreditEntry.class));

        assertThrows(DataAccessResourceFailureException.class,
                () -> subscriptions.create(new CreateSubscriptionCommand(account.id(), plan, 2, "2027-03-01")));

        assertEquals("50.00", accounts.getById(account.id()).creditBalance().toString());
        assertEquals(0, invoices.listByAccount(account.id()).size());
        Long subscriptionsLeft = jdbc.sql("SELECT COUNT(*) FROM subscriptions WHERE account_id = :id")
                .param("id", account.id()).query(Long.class).single();
        assertEquals(0L, subscriptionsLeft);
        assertEquals(1, credits.history(account.id()).size());
        assertFalse(accounts.getById(account.id()).creditBalance().isNegative());
    }
}
