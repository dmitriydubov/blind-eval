package com.example.billing.config;

import com.example.billing.adapter.persistence.JdbcPlanChangeRepository;
import com.example.billing.application.AccountService;
import com.example.billing.application.AuditService;
import com.example.billing.application.CreditLedger;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceIssuer;
import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.PlanChangeEligibility;
import com.example.billing.application.PlanChangeEvaluator;
import com.example.billing.application.PlanChangeRecorder;
import com.example.billing.application.PlanChangeRepository;
import com.example.billing.application.PlanChangeService;
import com.example.billing.application.PlanChangeSettlement;
import com.example.billing.application.PlanService;
import com.example.billing.application.SubscriptionRepository;
import com.example.billing.application.UsageService;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires quoting, applying and listing in-period plan changes.
 */
@Configuration
public class PlanChangeConfiguration {

    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final Clock clock;

    public PlanChangeConfiguration(JdbcClient jdbc, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.clock = clock;
    }

    @Bean
    public PlanChangeRepository planChangeRepository() {
        return new JdbcPlanChangeRepository(jdbc);
    }

    @Bean
    public PlanChangeEvaluator planChangeEvaluator(PlanService plans, InvoiceRepository invoices, UsageService usage) {
        return new PlanChangeEvaluator(plans, new PlanChangeEligibility(invoices, usage, planChangeRepository()), clock);
    }

    @Bean
    public PlanChangeRecorder planChangeRecorder(
            SubscriptionRepository subscriptions,
            InvoiceIssuer issuer,
            CreditLedger ledger,
            AuditService audit
    ) {
        PlanChangeSettlement settlement = new PlanChangeSettlement(issuer, ledger, ids);
        return new PlanChangeRecorder(subscriptions, settlement, planChangeRepository(), audit, ids, clock);
    }

    @Bean
    public PlanChangeService planChangeService(
            SubscriptionRepository subscriptions,
            AccountService accounts,
            PlanChangeEvaluator evaluator,
            PlanChangeRecorder recorder
    ) {
        return new PlanChangeService(subscriptions, accounts, planChangeRepository(), evaluator, recorder);
    }
}
