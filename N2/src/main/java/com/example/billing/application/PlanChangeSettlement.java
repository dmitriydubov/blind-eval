package com.example.billing.application;

import com.example.billing.domain.InvoiceCalculator;
import com.example.billing.domain.InvoiceDraft;
import com.example.billing.domain.PlanChangeQuote;
import com.example.billing.domain.ProrationRequest;
import java.util.Optional;

/**
 * Settles the prorated difference of an applied plan change: a PRORATION invoice for a surcharge, credit on the
 * organization's balance for a refund, nothing for a zero difference.
 */
public class PlanChangeSettlement {

    private final InvoiceIssuer issuer;
    private final CreditLedger ledger;
    private final IdGenerator ids;

    public PlanChangeSettlement(InvoiceIssuer issuer, CreditLedger ledger, IdGenerator ids) {
        this.issuer = issuer;
        this.ledger = ledger;
        this.ids = ids;
    }

    /** Returns the id of the PRORATION invoice when one was issued. */
    Optional<String> settle(String planChangeId, PlanChangeEvaluation evaluation) {
        PlanChangeQuote quote = evaluation.quote();
        ProrationRequest request = evaluation.request();
        if (quote.netAmount().isPositive()) {
            InvoiceDraft draft = new InvoiceDraft(ids.nextId(), request.subscription(), evaluation.effectiveAt());
            return Optional.of(issuer.issue(InvoiceCalculator.prorationInvoice(draft, request, quote)).id());
        }
        if (quote.creditAdded().isPositive()) {
            ledger.earnFromPlanChange(request.subscription().accountId(), planChangeId, quote.subscriptionId(),
                    quote.creditAdded());
        }
        return Optional.empty();
    }
}
