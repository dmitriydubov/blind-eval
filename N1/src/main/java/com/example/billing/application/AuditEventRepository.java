package com.example.billing.application;

import com.example.billing.domain.AuditEvent;
import java.util.List;

public interface AuditEventRepository {

    void append(AuditEvent event);

    List<AuditEvent> findByEntity(String entityType, String entityId);
}
