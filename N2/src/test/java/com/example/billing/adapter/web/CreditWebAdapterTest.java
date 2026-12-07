package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.ApiViews.AccountRequest;
import com.example.billing.adapter.web.ApiViews.InvoiceView;
import com.example.billing.adapter.web.ApiViews.SubscriptionRequest;
import com.example.billing.adapter.web.CreditViews.CreditEntryView;
import com.example.billing.adapter.web.CreditViews.CreditGrantRequest;
import com.example.billing.adapter.web.PlanChangeViews.PlanChangeQuoteView;
import com.example.billing.adapter.web.PlanChangeViews.PlanChangeRequest;
import com.example.billing.adapter.web.PlanChangeViews.PlanChangeView;
import com.example.billing.application.BillingTestFixture;
import com.example.billing.application.CreatePlanCommand;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class CreditWebAdapterTest {

    private final BillingTestFixture fx = new BillingTestFixture();
    private final AccountController accounts = new AccountController(fx.accountService, fx.invoiceService);
    private final CreditController credits = new CreditController(fx.creditService);
    private final PlanChangeController changes = new PlanChangeController(fx.planChangeService);
    private final String accountId = accounts.create(new AccountRequest("org-1", "Org One")).getBody().id();

    @Test
    void grantsCreditAndReplaysTheStoredEntry() {
        assertEquals("0.00", accounts.get(accountId).creditBalance());
        ResponseEntity<CreditEntryView> created = credits.grant(accountId, new CreditGrantRequest("grant-1", "50", "SLA"));
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        CreditEntryView view = created.getBody();
        assertEquals(accountId, view.accountId());
        assertEquals("GRANT", view.type());
        assertEquals("50.00", view.amount());
        assertEquals("50.00", view.balanceAfter());
        assertNull(view.referenceId());
        assertEquals("SLA", view.reason());
        assertEquals("2027-03-10T12:00:00Z", view.createdAt());
        assertFalse(view.replayed());

        ResponseEntity<CreditEntryView> replay = credits.grant(accountId, new CreditGrantRequest("grant-1", "50.00", "SLA"));
        assertEquals(HttpStatus.OK, replay.getStatusCode());
        assertTrue(replay.getBody().replayed());
        assertEquals(view.id(), replay.getBody().id());
        assertEquals("50.00", accounts.get(accountId).creditBalance());
        assertEquals("50.00", accounts.transition(accountId, "suspend").creditBalance());
        assertEquals(List.of(view), credits.history(accountId));
    }

    @Test
    void quotesAppliesAndListsPlanChanges() {
        fx.planService.create(new CreatePlanCommand("BASIC_M", "Basic", "GROWTH", "MONTHLY", "50.00", 1000L, "0.10"));
        fx.planService.create(new CreatePlanCommand("PRO_M", "Pro", "GROWTH", "MONTHLY", "120.00", 1500L, "0.05"));
        SubscriptionController subscriptions = new SubscriptionController(fx.subscriptionService, fx.invoiceService);
        InvoiceController invoices = new InvoiceController(fx.invoiceService);
        credits.grant(accountId, new CreditGrantRequest("seed-1", "100.00", "Initial credit"));
        var created = subscriptions.create(new SubscriptionRequest(accountId, "BASIC_M", 2, "2027-03-01")).getBody();
        assertEquals("100.00", created.initialInvoice().creditApplied());
        String subId = created.subscription().id();
        fx.setNow(Instant.parse("2027-03-12T09:00:00Z"));
        PlanChangeRequest upgrade = new PlanChangeRequest("chg-1", "pro_m", 4, "2027-03-17T10:00:00Z");

        PlanChangeQuoteView quote = changes.quote(subId, upgrade);
        assertQuote(quote, subId);
        assertEquals("0.00", quote.creditApplied());

        ResponseEntity<PlanChangeView> applied = changes.apply(subId, upgrade);
        assertEquals(HttpStatus.CREATED, applied.getStatusCode());
        PlanChangeView change = applied.getBody();
        assertChange(change, subId);
        InvoiceView proration = invoices.get(change.prorationInvoiceId());
        assertEquals("PRORATION", proration.kind());
        assertEquals("0.00", proration.creditApplied());

        ResponseEntity<PlanChangeView> replay = changes.apply(subId, new PlanChangeRequest("chg-1", "PRO_M", 4, null));
        assertEquals(HttpStatus.OK, replay.getStatusCode());
        assertTrue(replay.getBody().replayed());
        assertEquals(change.id(), replay.getBody().id());
        assertEquals(List.of(change), changes.history(subId));
    }

    @Test
    void changeWithoutSurchargeHasNoProrationInvoice() {
        fx.planService.create(new CreatePlanCommand("BASIC_M", "Basic", "GROWTH", "MONTHLY", "50.00", 1000L, "0.10"));
        SubscriptionController subscriptions = new SubscriptionController(fx.subscriptionService, fx.invoiceService);
        var created = subscriptions.create(new SubscriptionRequest(accountId, "BASIC_M", 2, "2027-03-01")).getBody();
        new InvoiceController(fx.invoiceService).pay(created.initialInvoice().id());
        PlanChangeView change = changes.apply(created.subscription().id(),
                new PlanChangeRequest("chg-1", "BASIC_M", 1, "2027-03-17T10:00:00Z")).getBody();
        assertNull(change.prorationInvoiceId());
        assertEquals("24.20", change.quote().creditAdded());
        assertEquals("-24.20", change.quote().netAmount());
    }

    private static void assertQuote(PlanChangeQuoteView quote, String subId) {
        assertEquals(subId, quote.subscriptionId());
        assertEquals("BASIC_M", quote.fromPlanCode());
        assertEquals("PRO_M", quote.toPlanCode());
        assertEquals(2, quote.fromSeats());
        assertEquals(4, quote.toSeats());
        assertEquals("2027-03-17", quote.effectiveDate());
        assertEquals("2027-04-01", quote.periodEnd());
        assertEquals(31L, quote.totalDays());
        assertEquals(15L, quote.remainingDays());
        assertEquals("48.39", quote.unusedCredit());
        assertEquals("232.26", quote.proratedCharge());
        assertEquals("183.87", quote.netAmount());
        assertEquals("0.00", quote.creditAdded());
        assertEquals("183.87", quote.amountDue());
    }

    private static void assertChange(PlanChangeView change, String subId) {
        assertQuote(change.quote(), subId);
        assertEquals("chg-1", change.idempotencyKey());
        assertEquals("2027-03-12T09:00:00Z", change.appliedAt());
        assertFalse(change.replayed());
    }
}
