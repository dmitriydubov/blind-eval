package com.example.billing.adapter.persistence;

import com.example.billing.application.AuditEventRepository;
import com.example.billing.domain.AuditEvent;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for append-only transactional audit events.
 */
public class JdbcAuditEventRepository implements AuditEventRepository {

    private static final String COLUMNS = "id, entity_type, entity_id, event_type, payload, occurred_at";

    private final JdbcClient jdbc;

    public JdbcAuditEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(AuditEvent event) {
        JdbcRepositorySupport.insertRow(
                jdbc,
                "audit_events",
                COLUMNS,
                event.id(),
                event.entityType(),
                event.entityId(),
                event.eventType(),
                event.payload(),
                JdbcRepositorySupport.toUtc(event.occurredAt())
        );
    }

    @Override
    public List<AuditEvent> findByEntity(String entityType, String entityId) {
        String sql = "SELECT " + COLUMNS + " FROM audit_events "
                + "WHERE entity_type = :entityType AND entity_id = :entityId ORDER BY seq ASC";
        return JdbcRepositorySupport.queryList(
                jdbc,
                sql,
                JdbcRepositorySupport.params("entityType", entityType, "entityId", entityId),
                rs -> new AuditEvent(
                        rs.getString("id"),
                        rs.getString("entity_type"),
                        rs.getString("entity_id"),
                        rs.getString("event_type"),
                        rs.getString("payload"),
                        JdbcRepositorySupport.readInstant(rs, "occurred_at")
                )
        );
    }
}
