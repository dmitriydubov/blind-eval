package com.example.billing.domain;

import java.time.Instant;

public record InvoiceDraft(
        String id,
        Subscription subscription,
        Instant issuedAt
) {
}
