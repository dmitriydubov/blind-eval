package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
import com.example.billing.domain.SubscriptionStatus;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Credit grants, subscription creation, period closing, invoice voiding and plan changes lock the organization row
 * before any write and read the subscription again after the lock, so a change committed while they waited for the
 * lock is seen; paying locks the invoice row. Pause, resume and cancel do not take the organization lock.
 */
class LockOrderTest {

    private static final Set<String> WRITES = Set.of(
            "SubscriptionRepository.insert", "SubscriptionRepository.update", "InvoiceRepository.insert",
            "InvoiceRepository.updateOpenStatus", "AccountRepository.updateCreditBalance", "CreditEntryRepository.insert",
            "PlanChangeRepository.insert", "AuditEventRepository.append");

    private final BillingTestFixture base = new BillingTestFixture();
    private final List<String> calls = new ArrayList<>();
    private Runnable onLock = () -> { };

    private final AccountRepository accounts = recording(AccountRepository.class, base.accounts);
    private final SubscriptionRepository subscriptions = recording(SubscriptionRepository.class, base.subscriptions);
    private final InvoiceRepository invoices = recording(InvoiceRepository.class, base.invoices);
    private final CreditEntryRepository entries = recording(CreditEntryRepository.class, base.credit.entries);
    private final PlanChangeRepository changes = recording(PlanChangeRepository.class, base.credit.changes);
    private final AuditService audit = new AuditService(recording(AuditEventRepository.class, base.auditEvents), base.ids,
            base.clock);
    private final AccountService accountService = new AccountService(accounts, audit, base.ids, base.clock);
    private final CreditLedger ledger = new CreditLedger(accounts, entries, audit, base.ids, base.clock);
    private final InvoiceIssuer issuer = new InvoiceIssuer(invoices, ledger, audit);
    private final SubscriptionService subscriptionService = new SubscriptionService(subscriptions, accountService,
            base.planService, issuer, audit, base.ids, base.clock);
    private final UsageService usageService = new UsageService(base.usage, subscriptionService, base.planService, base.ids,
            base.clock);
    private final InvoiceService invoiceService = new InvoiceService(invoices, subscriptions, accountService,
            base.planService, usageService, issuer, audit, base.ids, base.clock);
    private final CreditService creditService = new CreditService(accountService, entries, ledger);
    private final PlanChangeService planChangeService = new PlanChangeService(subscriptions, accountService, changes,
            new PlanChangeEvaluator(base.planService, new PlanChangeEligibility(invoices, usageService, changes), base.clock),
            new PlanChangeRecorder(subscriptions, new PlanChangeSettlement(issuer, ledger, base.ids), changes, audit,
                    base.ids, base.clock));

    private final Account account;
    private Subscription subscription;

    LockOrderTest() {
        base.planService.create(new CreatePlanCommand("BASIC_M", "Basic", "GROWTH", "MONTHLY", "50.00", 1000L, "0.10"));
        base.planService.create(new CreatePlanCommand("PRO_M", "Pro", "GROWTH", "MONTHLY", "120.00", 1500L, "0.05"));
        account = accountService.create(new CreateAccountCommand("org-1", "Org One"));
        creditService.grant(new GrantCreditCommand(account.id(), "seed-1", "1000.00", "Initial credit"));
        subscription = subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "BASIC_M", 2, "2027-03-01")).subscription();
    }

    @Test
    void grantLocksTheOrganizationBeforeWriting() {
        calls.clear();
        creditService.grant(new GrantCreditCommand(account.id(), "grant-2", "5.00", "Top up"));
        assertLockedFirst("AccountRepository.lockById");
    }

    @Test
    void subscriptionCreationLocksTheOrganizationBeforeWriting() {
        subscriptionService.cancel(subscription.id());
        calls.clear();
        subscriptionService.create(new CreateSubscriptionCommand(account.id(), "PRO_M", 1, "2027-03-01"));
        assertLockedFirst("AccountRepository.lockById");
    }

    @Test
    void periodClosingLocksTheOrganizationAndReadsTheSubscriptionAgain() {
        base.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        onLock = this::bumpSubscriptionVersion;
        calls.clear();
        PeriodCloseResult closed = invoiceService.closePeriod(subscription.id());
        assertLockedFirst("AccountRepository.lockById");
        assertEquals(subscription.version() + 3, closed.subscription().version());
    }

    @Test
    void voidingLocksTheOrganizationThenTheInvoice() {
        Account other = accountService.create(new CreateAccountCommand("org-2", "Org Two"));
        String invoiceId = subscriptionService.create(new CreateSubscriptionCommand(other.id(), "BASIC_M", 1, "2027-03-01"))
                .initialInvoice().id();
        calls.clear();
        invoiceService.voidInvoice(invoiceId);
        assertTrue(calls.indexOf("AccountRepository.lockById") < calls.indexOf("InvoiceRepository.lockById"), calls.toString());
        assertLockedFirst("AccountRepository.lockById");
    }

    @Test
    void planChangeLocksTheOrganizationAndReadsTheSubscriptionAgain() {
        onLock = this::bumpSubscriptionVersion;
        calls.clear();
        PlanChangeResult result = planChangeService.apply(
                new PlanChangeCommand(subscription.id(), "chg-1", "PRO_M", 4, "2027-03-17T10:00:00Z"));
        assertLockedFirst("AccountRepository.lockById");
        assertEquals(subscription.version() + 3, subscriptionService.getById(subscription.id()).version());
        assertEquals("PRO_M", result.change().quote().toPlanCode());
    }

    @Test
    void payingLocksTheInvoiceBeforeChangingIt() {
        Account other = accountService.create(new CreateAccountCommand("org-2", "Org Two"));
        String invoiceId = subscriptionService.create(new CreateSubscriptionCommand(other.id(), "BASIC_M", 1, "2027-03-01"))
                .initialInvoice().id();
        calls.clear();
        invoiceService.pay(invoiceId);
        assertLockedFirst("InvoiceRepository.lockById");
    }

    /** A pause and resume committed by another request while this one waited for the organization lock. */
    private void bumpSubscriptionVersion() {
        onLock = () -> { };
        Subscription current = base.subscriptions.findById(subscription.id()).orElseThrow();
        Subscription paused = SubscriptionPolicy.withStatus(current, SubscriptionStatus.PAUSED);
        base.subscriptions.update(paused, current.version());
        base.subscriptions.update(SubscriptionPolicy.withStatus(paused, SubscriptionStatus.ACTIVE), paused.version());
    }

    private void assertLockedFirst(String lock) {
        int locked = calls.indexOf(lock);
        assertTrue(locked >= 0, calls.toString());
        for (int i = 0; i < locked; i++) {
            assertTrue(!WRITES.contains(calls.get(i)), "write before the lock: " + calls);
        }
        assertTrue(calls.stream().anyMatch(WRITES::contains), calls.toString());
    }

    @SuppressWarnings("unchecked")
    private <T> T recording(Class<T> port, T target) {
        return (T) Proxy.newProxyInstance(port.getClassLoader(), new Class<?>[] {port}, (proxy, method, args) -> {
            String call = port.getSimpleName() + "." + method.getName();
            calls.add(call);
            if ("AccountRepository.lockById".equals(call)) {
                onLock.run();
            }
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException ex) {
                throw ex.getCause();
            }
        });
    }
}
