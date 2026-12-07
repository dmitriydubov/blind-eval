package com.example.billing.application;

import com.example.billing.domain.UsageRecord;

public record UsageWriteResult(
        UsageRecord record,
        boolean replayed
) implements IdempotentResult {
}
