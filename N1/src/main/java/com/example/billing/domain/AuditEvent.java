package com.example.billing.domain;

import java.time.Instant;

public record AuditEvent(
        String id,
        String entityType,
        String entityId,
        String eventType,
        String payload,
        Instant occurredAt
) {
}
