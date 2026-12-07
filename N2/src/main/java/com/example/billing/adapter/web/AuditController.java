package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.AuditEventView;
import com.example.billing.application.AuditService;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoint for querying transactional audit events by entity.
 */
@RestController
@RequestMapping("/api/audit-events")
public class AuditController {

    private final AuditService audit;

    public AuditController(AuditService audit) {
        this.audit = audit;
    }

    @GetMapping
    public List<AuditEventView> list(
            @RequestParam("entityType") String entityType,
            @RequestParam("entityId") String entityId
    ) {
        return audit.listByEntity(entityType, entityId).stream()
                .map(BillingViewMapper::toAuditView)
                .toList();
    }
}
