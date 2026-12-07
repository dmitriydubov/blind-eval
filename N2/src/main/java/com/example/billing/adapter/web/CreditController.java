package com.example.billing.adapter.web;

import com.example.billing.adapter.web.CreditViews.CreditEntryView;
import com.example.billing.adapter.web.CreditViews.CreditGrantRequest;
import com.example.billing.application.CreditGrantResult;
import com.example.billing.application.CreditService;
import com.example.billing.application.GrantCreditCommand;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoints for manual credit grants and the credit journal of an organization.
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
        return IdempotentResponses.of(result, CreditViewMapper.toEntryView(result.entry(), result.replayed()));
    }

    @GetMapping
    public List<CreditEntryView> history(@PathVariable("accountId") String accountId) {
        return CreditViewMapper.toJournalViews(credits.history(accountId));
    }
}
