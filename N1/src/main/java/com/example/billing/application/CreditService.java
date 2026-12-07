package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.Money;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the organization credit balance: idempotent manual grants, the movement journal, automatic application
 * of credit to newly issued invoices, and restoring applied credit when such an invoice is voided.
 *
 * <p>Every balance movement re-reads the account under its row lock and is written as a compare-and-set
 * together with its journal entry and audit event, so concurrent movements of one organization are serialized
 * and the balance can neither go negative nor be spent twice.
 */
public class CreditService {

    private static final String ENTITY_ACCOUNT = "ACCOUNT";
    private static final String ENTITY_INVOICE = "INVOICE";

    private final AccountRepository accounts;
    private final AccountService accountService;
    private final CreditEntryRepository entries;
    private final InvoiceRepository invoices;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public CreditService(
            AccountRepository accounts,
            AccountService accountService,
            CreditEntryRepository entries,
            InvoiceRepository invoices,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.accounts = accounts;
        this.accountService = accountService;
        this.entries = entries;
        this.invoices = invoices;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public CreditGrantResult grant(GrantCreditCommand cmd) {
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        Money amount = ScalarValidator.requirePositiveMoney(cmd.amount(), "amount");
        String reason = InputValidator.requireText(cmd.reason(), "reason");
        Account account = accountService.lockById(cmd.accountId());
        Optional<CreditEntry> existing = entries.findByIdempotencyKey(account.id(), key);
        if (existing.isPresent()) {
            return verifyReplay(existing.get(), amount, reason);
        }
        if (account.status() == AccountStatus.SUSPENDED) {
            throw BillingException.unprocessable("ACCOUNT_SUSPENDED", account.id());
        }
        CreditEntry entry = post(account.id(), CreditEntryType.GRANT, amount, null, reason, key, "CREDITS_GRANTED");
        return new CreditGrantResult(entry, false);
    }

    public List<CreditEntry> listByAccount(String rawAccountId) {
        String accountId = accountService.getById(rawAccountId).id();
        return entries.findByAccount(accountId);
    }

    /**
     * Issues a freshly built invoice, first covering {@code min(creditBalance, subtotal)} of it from the
     * organization's credit balance. Must run inside the caller's transaction.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Invoice issueInvoice(Invoice draft) {
        Account account = lockAccount(draft.accountId());
        Invoice issued = InvoiceCalculator.applyCredit(draft, account.creditBalance());
        invoices.insert(issued);
        audit.append(ENTITY_INVOICE, issued.id(), "INVOICE_ISSUED",
                "kind=" + issued.kind().name() + ",total=" + issued.total());
        if (issued.creditApplied().isPositive()) {
            post(issued.accountId(), CreditEntryType.INVOICE_APPLIED, issued.creditApplied(), issued.id(),
                    "Applied to invoice " + issued.id(), null, "CREDITS_APPLIED");
        }
        return issued;
    }

    /**
     * Returns the credit applied to a just-voided invoice back to the organization's balance.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void restoreFromVoidedInvoice(Invoice voided) {
        if (voided.creditApplied().isPositive()) {
            post(voided.accountId(), CreditEntryType.INVOICE_VOID_RESTORED, voided.creditApplied(), voided.id(),
                    "Restored from voided invoice " + voided.id(), null, "CREDITS_RESTORED");
        }
    }

    /**
     * Credits the organization with the negative net amount of a plan change.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public CreditEntry creditPlanChange(String accountId, Money amount, String planChangeId, String subscriptionId) {
        return post(accountId, CreditEntryType.PLAN_CHANGE_CREDIT, amount, planChangeId,
                "Proration credit for subscription " + subscriptionId, null, "CREDITS_EARNED");
    }

    private CreditEntry post(
            String accountId,
            CreditEntryType type,
            Money amount,
            String referenceId,
            String reason,
            String idempotencyKey,
            String auditEventType
    ) {
        Money balance = lockAccount(accountId).creditBalance();
        Money next = type.applyTo(balance, amount);
        if (next.compareTo(Money.MAX_STORABLE) > 0) {
            throw BillingException.unprocessable("CREDIT_BALANCE_LIMIT_EXCEEDED", accountId);
        }
        if (!accounts.updateCreditBalance(accountId, balance, next)) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", accountId);
        }
        CreditEntry entry = new CreditEntry(
                ids.nextId(), accountId, type, amount, next, referenceId, reason, idempotencyKey, clock.instant());
        entries.insert(entry);
        audit.append(ENTITY_ACCOUNT, accountId, auditEventType, auditPayload(entry));
        return entry;
    }

    private Account lockAccount(String accountId) {
        return accounts.lockById(accountId).orElseThrow(() -> BillingException.notFound(accountId));
    }

    private static String auditPayload(CreditEntry entry) {
        String reference = entry.referenceId() == null ? "" : ",referenceId=" + entry.referenceId();
        return "entryId=" + entry.id() + ",type=" + entry.type().name() + ",amount=" + entry.amount()
                + ",balanceAfter=" + entry.balanceAfter() + reference;
    }

    private static CreditGrantResult verifyReplay(CreditEntry existing, Money amount, String reason) {
        if (!existing.amount().equals(amount) || !existing.reason().equals(reason)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new CreditGrantResult(existing, true);
    }
}
