package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.PeriodCloseView;
import com.example.billing.adapter.web.ApiViews.SubscriptionCreatedView;
import com.example.billing.adapter.web.ApiViews.SubscriptionRequest;
import com.example.billing.adapter.web.ApiViews.SubscriptionView;
import com.example.billing.application.CreateSubscriptionCommand;
import com.example.billing.application.InvoiceService;
import com.example.billing.application.PeriodCloseResult;
import com.example.billing.application.SubscriptionCreationResult;
import com.example.billing.application.SubscriptionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for subscription lifecycle and period closing.
 */
@RestController
@RequestMapping("/api/subscriptions")
public class SubscriptionController {

    private final SubscriptionService subscriptions;
    private final InvoiceService invoices;

    public SubscriptionController(SubscriptionService subscriptions, InvoiceService invoices) {
        this.subscriptions = subscriptions;
        this.invoices = invoices;
    }

    @PostMapping
    public ResponseEntity<SubscriptionCreatedView> create(@RequestBody SubscriptionRequest req) {
        CreateSubscriptionCommand cmd = new CreateSubscriptionCommand(
                req.accountId(),
                req.planCode(),
                req.seats(),
                req.startDate()
        );
        SubscriptionCreationResult created = subscriptions.create(cmd);
        return ResponseEntity.status(HttpStatus.CREATED).body(BillingViewMapper.toCreatedView(created));
    }

    @GetMapping("/{subscriptionId}")
    public SubscriptionView get(@PathVariable("subscriptionId") String subscriptionId) {
        return ViewMapper.toSubscriptionView(subscriptions.getById(subscriptionId));
    }

    @PostMapping("/{subscriptionId}/{action:pause|resume|cancel}")
    public SubscriptionView transition(
            @PathVariable("subscriptionId") String subscriptionId,
            @PathVariable("action") String action
    ) {
        if ("pause".equals(action)) {
            return ViewMapper.toSubscriptionView(subscriptions.pause(subscriptionId));
        }
        if ("resume".equals(action)) {
            return ViewMapper.toSubscriptionView(subscriptions.resume(subscriptionId));
        }
        return ViewMapper.toSubscriptionView(subscriptions.cancel(subscriptionId));
    }

    @PostMapping("/{subscriptionId}/close-period")
    public PeriodCloseView closePeriod(@PathVariable("subscriptionId") String subscriptionId) {
        PeriodCloseResult closed = invoices.closePeriod(subscriptionId);
        return BillingViewMapper.toPeriodCloseView(closed);
    }
}
