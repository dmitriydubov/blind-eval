package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.ApiViews.AccountRequest;
import com.example.billing.adapter.web.ApiViews.AccountView;
import com.example.billing.adapter.web.ApiViews.CreditEntryView;
import com.example.billing.adapter.web.ApiViews.CreditGrantRequest;
import com.example.billing.adapter.web.ApiViews.ErrorView;
import com.example.billing.adapter.web.ApiViews.InvoiceView;
import com.example.billing.adapter.web.ApiViews.PeriodCloseView;
import com.example.billing.adapter.web.ApiViews.PlanChangeQuoteRequest;
import com.example.billing.adapter.web.ApiViews.PlanChangeQuoteView;
import com.example.billing.adapter.web.ApiViews.PlanChangeRequest;
import com.example.billing.adapter.web.ApiViews.PlanChangeView;
import com.example.billing.adapter.web.ApiViews.PlanRequest;
import com.example.billing.adapter.web.ApiViews.PlanView;
import com.example.billing.adapter.web.ApiViews.SubscriptionCreatedView;
import com.example.billing.adapter.web.ApiViews.SubscriptionRequest;
import com.example.billing.adapter.web.ApiViews.UsageRequest;
import com.example.billing.adapter.web.ApiViews.UsageView;
import com.example.billing.application.BillingException;
import com.example.billing.application.BillingTestFixture;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;

class WebAdapterUnitTest {

    @Test
    void exercisesControllersAndViewMappersDirectly() {
        BillingTestFixture fx = new BillingTestFixture();
        PlanController planCtrl = new PlanController(fx.planService);
        AccountController accountCtrl = new AccountController(fx.accountService, fx.invoiceService);
        SubscriptionController subCtrl = new SubscriptionController(fx.subscriptionService, fx.invoiceService);
        UsageController usageCtrl = new UsageController(fx.usageService);
        InvoiceController invCtrl = new InvoiceController(fx.invoiceService);
        AuditController auditCtrl = new AuditController(fx.auditService);

        ResponseEntity<PlanView> planResp = planCtrl.create(
                new PlanRequest("pro", "Pro Plan", "GROWTH", "MONTHLY", "30.00", 100L, "0.25"));
        assertEquals(HttpStatus.CREATED, planResp.getStatusCode());
        assertEquals("PRO", planResp.getBody().code());
        assertEquals("PRO", planCtrl.get("pro").code());
        assertEquals(1, planCtrl.list(true).size());

        ResponseEntity<AccountView> accResp = accountCtrl.create(new AccountRequest("ext-1", "Client A"));
        assertEquals(HttpStatus.CREATED, accResp.getStatusCode());
        assertEquals("0.00", accResp.getBody().creditBalance());
        String accId = accResp.getBody().id();
        assertEquals("ACTIVE", accountCtrl.get(accId).status());
        assertEquals("SUSPENDED", accountCtrl.transition(accId, "suspend").status());
        assertEquals("ACTIVE", accountCtrl.transition(accId, "activate").status());

        ResponseEntity<SubscriptionCreatedView> subResp = subCtrl.create(
                new SubscriptionRequest(accId, "PRO", 2, "2027-03-01"));
        assertEquals(HttpStatus.CREATED, subResp.getStatusCode());
        String subId = subResp.getBody().subscription().id();
        String firstInvId = subResp.getBody().initialInvoice().id();
        assertNull(subResp.getBody().initialInvoice().paidAt());
        assertEquals("60.00", subResp.getBody().initialInvoice().lines().get(0).amount());
        assertEquals("0.00", subResp.getBody().initialInvoice().creditApplied());
        assertEquals("60.00", subResp.getBody().initialInvoice().total());
        assertEquals("ACTIVE", subCtrl.get(subId).status());

        ResponseEntity<UsageView> u1 = usageCtrl.record(
                subId, new UsageRequest("k1", "API", 120L, "2027-03-05T10:00:00Z"));
        assertEquals(HttpStatus.CREATED, u1.getStatusCode());
        assertFalse(u1.getBody().replayed());

        ResponseEntity<UsageView> u1Replay = usageCtrl.record(
                subId, new UsageRequest("k1", "API", 120L, "2027-03-05T10:00:00Z"));
        assertEquals(HttpStatus.OK, u1Replay.getStatusCode());
        assertTrue(u1Replay.getBody().replayed());
        assertEquals(120L, usageCtrl.list(subId).get(0).units());
        assertEquals(0L, usageCtrl.getQuota(subId).overageUnits());

        InvoiceView paidView = invCtrl.pay(firstInvId);
        assertEquals("PAID", paidView.status());
        assertNotNull(paidView.paidAt());
        assertEquals("PAID", invCtrl.get(firstInvId).status());

        fx.setNow(Instant.parse("2027-04-01T00:00:00Z"));
        PeriodCloseView closed = subCtrl.closePeriod(subId);
        assertNull(closed.overageInvoice());
        assertEquals("OPEN", closed.renewalInvoice().status());
        assertEquals("VOID", invCtrl.voidInvoice(closed.renewalInvoice().id()).status());
        assertEquals(2, accountCtrl.listInvoices(accId).size());

        assertEquals("PAUSED", subCtrl.transition(subId, "pause").status());
        assertEquals("ACTIVE", subCtrl.transition(subId, "resume").status());
        assertEquals("CANCELED", subCtrl.transition(subId, "cancel").status());
        assertFalse(planCtrl.deactivate("PRO").active());
        assertEquals("SUBSCRIPTION_CREATED", auditCtrl.list("SUBSCRIPTION", subId).get(0).eventType());
    }

    @Test
    void mapsAllExceptionsToHttpStatuses() {
        ApiExceptionHandler handler = new ApiExceptionHandler();

        ResponseEntity<ErrorView> invalid = handler.handleBilling(BillingException.invalid("seats"));
        assertEquals(HttpStatus.BAD_REQUEST, invalid.getStatusCode());
        assertEquals("VALIDATION", invalid.getBody().error());
        assertEquals("seats", invalid.getBody().detail());

        ResponseEntity<ErrorView> nf = handler.handleBilling(BillingException.notFound("acc-9"));
        assertEquals(HttpStatus.NOT_FOUND, nf.getStatusCode());

        ResponseEntity<ErrorView> conflict = handler.handleBilling(BillingException.conflict("DUP", "k1"));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());

        ResponseEntity<ErrorView> unproc = handler.handleBilling(BillingException.unprocessable("RULE", "x"));
        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, unproc.getStatusCode());

        ResponseEntity<ErrorView> unreadable = handler.handleUnreadable(
                new HttpMessageNotReadableException("bad json", (HttpInputMessage) null));
        assertEquals(HttpStatus.BAD_REQUEST, unreadable.getStatusCode());
        assertEquals("body", unreadable.getBody().detail());

        ResponseEntity<ErrorView> lockTimeout = handler.handleConcurrencyFailure(
                new CannotAcquireLockException("lock wait timeout"));
        assertEquals(HttpStatus.CONFLICT, lockTimeout.getStatusCode());
        assertEquals("CONCURRENT_MODIFICATION", lockTimeout.getBody().error());
        assertEquals("transaction", lockTimeout.getBody().detail());

        ResponseEntity<ErrorView> missingParam = handler.handleMissingParam(
                new MissingServletRequestParameterException("entityType", "String"));
        assertEquals(HttpStatus.BAD_REQUEST, missingParam.getStatusCode());
        assertEquals("entityType", missingParam.getBody().detail());
    }

    @Test
    void exposesCreditAndPlanChangeEndpoints() {
        BillingTestFixture fx = new BillingTestFixture();
        PlanController planCtrl = new PlanController(fx.planService);
        AccountController accountCtrl = new AccountController(fx.accountService, fx.invoiceService);
        SubscriptionController subCtrl = new SubscriptionController(fx.subscriptionService, fx.invoiceService);
        InvoiceController invCtrl = new InvoiceController(fx.invoiceService);
        CreditController creditCtrl = new CreditController(fx.creditService);
        PlanChangeController changeCtrl = new PlanChangeController(fx.planChangeService);
        planCtrl.create(new PlanRequest("PRO", "Pro", "GROWTH", "MONTHLY", "40.00", 100L, "0.20"));
        planCtrl.create(new PlanRequest("ENT", "Enterprise", "ENTERPRISE", "MONTHLY", "100.00", 500L, "0.10"));
        String accId = accountCtrl.create(new AccountRequest("ext-credit", "Credit Client")).getBody().id();

        ResponseEntity<CreditEntryView> granted = creditCtrl.grant(
                accId, new CreditGrantRequest("grant-1", "50.00", "SLA compensation"));
        assertEquals(HttpStatus.CREATED, granted.getStatusCode());
        CreditEntryView entry = granted.getBody();
        assertEquals(accId, entry.accountId());
        assertEquals("GRANT", entry.type());
        assertEquals("50.00", entry.amount());
        assertEquals("50.00", entry.balanceAfter());
        assertNull(entry.referenceId());
        assertEquals("SLA compensation", entry.reason());
        assertEquals("2027-03-10T12:00:00Z", entry.createdAt());
        assertFalse(entry.replayed());

        ResponseEntity<CreditEntryView> replay = creditCtrl.grant(
                accId, new CreditGrantRequest("grant-1", "50.00", "SLA compensation"));
        assertEquals(HttpStatus.OK, replay.getStatusCode());
        assertTrue(replay.getBody().replayed());
        assertEquals(entry.id(), replay.getBody().id());
        assertEquals("50.00", accountCtrl.get(accId).creditBalance());

        String subId = subCtrl.create(new SubscriptionRequest(accId, "PRO", 2, "2027-03-01")).getBody().subscription().id();
        InvoiceView initial = accountCtrl.listInvoices(accId).get(0);
        assertEquals("50.00", initial.creditApplied());
        assertEquals("30.00", initial.total());
        invCtrl.pay(initial.id());

        PlanChangeQuoteView quote = changeCtrl.quote(
                subId, new PlanChangeQuoteRequest("ent", 4, "2027-03-17T10:00:00Z"));
        assertEquals(subId, quote.subscriptionId());
        assertEquals("PRO", quote.fromPlanCode());
        assertEquals("ENT", quote.toPlanCode());
        assertEquals(2, quote.fromSeats());
        assertEquals(4, quote.toSeats());
        assertEquals("2027-03-17", quote.effectiveDate());
        assertEquals("2027-04-01", quote.periodEnd());
        assertEquals(31L, quote.totalDays());
        assertEquals(15L, quote.remainingDays());
        assertEquals("38.71", quote.unusedCredit());
        assertEquals("193.55", quote.proratedCharge());
        assertEquals("154.84", quote.netAmount());
        assertEquals("0.00", quote.creditApplied());
        assertEquals("0.00", quote.creditAdded());
        assertEquals("154.84", quote.amountDue());

        ResponseEntity<PlanChangeView> applied = changeCtrl.apply(
                subId, new PlanChangeRequest("chg-1", "ENT", 4, "2027-03-17T10:00:00Z"));
        assertEquals(HttpStatus.CREATED, applied.getStatusCode());
        PlanChangeView view = applied.getBody();
        assertEquals("chg-1", view.idempotencyKey());
        assertEquals(subId, view.subscriptionId());
        assertEquals("154.84", view.amountDue());
        assertEquals("2027-03-10T12:00:00Z", view.appliedAt());
        assertFalse(view.replayed());
        InvoiceView proration = invCtrl.get(view.prorationInvoiceId());
        assertEquals("PRORATION", proration.kind());
        assertEquals("-38.71", proration.lines().get(0).amount());
        assertEquals("PRORATION_CHARGE", proration.lines().get(1).type());

        ResponseEntity<PlanChangeView> replayed = changeCtrl.apply(
                subId, new PlanChangeRequest("chg-1", "ENT", 4, null));
        assertEquals(HttpStatus.OK, replayed.getStatusCode());
        assertTrue(replayed.getBody().replayed());
        assertEquals(view.id(), replayed.getBody().id());

        List<PlanChangeView> history = changeCtrl.list(subId);
        assertEquals(1, history.size());
        assertFalse(history.get(0).replayed());
        assertEquals("ENT", subCtrl.get(subId).planCode());

        assertEquals("VOID", invCtrl.voidInvoice(proration.id()).status());
        ResponseEntity<PlanChangeView> downgrade = changeCtrl.apply(
                subId, new PlanChangeRequest("chg-2", "PRO", 1, "2027-03-17T10:00:00Z"));
        assertEquals(HttpStatus.CREATED, downgrade.getStatusCode());
        assertNull(downgrade.getBody().prorationInvoiceId());
        assertEquals("-174.20", downgrade.getBody().netAmount());
        assertEquals("174.20", downgrade.getBody().creditAdded());
        assertEquals("174.20", accountCtrl.transition(accId, "suspend").creditBalance());
        assertEquals("174.20", accountCtrl.transition(accId, "activate").creditBalance());

        List<CreditEntryView> journal = creditCtrl.list(accId);
        assertEquals(List.of("GRANT", "INVOICE_APPLIED", "PLAN_CHANGE_CREDIT"),
                journal.stream().map(CreditEntryView::type).toList());
        assertEquals(downgrade.getBody().id(), journal.get(2).referenceId());
        assertFalse(journal.get(0).replayed());
    }
}
