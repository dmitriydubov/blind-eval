package com.example.billing.config;

import com.example.billing.adapter.persistence.JdbcCreditEntryRepository;
import com.example.billing.application.AccountRepository;
import com.example.billing.application.AccountService;
import com.example.billing.application.AuditService;
import com.example.billing.application.CreditEntryRepository;
import com.example.billing.application.CreditLedger;
import com.example.billing.application.CreditService;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceIssuer;
import com.example.billing.application.InvoiceRepository;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires the credit journal, invoice issuing with credit and manual credit grants.
 */
@Configuration
public class CreditConfiguration {

    private final JdbcClient jdbc;
    private final AccountRepository accounts;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public CreditConfiguration(JdbcClient jdbc, AccountRepository accounts, AuditService audit, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Bean
    public CreditEntryRepository creditEntryRepository() {
        return new JdbcCreditEntryRepository(jdbc);
    }

    @Bean
    public CreditLedger creditLedger() {
        return new CreditLedger(accounts, creditEntryRepository(), audit, ids, clock);
    }

    @Bean
    public InvoiceIssuer invoiceIssuer(InvoiceRepository invoices) {
        return new InvoiceIssuer(invoices, creditLedger(), audit);
    }

    @Bean
    public CreditService creditService(AccountService accountService) {
        return new CreditService(accountService, creditEntryRepository(), creditLedger());
    }
}
