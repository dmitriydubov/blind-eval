package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PlanChangeViews.PlanChangeQuoteView;
import com.example.billing.adapter.web.PlanChangeViews.PlanChangeRequest;
import com.example.billing.adapter.web.PlanChangeViews.PlanChangeView;
import com.example.billing.application.PlanChangeCommand;
import com.example.billing.application.PlanChangeResult;
import com.example.billing.application.PlanChangeService;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for quoting and applying a plan or seat change and for the history of applied changes.
 */
@RestController
@RequestMapping("/api/subscriptions/{subscriptionId}")
public class PlanChangeController {

    private final PlanChangeService changes;

    public PlanChangeController(PlanChangeService changes) {
        this.changes = changes;
    }

    @PostMapping("/plan-change/quote")
    public PlanChangeQuoteView quote(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeRequest req
    ) {
        return PlanChangeViewMapper.toQuoteView(changes.quote(command(subscriptionId, req)));
    }

    @PostMapping("/plan-change")
    public ResponseEntity<PlanChangeView> apply(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeRequest req
    ) {
        PlanChangeResult result = changes.apply(command(subscriptionId, req));
        return IdempotentResponses.of(result, PlanChangeViewMapper.toChangeView(result.change(), result.replayed()));
    }

    @GetMapping("/plan-changes")
    public List<PlanChangeView> history(@PathVariable("subscriptionId") String subscriptionId) {
        return PlanChangeViewMapper.toHistoryViews(changes.history(subscriptionId));
    }

    private static PlanChangeCommand command(String subscriptionId, PlanChangeRequest req) {
        return new PlanChangeCommand(subscriptionId, req.idempotencyKey(), req.targetPlanCode(), req.targetSeats(),
                req.effectiveAt());
    }
}
