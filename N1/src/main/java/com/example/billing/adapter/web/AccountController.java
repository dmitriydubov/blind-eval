package com.example.billing.adapter.web;

import com.example.billing.adapter.web.ApiViews.AccountRequest;
import com.example.billing.adapter.web.ApiViews.AccountView;
import com.example.billing.adapter.web.ApiViews.InvoiceView;
import com.example.billing.application.AccountService;
import com.example.billing.application.CreateAccountCommand;
import com.example.billing.application.InvoiceService;
import com.example.billing.domain.Account;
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
 * HTTP endpoints for customer accounts and account-scoped invoice queries.
 */
@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    private final AccountService accounts;
    private final InvoiceService invoices;

    public AccountController(AccountService accounts, InvoiceService invoices) {
        this.accounts = accounts;
        this.invoices = invoices;
    }

    @PostMapping
    public ResponseEntity<AccountView> create(@RequestBody AccountRequest req) {
        Account created = accounts.create(new CreateAccountCommand(req.externalRef(), req.name()));
        return ResponseEntity.status(HttpStatus.CREATED).body(ViewMapper.toAccountView(created));
    }

    @GetMapping("/{accountId}")
    public AccountView get(@PathVariable("accountId") String accountId) {
        return ViewMapper.toAccountView(accounts.getById(accountId));
    }

    @PostMapping("/{accountId}/{action:suspend|activate}")
    public AccountView transition(
            @PathVariable("accountId") String accountId,
            @PathVariable("action") String action
    ) {
        Account updated = "suspend".equals(action) ? accounts.suspend(accountId) : accounts.activate(accountId);
        return ViewMapper.toAccountView(updated);
    }

    @GetMapping("/{accountId}/invoices")
    public List<InvoiceView> listInvoices(@PathVariable("accountId") String accountId) {
        return invoices.listByAccount(accountId).stream()
                .map(BillingViewMapper::toInvoiceView)
                .toList();
    }
}
