package com.example.billing.application;

import java.util.List;
import java.util.Optional;

/**
 * Append-only rows that belong to one owner, carry an idempotency key unique per owner and are read back in the order
 * they were written.
 */
public interface KeyedJournal<T> {

    void insert(T row);

    Optional<T> findByIdempotencyKey(String ownerId, String idempotencyKey);

    List<T> findByOwner(String ownerId);
}
