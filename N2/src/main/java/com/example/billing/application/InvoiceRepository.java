package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface InvoiceRepository {

    Optional<Invoice> findById(String id);

    /** Reads the invoice and holds its row lock until the transaction ends. */
    Optional<Invoice> lockById(String id);

    /** The earliest issued OPEN invoice of the subscription, ties broken by id. */
    Optional<Invoice> findFirstOpenBySubscription(String subscriptionId);

    List<Invoice> findByAccount(String accountId);

    List<Invoice> findBySubscription(String subscriptionId);

    void insert(Invoice invoice);

    /** Moves an OPEN invoice to the given status; false when the invoice is not OPEN any more. */
    boolean updateOpenStatus(String id, InvoiceStatus status, Instant paidAt);
}
