package com.example.billing.application;

import com.example.billing.domain.Subscription;
import java.util.Optional;

public interface SubscriptionRepository {

    Optional<Subscription> findById(String id);

    boolean existsNonCanceledByAccount(String accountId);

    void insert(Subscription subscription);

    boolean update(Subscription subscription, long expectedVersion);
}
