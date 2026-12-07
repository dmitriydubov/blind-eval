package com.example.billing.application;

import com.example.billing.domain.UsageRecord;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UsageRepository {

    Optional<UsageRecord> findByIdempotencyKey(String subscriptionId, String idempotencyKey);

    boolean insertIfAbsent(UsageRecord record);

    long sumUnitsInPeriod(String subscriptionId, Instant periodStartInclusive, Instant periodEndExclusive);

    List<UsageRecord> findBySubscription(String subscriptionId);
}
