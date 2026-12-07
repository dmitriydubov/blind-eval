package com.example.billing.domain;

public record InvoiceLine(
        InvoiceLineType type,
        String description,
        long quantity,
        Money unitPrice,
        Money amount
) {
}
