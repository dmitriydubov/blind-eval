package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Plan;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Closes billing periods and settles or voids invoices.
 */
public class InvoiceService {

    private static final String ENTITY_INVOICE = "INVOICE";

    private final InvoiceRepository invoices;
    private final SubscriptionService subscriptions;
    private final AccountService accounts;
    private final PlanService plans;
    private final UsageService usage;
    private final CreditService credits;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public InvoiceService(
            InvoiceRepository invoices,
            SubscriptionService subscriptions,
            AccountService accounts,
            PlanService plans,
            UsageService usage,
            CreditService credits,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.invoices = invoices;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.plans = plans;
        this.usage = usage;
        this.credits = credits;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * Advances the period, then issues the closed period's overage invoice (if any) and the next period's
     * recurring invoice, applying available credit in that order.
     */
    @Transactional
    public PeriodCloseResult closePeriod(String rawSubscriptionId) {
        Subscription current = loadActiveForClose(rawSubscriptionId);
        Plan plan = plans.getByCode(current.planCode());
        Instant now = clock.instant();
        long used = usage.sumUsedUnits(current.id(), current.periodStart(), current.periodEnd());
        Optional<Invoice> overageDraft = InvoiceCalculator.overageInvoice(new InvoiceDraft(ids.nextId(), current, now), plan, used);
        Subscription advanced = subscriptions.advancePeriod(current, plan.cycle());
        Optional<Invoice> overage = Optional.empty();
        if (overageDraft.isPresent()) {
            overage = Optional.of(credits.issueInvoice(overageDraft.get()));
        }
        Invoice renewal = credits.issueInvoice(
                InvoiceCalculator.recurringInvoice(new InvoiceDraft(ids.nextId(), advanced, now), plan));
        return new PeriodCloseResult(advanced, renewal, overage);
    }

    public Invoice getById(String rawId) {
        String id = InputValidator.requireKey(rawId, "invoiceId");
        return invoices.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    public List<Invoice> listByAccount(String rawAccountId) {
        String accountId = accounts.getById(rawAccountId).id();
        return invoices.findByAccount(accountId);
    }

    @Transactional
    public Invoice pay(String rawInvoiceId) {
        Invoice current = lockOpenInvoice(rawInvoiceId);
        Instant now = clock.instant();
        Invoice paid = InvoiceCalculator.markPaid(current, now);
        saveStatus(paid);
        audit.append(ENTITY_INVOICE, paid.id(), "INVOICE_PAID", "total=" + paid.total());
        return paid;
    }

    /**
     * Voids an open invoice and returns any credit applied to it to the organization's balance.
     */
    @Transactional
    public Invoice voidInvoice(String rawInvoiceId) {
        Invoice current = lockOpenInvoice(rawInvoiceId);
        Invoice voided = InvoiceCalculator.markVoid(current);
        saveStatus(voided);
        audit.append(ENTITY_INVOICE, voided.id(), "INVOICE_VOIDED", "total=" + voided.total());
        credits.restoreFromVoidedInvoice(voided);
        return voided;
    }

    private Subscription loadActiveForClose(String rawSubscriptionId) {
        Subscription current = subscriptions.lockForUpdate(rawSubscriptionId);
        if (current.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", current.status().name());
        }
        LocalDate today = clock.instant().atOffset(ZoneOffset.UTC).toLocalDate();
        if (today.isBefore(current.periodEnd())) {
            throw BillingException.unprocessable("PERIOD_NOT_ENDED", current.periodEnd().toString());
        }
        return current;
    }

    private Invoice lockOpenInvoice(String rawInvoiceId) {
        Invoice found = getById(rawInvoiceId);
        accounts.lockById(found.accountId());
        Invoice current = invoices.findById(found.id()).orElseThrow();
        if (current.status() != InvoiceStatus.OPEN) {
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", current.status().name());
        }
        return current;
    }

    private void saveStatus(Invoice next) {
        if (!invoices.updateStatus(next.id(), InvoiceStatus.OPEN, next.status(), next.paidAt())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", next.id());
        }
    }
}
