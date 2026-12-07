package com.example.billing.application;

import com.example.billing.domain.PlanChange;

/**
 * History of applied plan changes of a subscription; the owner is the subscription (subscriptionId).
 */
public interface PlanChangeRepository extends KeyedJournal<PlanChange> {
}
