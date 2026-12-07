package com.example.billing.adapter.web;

import com.example.billing.adapter.web.CreditViews.CreditEntryView;
import com.example.billing.domain.CreditEntry;
import java.util.List;

/**
 * Maps credit journal entries to HTTP views; an entry without a reference shows referenceId as JSON null.
 */
public final class CreditViewMapper {

    private CreditViewMapper() {
    }

    public static CreditEntryView toEntryView(CreditEntry entry, boolean replayed) {
        return new CreditEntryView(
                entry.id(),
                entry.accountId(),
                entry.type().name(),
                entry.amount().toString(),
                entry.balanceAfter().toString(),
                entry.referenceId().orElse(null),
                entry.reason(),
                entry.createdAt().toString(),
                replayed
        );
    }

    public static List<CreditEntryView> toJournalViews(List<CreditEntry> entries) {
        return entries.stream().map(entry -> toEntryView(entry, false)).toList();
    }
}
