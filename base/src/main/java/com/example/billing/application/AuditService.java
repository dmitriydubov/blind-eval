package com.example.billing.application;

import com.example.billing.domain.AuditEvent;
import java.time.Clock;
import java.util.List;

/**
 * Appends and queries transactional audit trail entries.
 */
public class AuditService {

    private final AuditEventRepository events;
    private final IdGenerator ids;
    private final Clock clock;

    public AuditService(AuditEventRepository events, IdGenerator ids, Clock clock) {
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    public void append(String entityType, String entityId, String eventType, String payload) {
        AuditEvent event = new AuditEvent(
                ids.nextId(),
                entityType,
                entityId,
                eventType,
                payload,
                clock.instant()
        );
        events.append(event);
    }

    public List<AuditEvent> listByEntity(String rawEntityType, String rawEntityId) {
        String entityType = InputValidator.requireCode(rawEntityType, "entityType");
        String entityId = InputValidator.requireKey(rawEntityId, "entityId");
        return events.findByEntity(entityType, entityId);
    }
}
