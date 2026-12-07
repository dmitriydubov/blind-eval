package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface InvoiceRepository {

    Optional<Invoice> findById(String id);

    List<Invoice> findByAccount(String accountId);

    List<Invoice> findBySubscription(String subscriptionId);

    /**
     * Returns the earliest issued {@code OPEN} invoice of the subscription, if any.
     */
    Optional<Invoice> findFirstOpenBySubscription(String subscriptionId);

    void insert(Invoice invoice);

    /**
     * Moves the invoice from {@code expected} to {@code next}; returns {@code false} when it is no longer {@code expected}.
     */
    boolean updateStatus(String id, InvoiceStatus expected, InvoiceStatus next, Instant paidAt);
}
