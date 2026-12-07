package com.example.billing.application;

import com.example.billing.domain.Account;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import com.example.billing.domain.CreditPolicy;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Money;
import java.time.Clock;
import java.util.Optional;

/**
 * Moves an organization's credit balance and journals every movement with an ACCOUNT audit event.
 *
 * <p>Callers hold the organization's row lock, so the balance read here is the one the movement changes, and journal
 * entries are written in the order the movements happen.
 */
public class CreditLedger {

    private static final String ENTITY_ACCOUNT = "ACCOUNT";
    private static final String INVOICE_FIELD = "invoiceId";

    private final AccountRepository accounts;
    private final CreditEntryRepository entries;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public CreditLedger(
            AccountRepository accounts,
            CreditEntryRepository entries,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.accounts = accounts;
        this.entries = entries;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    public Money balance(String accountId) {
        return accounts.findById(accountId)
                .map(Account::creditBalance)
                .orElseThrow(() -> BillingException.notFound(accountId));
    }

    public CreditEntry grant(String accountId, CreditGrant grant) {
        CreditMovement movement = new CreditMovement(accountId, CreditEntryType.GRANT, grant.amount(),
                Optional.empty(), grant.reason(), Optional.of(grant.idempotencyKey()));
        return record(movement, "CREDITS_GRANTED");
    }

    public void applyToInvoice(Invoice invoice) {
        CreditMovement movement = new CreditMovement(invoice.accountId(), CreditEntryType.INVOICE_APPLIED,
                invoice.creditApplied(), invoiceReference(invoice), "Applied to invoice " + invoice.id(), Optional.empty());
        record(movement, "CREDITS_APPLIED");
    }

    public void restoreFromInvoice(Invoice invoice) {
        CreditMovement movement = new CreditMovement(invoice.accountId(), CreditEntryType.INVOICE_VOID_RESTORED,
                invoice.creditApplied(), invoiceReference(invoice), "Restored from voided invoice " + invoice.id(),
                Optional.empty());
        record(movement, "CREDITS_RESTORED");
    }

    public void earnFromPlanChange(String accountId, String planChangeId, String subscriptionId, Money amount) {
        CreditMovement movement = new CreditMovement(accountId, CreditEntryType.PLAN_CHANGE_CREDIT, amount,
                Optional.of(new CreditReference("planChangeId", planChangeId)),
                "Proration credit for subscription " + subscriptionId, Optional.empty());
        record(movement, "CREDITS_EARNED");
    }

    private static Optional<CreditReference> invoiceReference(Invoice invoice) {
        return Optional.of(new CreditReference(INVOICE_FIELD, invoice.id()));
    }

    private CreditEntry record(CreditMovement movement, String eventType) {
        CreditEntry entry = post(movement);
        String reference = movement.reference().map(ref -> ref.field() + "=" + ref.id() + ",").orElse("");
        audit.append(ENTITY_ACCOUNT, movement.accountId(), eventType,
                reference + "amount=" + entry.amount() + ",balanceAfter=" + entry.balanceAfter());
        return entry;
    }

    private CreditEntry post(CreditMovement movement) {
        Money after = CreditPolicy.balanceAfter(balance(movement.accountId()), movement.type(), movement.amount());
        accounts.updateCreditBalance(movement.accountId(), after);
        CreditEntry entry = new CreditEntry(ids.nextId(), movement.accountId(), movement.type(), movement.amount(),
                after, movement.reference().map(CreditReference::id), movement.reason(), movement.idempotencyKey(),
                clock.instant());
        entries.insert(entry);
        return entry;
    }
}
