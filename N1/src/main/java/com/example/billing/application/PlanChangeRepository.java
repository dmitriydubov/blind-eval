package com.example.billing.application;

import com.example.billing.domain.PlanChange;
import java.util.List;
import java.util.Optional;

public interface PlanChangeRepository {

    Optional<PlanChange> findByIdempotencyKey(String subscriptionId, String idempotencyKey);

    void insert(PlanChange change);

    /**
     * Returns the subscription's applied plan changes in the order they were applied.
     */
    List<PlanChange> findBySubscription(String subscriptionId);
}
