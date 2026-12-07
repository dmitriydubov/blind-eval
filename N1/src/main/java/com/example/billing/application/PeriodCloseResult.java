package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Subscription;
import java.util.Optional;

public record PeriodCloseResult(
        Subscription subscription,
        Invoice renewalInvoice,
        Optional<Invoice> overageInvoice
) {
}
