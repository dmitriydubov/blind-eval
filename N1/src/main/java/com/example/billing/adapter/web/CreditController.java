package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.CreditEntryView;
import com.example.billing.adapter.web.ApiViews.CreditGrantRequest;
import com.example.billing.application.CreditGrantResult;
import com.example.billing.application.CreditService;
import com.example.billing.application.GrantCreditCommand;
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
 * HTTP endpoints for granting organization credits and reading the credit movement journal.
 */
@RestController
@RequestMapping("/api/accounts/{accountId}/credits")
public class CreditController {

    private final CreditService credits;

    public CreditController(CreditService credits) {
        this.credits = credits;
    }

    @PostMapping
    public ResponseEntity<CreditEntryView> grant(
            @PathVariable("accountId") String accountId,
            @RequestBody CreditGrantRequest req
    ) {
        CreditGrantResult result = credits.grant(
                new GrantCreditCommand(accountId, req.idempotencyKey(), req.amount(), req.reason()));
        HttpStatus status = result.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(BillingViewMapper.toCreditEntryView(result.entry(), result.replayed()));
    }

    @GetMapping
    public List<CreditEntryView> list(@PathVariable("accountId") String accountId) {
        return credits.listByAccount(accountId).stream()
                .map(entry -> BillingViewMapper.toCreditEntryView(entry, false))
                .toList();
    }
}
