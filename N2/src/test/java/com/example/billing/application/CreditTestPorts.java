package com.example.billing.application;

import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.PlanChange;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * In-memory credit journal and plan change history with an injectable write failure for unit tests.
 */
public final class CreditTestPorts {

    private final List<CreditEntry> entryList = new ArrayList<>();
    private final List<PlanChange> changeList = new ArrayList<>();
    private boolean failEntryInsert;

    public final CreditEntryRepository entries = new CreditEntryRepository() {
        @Override
        public void insert(CreditEntry entry) {
            if (failEntryInsert) {
                throw new IllegalStateException("credit journal is unavailable");
            }
            entryList.add(entry);
        }

        @Override
        public Optional<CreditEntry> findByIdempotencyKey(String accountId, String idempotencyKey) {
            return entryList.stream()
                    .filter(e -> e.accountId().equals(accountId) && e.idempotencyKey().equals(Optional.of(idempotencyKey)))
                    .findFirst();
        }

        @Override
        public List<CreditEntry> findByOwner(String accountId) {
            return entryList.stream().filter(e -> e.accountId().equals(accountId)).toList();
        }
    };

    public final PlanChangeRepository changes = new PlanChangeRepository() {
        @Override
        public void insert(PlanChange change) {
            changeList.add(change);
        }

        @Override
        public Optional<PlanChange> findByIdempotencyKey(String subscriptionId, String idempotencyKey) {
            return changeList.stream()
                    .filter(c -> c.quote().subscriptionId().equals(subscriptionId) && c.idempotencyKey().equals(idempotencyKey))
                    .findFirst();
        }

        @Override
        public List<PlanChange> findByOwner(String subscriptionId) {
            return changeList.stream().filter(c -> c.quote().subscriptionId().equals(subscriptionId)).toList();
        }
    };

    public void failEntryInsert(boolean value) {
        this.failEntryInsert = value;
    }
}
