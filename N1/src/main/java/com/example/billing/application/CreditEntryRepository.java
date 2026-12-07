package com.example.billing.application;

import com.example.billing.domain.CreditEntry;
import java.util.List;
import java.util.Optional;

public interface CreditEntryRepository {

    Optional<CreditEntry> findByIdempotencyKey(String accountId, String idempotencyKey);

    void insert(CreditEntry entry);

    /**
     * Returns the account's credit movements in the order they were posted.
     */
    List<CreditEntry> findByAccount(String accountId);
}
