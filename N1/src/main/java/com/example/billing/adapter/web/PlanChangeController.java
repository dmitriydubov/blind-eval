package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.PlanChangeQuoteRequest;
import com.example.billing.adapter.web.ApiViews.PlanChangeQuoteView;
import com.example.billing.adapter.web.ApiViews.PlanChangeRequest;
import com.example.billing.adapter.web.ApiViews.PlanChangeView;
import com.example.billing.application.PlanChangeCommand;
import com.example.billing.application.PlanChangeResult;
import com.example.billing.application.PlanChangeService;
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
 * HTTP endpoints for quoting, applying, and listing mid-period plan and seat changes.
 */
@RestController
@RequestMapping("/api/subscriptions/{subscriptionId}")
public class PlanChangeController {

    private final PlanChangeService planChanges;

    public PlanChangeController(PlanChangeService planChanges) {
        this.planChanges = planChanges;
    }

    @PostMapping("/plan-change/quote")
    public PlanChangeQuoteView quote(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeQuoteRequest req
    ) {
        PlanChangeCommand cmd = new PlanChangeCommand(
                subscriptionId, null, req.targetPlanCode(), req.targetSeats(), req.effectiveAt());
        return BillingViewMapper.toQuoteView(planChanges.quote(cmd));
    }

    @PostMapping("/plan-change")
    public ResponseEntity<PlanChangeView> apply(
            @PathVariable("subscriptionId") String subscriptionId,
            @RequestBody PlanChangeRequest req
    ) {
        PlanChangeCommand cmd = new PlanChangeCommand(
                subscriptionId, req.idempotencyKey(), req.targetPlanCode(), req.targetSeats(), req.effectiveAt());
        PlanChangeResult result = planChanges.apply(cmd);
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(BillingViewMapper.toPlanChangeView(result.change(), result.replayed()));
    }

    @GetMapping("/plan-changes")
    public List<PlanChangeView> list(@PathVariable("subscriptionId") String subscriptionId) {
        return planChanges.listBySubscription(subscriptionId).stream()
                .map(change -> BillingViewMapper.toPlanChangeView(change, false))
                .toList();
    }
}
