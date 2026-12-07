package com.example.billing.application;

import com.example.billing.domain.CreditEntry;

/**
 * Journal of credit balance movements of an organization; the owner is the organization (accountId).
 */
public interface CreditEntryRepository extends KeyedJournal<CreditEntry> {
}
