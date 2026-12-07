package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Account;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Subscription;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class InvoiceServiceTest {

    @Test
    void closesPeriodWithAndWithoutOverageAndAdvancesSubscription() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-inv", "Inv Org"));
        Subscription sub = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 2, "2027-03-01")).subscription();

        fx.setNow(Instant.parse("2027-03-31T23:59:59Z"));
        BillingException early = assertThrows(BillingException.class, () -> fx.invoiceService.closePeriod(sub.id()));
        assertEquals("PERIOD_NOT_ENDED", early.code());

        fx.usageService.record(new RecordUsageCommand(sub.id(), "u1", "API", 250L, "2027-03-20T12:00:00Z"));
        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));

        PeriodCloseResult closed = fx.invoiceService.closePeriod(sub.id());
        assertEquals(LocalDate.of(2027, 4, 1), closed.subscription().periodStart());
        assertEquals(LocalDate.of(2027, 5, 1), closed.subscription().periodEnd());
        assertTrue(closed.overageInvoice().isPresent());
        assertEquals(InvoiceKind.OVERAGE, closed.overageInvoice().get().kind());
        assertEquals("10.00", closed.overageInvoice().get().total().toString());
        assertEquals(InvoiceKind.RECURRING, closed.renewalInvoice().kind());
        assertEquals("80.00", closed.renewalInvoice().total().toString());
        assertEquals(3, fx.invoiceService.listByAccount(account.id()).size());
        assertEquals("PERIOD_CLOSED", fx.auditService.listByEntity("SUBSCRIPTION", sub.id()).get(1).eventType());
        assertEquals("INVOICE_ISSUED", fx.auditService.listByEntity("INVOICE", closed.overageInvoice().get().id()).get(0).eventType());
        assertEquals("INVOICE_ISSUED", fx.auditService.listByEntity("INVOICE", closed.renewalInvoice().id()).get(0).eventType());

        fx.setNow(Instant.parse("2027-05-01T00:00:00Z"));
        PeriodCloseResult secondClose = fx.invoiceService.closePeriod(sub.id());
        assertTrue(secondClose.overageInvoice().isEmpty());
        assertEquals(4, fx.invoiceService.listByAccount(account.id()).size());
    }

    @Test
    void enforcesCloseGuardsAndSettlesOrVoidsOpenInvoices() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-pay", "Pay Org"));
        SubscriptionCreationResult created = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 1, "2027-03-01"));
        Subscription sub = created.subscription();
        Invoice first = created.initialInvoice();

        assertThrows(BillingException.class, () -> fx.invoiceService.closePeriod("missing"));
        assertThrows(BillingException.class, () -> fx.invoiceService.getById("missing"));

        Instant paidTime = Instant.parse("2027-03-02T08:00:00Z");
        fx.setNow(paidTime);
        Invoice paid = fx.invoiceService.pay(first.id());
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(paidTime, paid.paidAt());
        assertEquals(InvoiceStatus.PAID, fx.invoiceService.getById(first.id()).status());
        assertEquals("INVOICE_PAID", fx.auditService.listByEntity("INVOICE", first.id()).get(1).eventType());

        BillingException payAgain = assertThrows(BillingException.class, () -> fx.invoiceService.pay(first.id()));
        assertEquals("INVOICE_NOT_OPEN", payAgain.code());
        BillingException voidPaid = assertThrows(BillingException.class, () -> fx.invoiceService.voidInvoice(first.id()));
        assertEquals("INVOICE_NOT_OPEN", voidPaid.code());

        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        fx.setForceSubscriptionUpdateConflict(true);
        BillingException raceErr = assertThrows(BillingException.class, () -> fx.invoiceService.closePeriod(sub.id()));
        assertEquals("CONCURRENT_MODIFICATION", raceErr.code());
        fx.setForceSubscriptionUpdateConflict(false);

        Invoice second = fx.invoiceService.closePeriod(sub.id()).renewalInvoice();
        Invoice voided = fx.invoiceService.voidInvoice(second.id());
        assertEquals(InvoiceStatus.VOID, voided.status());
        assertNull(voided.paidAt());
        assertEquals(InvoiceStatus.VOID, fx.invoiceService.getById(second.id()).status());
        assertEquals("INVOICE_VOIDED", fx.auditService.listByEntity("INVOICE", second.id()).get(1).eventType());

        fx.subscriptionService.pause(sub.id());
        fx.setNow(Instant.parse("2027-05-01T00:00:00Z"));
        BillingException pausedClose = assertThrows(BillingException.class, () -> fx.invoiceService.closePeriod(sub.id()));
        assertEquals("SUBSCRIPTION_NOT_ACTIVE", pausedClose.code());
    }

    @Test
    void invoiceThatCannotBeLockedIsNotFoundAndStaysOpen() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-lock", "Lock Org"));
        Invoice first = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PRO", 1, "2027-03-01")).initialInvoice();
        fx.setInvoiceGoneBeforeLock(true);

        BillingException pay = assertThrows(BillingException.class, () -> fx.invoiceService.pay(first.id()));
        assertEquals(BillingException.Kind.NOT_FOUND, pay.kind());
        assertEquals(first.id(), pay.detail());
        BillingException voiding = assertThrows(BillingException.class, () -> fx.invoiceService.voidInvoice(first.id()));
        assertEquals(BillingException.Kind.NOT_FOUND, voiding.kind());
        assertEquals(first.id(), voiding.detail());

        assertEquals(InvoiceStatus.OPEN, fx.invoiceService.getById(first.id()).status());
        assertEquals(1, fx.auditService.listByEntity("INVOICE", first.id()).size());
    }
}
