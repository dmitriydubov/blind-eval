package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.QuotaView;
import com.example.billing.adapter.web.ApiViews.UsageRequest;
import com.example.billing.adapter.web.ApiViews.UsageView;
import com.example.billing.application.RecordUsageCommand;
import com.example.billing.application.UsageService;
import com.example.billing.application.UsageWriteResult;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for metered usage ingestion and quota inspection.
 */
@RestController
@RequestMapping("/api/subscriptions/{subscriptionId}")
public class UsageController {

    private final UsageService usage;

    public UsageController(UsageService usage) {
        this.usage = usage;
    }

    @PostMapping("/usage")
    public ResponseEntity<UsageView> record(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody UsageRequest req
    ) {
        RecordUsageCommand cmd = new RecordUsageCommand(
                subscriptionId,
                req.idempotencyKey(),
                req.metric(),
                req.units(),
                req.recordedAt()
        );
        UsageWriteResult result = usage.record(cmd);
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(ViewMapper.toUsageView(result.record(), result.replayed()));
    }

    @GetMapping("/usage")
    public List<UsageView> list(@PathVariable("subscriptionId") String subscriptionId) {
        return usage.listBySubscription(subscriptionId).stream()
                .map(rec -> ViewMapper.toUsageView(rec, false))
                .toList();
    }

    @GetMapping("/quota")
    public QuotaView getQuota(@PathVariable("subscriptionId") String subscriptionId) {
        return ViewMapper.toQuotaView(usage.getQuota(subscriptionId));
    }
}
