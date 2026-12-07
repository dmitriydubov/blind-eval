package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Plan;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionPolicy;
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
 *
 * <p>Closing a period and voiding an invoice lock the organization row first, then read the subscription or lock the
 * invoice row: the credit balance is spent on the OVERAGE invoice before the RECURRING one, and a voided invoice
 * returns its applied credit exactly once.
 */
public class InvoiceService {

    private static final String ENTITY_INVOICE = "INVOICE";
    private static final String ENTITY_SUBSCRIPTION = "SUBSCRIPTION";

    private final InvoiceRepository invoices;
    private final SubscriptionRepository subscriptions;
    private final AccountService accounts;
    private final PlanService plans;
    private final UsageService usage;
    private final InvoiceIssuer issuer;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public InvoiceService(
            InvoiceRepository invoices,
            SubscriptionRepository subscriptions,
            AccountService accounts,
            PlanService plans,
            UsageService usage,
            InvoiceIssuer issuer,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.invoices = invoices;
        this.subscriptions = subscriptions;
        this.accounts = accounts;
        this.plans = plans;
        this.usage = usage;
        this.issuer = issuer;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public PeriodCloseResult closePeriod(String rawSubscriptionId) {
        Subscription current = loadActiveForClose(rawSubscriptionId);
        Plan plan = plans.getByCode(current.planCode());
        Instant now = clock.instant();
        long used = usage.sumUsedUnits(current.id(), current.periodStart(), current.periodEnd());
        Optional<Invoice> overage = InvoiceCalculator.overageInvoice(new InvoiceDraft(ids.nextId(), current, now), plan, used)
                .map(issuer::issue);
        Subscription advanced = SubscriptionPolicy.advancePeriod(current, plan.cycle());
        if (!subscriptions.update(advanced, current.version())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", current.id());
        }
        Invoice renewal = issuer.issue(InvoiceCalculator.recurringInvoice(new InvoiceDraft(ids.nextId(), advanced, now), plan));
        audit.append(ENTITY_SUBSCRIPTION, advanced.id(), "PERIOD_CLOSED", "nextPeriodStart=" + advanced.periodStart());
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
        Invoice current = lockOpenInvoice(getById(rawInvoiceId).id());
        Instant now = clock.instant();
        Invoice paid = InvoiceCalculator.markPaid(current, now);
        saveStatus(paid);
        audit.append(ENTITY_INVOICE, paid.id(), "INVOICE_PAID", "total=" + paid.total());
        return paid;
    }

    @Transactional
    public Invoice voidInvoice(String rawInvoiceId) {
        Invoice found = getById(rawInvoiceId);
        accounts.lockById(found.accountId());
        Invoice voided = InvoiceCalculator.markVoid(lockOpenInvoice(found.id()));
        saveStatus(voided);
        issuer.returnCredit(voided);
        audit.append(ENTITY_INVOICE, voided.id(), "INVOICE_VOIDED", "total=" + voided.total());
        return voided;
    }

    private Subscription loadActiveForClose(String rawSubscriptionId) {
        String id = InputValidator.requireKey(rawSubscriptionId, "subscriptionId");
        accounts.lockById(requireSubscription(id).accountId());
        Subscription current = requireSubscription(id);
        if (current.status() != SubscriptionStatus.ACTIVE) {
            throw BillingException.unprocessable("SUBSCRIPTION_NOT_ACTIVE", current.status().name());
        }
        LocalDate today = clock.instant().atOffset(ZoneOffset.UTC).toLocalDate();
        if (today.isBefore(current.periodEnd())) {
            throw BillingException.unprocessable("PERIOD_NOT_ENDED", current.periodEnd().toString());
        }
        return current;
    }

    private Subscription requireSubscription(String id) {
        return subscriptions.findById(id).orElseThrow(() -> BillingException.notFound(id));
    }

    private Invoice lockOpenInvoice(String id) {
        Invoice current = invoices.lockById(id).orElseThrow(() -> BillingException.notFound(id));
        if (current.status() != InvoiceStatus.OPEN) {
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", current.status().name());
        }
        return current;
    }

    private void saveStatus(Invoice changed) {
        if (!invoices.updateOpenStatus(changed.id(), changed.status(), changed.paidAt())) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", changed.id());
        }
    }
}
