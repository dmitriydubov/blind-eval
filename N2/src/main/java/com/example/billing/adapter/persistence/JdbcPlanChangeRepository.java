package com.example.billing.adapter.persistence;

import com.example.billing.application.PlanChangeRepository;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.PlanChangeQuote;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for applied plan changes with their full stored proration result.
 */
public class JdbcPlanChangeRepository extends JdbcKeyedJournalRepository<PlanChange> implements PlanChangeRepository {

    private static final String COLUMNS = "id, subscription_id, idempotency_key, applied_at, proration_invoice_id, "
            + "from_plan_code, to_plan_code, from_seats, to_seats, effective_date, period_end, total_days, "
            + "remaining_days, unused_credit, prorated_charge, net_amount, credit_applied, credit_added, amount_due";

    public JdbcPlanChangeRepository(JdbcClient jdbc) {
        super(jdbc, "plan_changes", COLUMNS, "subscription_id");
    }

    @Override
    Object[] values(PlanChange change) {
        PlanChangeQuote quote = change.quote();
        return new Object[] {
            change.id(), quote.subscriptionId(), change.idempotencyKey(),
            JdbcRepositorySupport.toUtc(change.appliedAt()), JdbcRepositorySupport.nullable(change.prorationInvoiceId()),
            quote.fromPlanCode(), quote.toPlanCode(), quote.fromSeats(), quote.toSeats(),
            quote.effectiveDate(), quote.periodEnd(), quote.totalDays(), quote.remainingDays(),
            JdbcRepositorySupport.decimal(quote.unusedCredit()), JdbcRepositorySupport.decimal(quote.proratedCharge()),
            JdbcRepositorySupport.decimal(quote.netAmount()), JdbcRepositorySupport.decimal(quote.creditApplied()),
            JdbcRepositorySupport.decimal(quote.creditAdded()), JdbcRepositorySupport.decimal(quote.amountDue())
        };
    }

    @Override
    PlanChange map(ResultSet rs) throws SQLException {
        PlanChangeQuote quote = new PlanChangeQuote(
                rs.getString("subscription_id"),
                rs.getString("from_plan_code"),
                rs.getString("to_plan_code"),
                rs.getInt("from_seats"),
                rs.getInt("to_seats"),
                rs.getObject("effective_date", LocalDate.class),
                rs.getObject("period_end", LocalDate.class),
                rs.getLong("total_days"),
                rs.getLong("remaining_days"),
                JdbcRepositorySupport.readMoney(rs, "unused_credit"),
                JdbcRepositorySupport.readMoney(rs, "prorated_charge"),
                JdbcRepositorySupport.readMoney(rs, "net_amount"),
                JdbcRepositorySupport.readMoney(rs, "credit_applied"),
                JdbcRepositorySupport.readMoney(rs, "credit_added"),
                JdbcRepositorySupport.readMoney(rs, "amount_due")
        );
        return new PlanChange(rs.getString("id"), rs.getString("idempotency_key"), quote,
                JdbcRepositorySupport.readOptional(rs, "proration_invoice_id"),
                JdbcRepositorySupport.readInstant(rs, "applied_at"));
    }
}
