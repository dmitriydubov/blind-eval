package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.InvoiceView;
import com.example.billing.application.InvoiceService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for reading, paying, and voiding invoices.
 */
@RestController
@RequestMapping("/api/invoices")
public class InvoiceController {

    private final InvoiceService invoices;

    public InvoiceController(InvoiceService invoices) {
        this.invoices = invoices;
    }

    @GetMapping("/{invoiceId}")
    public InvoiceView get(@PathVariable("invoiceId") String invoiceId) {
        return BillingViewMapper.toInvoiceView(invoices.getById(invoiceId));
    }

    @PostMapping("/{invoiceId}/pay")
    public InvoiceView pay(@PathVariable("invoiceId") String invoiceId) {
        return BillingViewMapper.toInvoiceView(invoices.pay(invoiceId));
    }

    @PostMapping("/{invoiceId}/void")
    public InvoiceView voidInvoice(@PathVariable("invoiceId") String invoiceId) {
        return BillingViewMapper.toInvoiceView(invoices.voidInvoice(invoiceId));
    }
}
