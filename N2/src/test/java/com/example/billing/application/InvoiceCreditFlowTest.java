package com.example.billing.application;

import static com.example.billing.application.CreditServiceTest.assertRefused;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.Account;
import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class InvoiceCreditFlowTest {

    private static final Instant ISSUED = Instant.parse("2027-03-01T08:00:00Z");

    private final BillingTestFixture fx = new BillingTestFixture();
    private final Account account = fx.accountService.create(new CreateAccountCommand("org-1", "Org One"));

    InvoiceCreditFlowTest() {
        fx.planService.create(new CreatePlanCommand("PLAN_A", "Plan A", "GROWTH", "MONTHLY", "45.00", 500L, "0.10"));
        fx.planService.create(new CreatePlanCommand("PLAN_Z", "Plan Z", "GROWTH", "MONTHLY", "40.00", 500L, "0.00"));
        fx.setNow(ISSUED);
    }

    @Test
    void initialInvoiceWithoutBalanceStaysOpenWithoutJournal() {
        Invoice invoice = subscribe("PLAN_A").initialInvoice();
        assertEquals("0.00", invoice.creditApplied().toString());
        assertEquals("90.00", invoice.total().toString());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals(List.of(), fx.creditService.history(account.id()));
        assertEquals(List.of("ACCOUNT_CREATED"), accountEventTypes());
        assertEquals("kind=RECURRING,total=90.00", invoiceEvents(invoice).get(0).payload());
    }

    @Test
    void initialInvoiceSpendsBalanceBelowItsSubtotal() {
        grant("89.99");
        Invoice invoice = subscribe("PLAN_A").initialInvoice();

        assertEquals("89.99", invoice.creditApplied().toString());
        assertEquals("0.01", invoice.total().toString());
        assertEquals(InvoiceStatus.OPEN, invoice.status());
        assertEquals(invoice, fx.invoiceService.getById(invoice.id()));
        assertEquals("0.00", balance());
        CreditEntry applied = lastEntry();
        assertEquals(CreditEntryType.INVOICE_APPLIED, applied.type());
        assertEquals("89.99", applied.amount().toString());
        assertEquals("0.00", applied.balanceAfter().toString());
        assertEquals(Optional.of(invoice.id()), applied.referenceId());
        assertEquals("Applied to invoice " + invoice.id(), applied.reason());
        assertEquals(Optional.empty(), applied.idempotencyKey());
        AuditEvent event = lastAccountEvent();
        assertEquals("CREDITS_APPLIED", event.eventType());
        assertEquals("invoiceId=" + invoice.id() + ",amount=89.99,balanceAfter=0.00", event.payload());
        assertEquals(List.of("INVOICE_ISSUED"), invoiceEvents(invoice).stream().map(AuditEvent::eventType).toList());
        assertEquals("kind=RECURRING,total=0.01", invoiceEvents(invoice).get(0).payload());
    }

    @Test
    void fullyCoveredInitialInvoiceIsPaidAtIssueTime() {
        grant("90.01");
        Invoice invoice = subscribe("PLAN_A").initialInvoice();

        assertEquals("90.00", invoice.creditApplied().toString());
        assertEquals("0.00", invoice.total().toString());
        assertEquals(InvoiceStatus.PAID, invoice.status());
        assertEquals(ISSUED, invoice.paidAt());
        assertEquals("0.01", balance());
        assertRefused("INVOICE_NOT_OPEN", "PAID", () -> fx.invoiceService.voidInvoice(invoice.id()));
        assertEquals("0.01", balance());
    }

    @Test
    void closingSpendsCreditOnOverageBeforeRenewal() {
        PeriodCloseResult closed = closeWithOverage("25.01");

        Invoice overage = closed.overageInvoice().orElseThrow();
        assertEquals("25.00", overage.creditApplied().toString());
        assertEquals(InvoiceStatus.PAID, overage.status());
        assertEquals("0.01", closed.renewalInvoice().creditApplied().toString());
        assertEquals("89.99", closed.renewalInvoice().total().toString());
        List<CreditEntry> history = fx.creditService.history(account.id());
        assertEquals(Optional.of(overage.id()), history.get(1).referenceId());
        assertEquals(Optional.of(closed.renewalInvoice().id()), history.get(2).referenceId());
        assertEquals("0.00", balance());
    }

    @Test
    void balanceEqualToOverageLeavesRenewalWithoutCreditOrJournalEntry() {
        PeriodCloseResult closed = closeWithOverage("25.00");

        assertEquals(InvoiceStatus.PAID, closed.overageInvoice().orElseThrow().status());
        assertEquals("0.00", closed.renewalInvoice().creditApplied().toString());
        assertEquals(InvoiceStatus.OPEN, closed.renewalInvoice().status());
        assertEquals(2, fx.creditService.history(account.id()).size());
    }

    @Test
    void zeroPricedOverageIsPaidWithoutSpendingCredit() {
        Subscription sub = subscribe("PLAN_Z").subscription();
        fx.usageService.record(new RecordUsageCommand(sub.id(), "usage-1", "API", 1250L, "2027-03-15T12:00:00Z"));
        grant("10.00");
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));

        PeriodCloseResult closed = fx.invoiceService.closePeriod(sub.id());

        Invoice overage = closed.overageInvoice().orElseThrow();
        assertEquals("0.00", overage.creditApplied().toString());
        assertEquals(InvoiceStatus.PAID, overage.status());
        assertEquals(Instant.parse("2027-04-01T00:00:00Z"), overage.paidAt());
        assertEquals("10.00", closed.renewalInvoice().creditApplied().toString());
        assertEquals(List.of(CreditEntryType.GRANT, CreditEntryType.INVOICE_APPLIED),
                fx.creditService.history(account.id()).stream().map(CreditEntry::type).toList());
    }

    @Test
    void voidingReturnsAppliedCreditOnce() {
        grant("60.00");
        Invoice invoice = subscribe("PLAN_A").initialInvoice();

        Invoice voided = fx.invoiceService.voidInvoice(invoice.id());

        assertEquals(InvoiceStatus.VOID, voided.status());
        assertEquals("60.00", voided.creditApplied().toString());
        assertEquals("30.00", voided.total().toString());
        assertEquals("60.00", balance());
        CreditEntry restored = lastEntry();
        assertEquals(CreditEntryType.INVOICE_VOID_RESTORED, restored.type());
        assertEquals("60.00", restored.amount().toString());
        assertEquals("60.00", restored.balanceAfter().toString());
        assertEquals(Optional.of(invoice.id()), restored.referenceId());
        assertEquals("Restored from voided invoice " + invoice.id(), restored.reason());
        assertEquals("invoiceId=" + invoice.id() + ",amount=60.00,balanceAfter=60.00", lastAccountEvent().payload());
        assertEquals("CREDITS_RESTORED", lastAccountEvent().eventType());
        assertEquals("total=30.00", invoiceEvents(invoice).get(1).payload());
        assertRefused("INVOICE_NOT_OPEN", "VOID", () -> fx.invoiceService.voidInvoice(invoice.id()));
        assertEquals("60.00", balance());
    }

    @Test
    void voidingWithoutAppliedCreditWritesNoJournalEntry() {
        Invoice invoice = subscribe("PLAN_A").initialInvoice();
        fx.invoiceService.voidInvoice(invoice.id());
        assertEquals(List.of(), fx.creditService.history(account.id()));
        assertEquals("0.00", balance());
    }

    @Test
    void payingKeepsAppliedCreditAndBalance() {
        grant("60.00");
        Invoice invoice = subscribe("PLAN_A").initialInvoice();
        Invoice paid = fx.invoiceService.pay(invoice.id());
        assertEquals("60.00", paid.creditApplied().toString());
        assertEquals("30.00", paid.total().toString());
        assertEquals("0.00", balance());
        assertEquals(2, fx.creditService.history(account.id()).size());
    }

    @Test
    void lostStatusRaceRefusesPayAndVoidWithoutRestoringCredit() {
        grant("60.00");
        Invoice invoice = subscribe("PLAN_A").initialInvoice();
        fx.setForceInvoiceStatusConflict(true);
        assertRefused("CONCURRENT_MODIFICATION", invoice.id(), () -> fx.invoiceService.voidInvoice(invoice.id()));
        assertRefused("CONCURRENT_MODIFICATION", invoice.id(), () -> fx.invoiceService.pay(invoice.id()));
        assertEquals("0.00", balance());
        assertEquals(2, fx.creditService.history(account.id()).size());
    }

    @Test
    void journalFailurePropagatesBeforeTheIssueIsAudited() {
        grant("10.00");
        fx.credit.failEntryInsert(true);
        assertThrows(IllegalStateException.class, () -> subscribe("PLAN_A"));
        Invoice stored = fx.invoices.findByAccount(account.id()).get(0);
        assertEquals(List.of(), invoiceEvents(stored));
    }

    @Test
    void accountMissingBehindAnInvoiceIsReportedAsNotFound() {
        assertRefused("NOT_FOUND", "acc-404", () -> fx.ledger.balance("acc-404"));
    }

    private PeriodCloseResult closeWithOverage(String balance) {
        Subscription sub = subscribe("PLAN_A").subscription();
        fx.usageService.record(new RecordUsageCommand(sub.id(), "usage-1", "API", 1250L, "2027-03-15T12:00:00Z"));
        grant(balance);
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        return fx.invoiceService.closePeriod(sub.id());
    }

    private SubscriptionCreationResult subscribe(String plan) {
        return fx.subscriptionService.create(new CreateSubscriptionCommand(account.id(), plan, 2, "2027-03-01"));
    }

    private void grant(String amount) {
        fx.creditService.grant(new GrantCreditCommand(account.id(), "seed-1", amount, "Initial credit"));
    }

    private String balance() {
        return fx.accountService.getById(account.id()).creditBalance().toString();
    }

    private CreditEntry lastEntry() {
        List<CreditEntry> history = fx.creditService.history(account.id());
        return history.get(history.size() - 1);
    }

    private List<String> accountEventTypes() {
        return fx.auditService.listByEntity("ACCOUNT", account.id()).stream().map(AuditEvent::eventType).toList();
    }

    private AuditEvent lastAccountEvent() {
        List<AuditEvent> events = fx.auditService.listByEntity("ACCOUNT", account.id());
        return events.get(events.size() - 1);
    }

    private List<AuditEvent> invoiceEvents(Invoice invoice) {
        return fx.auditService.listByEntity("INVOICE", invoice.id());
    }
}
