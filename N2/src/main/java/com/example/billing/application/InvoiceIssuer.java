package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceCalculator;

/**
 * Issues every new invoice: spends the organization's credit balance on it, stores it and audits the issue; gives the
 * spent credit back when an open invoice is voided.
 *
 * <p>Callers hold the organization's row lock, so two invoices issued in one transaction spend the balance in the
 * order they are issued.
 */
public class InvoiceIssuer {

    private final InvoiceRepository invoices;
    private final CreditLedger ledger;
    private final AuditService audit;

    public InvoiceIssuer(InvoiceRepository invoices, CreditLedger ledger, AuditService audit) {
        this.invoices = invoices;
        this.ledger = ledger;
        this.audit = audit;
    }

    public Invoice issue(Invoice invoice) {
        Invoice issued = InvoiceCalculator.applyCredit(invoice, ledger.balance(invoice.accountId()));
        invoices.insert(issued);
        if (issued.creditApplied().isPositive()) {
            ledger.applyToInvoice(issued);
        }
        audit.append("INVOICE", issued.id(), "INVOICE_ISSUED", "kind=" + issued.kind() + ",total=" + issued.total());
        return issued;
    }

    /** Returns the credit applied to a voided invoice to the organization's balance; nothing when none was applied. */
    public void returnCredit(Invoice voided) {
        if (voided.creditApplied().isPositive()) {
            ledger.restoreFromInvoice(voided);
        }
    }
}
