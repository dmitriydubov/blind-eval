package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Subscription;

public record SubscriptionCreationResult(
        Subscription subscription,
        Invoice initialInvoice
) {
}
