package com.example.billing.adapter.persistence;

import com.example.billing.application.PlanChangeRepository;
import com.example.billing.domain.Money;
import com.example.billing.domain.PlanChange;
import com.example.billing.domain.Proration;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for applied subscription plan changes and their proration figures.
 */
public class JdbcPlanChangeRepository implements PlanChangeRepository {

    private static final String COLUMNS = "id, subscription_id, idempotency_key, from_plan_code, to_plan_code, "
            + "from_seats, to_seats, effective_date, period_end, total_days, remaining_days, unused_credit, "
            + "prorated_charge, net_amount, credit_applied, credit_added, amount_due, proration_invoice_id, applied_at";

    private final JdbcClient jdbc;

    public JdbcPlanChangeRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<PlanChange> findByIdempotencyKey(String subscriptionId, String idempotencyKey) {
        String sql = "SELECT " + COLUMNS + " FROM plan_changes WHERE subscription_id = :subId AND idempotency_key = :key";
        return JdbcRepositorySupport.queryOptional(jdbc, sql,
                JdbcRepositorySupport.params("subId", subscriptionId, "key", idempotencyKey),
                JdbcPlanChangeRepository::mapChange);
    }

    @Override
    public void insert(PlanChange change) {
        Proration p = change.proration();
        JdbcRepositorySupport.insertRow(
                jdbc,
                "plan_changes",
                COLUMNS,
                change.id(),
                p.subscriptionId(),
                change.idempotencyKey(),
                p.fromPlanCode(),
                p.toPlanCode(),
                p.fromSeats(),
                p.toSeats(),
                p.effectiveDate(),
                p.periodEnd(),
                p.totalDays(),
                p.remainingDays(),
                p.unusedCredit().asBigDecimal(),
                p.proratedCharge().asBigDecimal(),
                p.netAmount().asBigDecimal(),
                p.creditApplied().asBigDecimal(),
                p.creditAdded().asBigDecimal(),
                p.amountDue().asBigDecimal(),
                change.prorationInvoiceId(),
                JdbcRepositorySupport.toUtc(change.appliedAt())
        );
    }

    @Override
    public List<PlanChange> findBySubscription(String subscriptionId) {
        String sql = "SELECT " + COLUMNS + " FROM plan_changes WHERE subscription_id = :subId ORDER BY seq ASC";
        return JdbcRepositorySupport.queryList(jdbc, sql, Map.of("subId", subscriptionId), JdbcPlanChangeRepository::mapChange);
    }

    private static PlanChange mapChange(ResultSet rs) throws SQLException {
        Proration proration = new Proration(
                rs.getString("subscription_id"),
                rs.getString("from_plan_code"),
                rs.getString("to_plan_code"),
                rs.getInt("from_seats"),
                rs.getInt("to_seats"),
                rs.getObject("effective_date", LocalDate.class),
                rs.getObject("period_end", LocalDate.class),
                rs.getLong("total_days"),
                rs.getLong("remaining_days"),
                money(rs, "unused_credit"),
                money(rs, "prorated_charge"),
                money(rs, "net_amount"),
                money(rs, "credit_applied"),
                money(rs, "credit_added"),
                money(rs, "amount_due")
        );
        return new PlanChange(
                rs.getString("id"),
                rs.getString("idempotency_key"),
                proration,
                rs.getString("proration_invoice_id"),
                JdbcRepositorySupport.readInstant(rs, "applied_at")
        );
    }

    private static Money money(ResultSet rs, String column) throws SQLException {
        return Money.ofDecimal(rs.getBigDecimal(column));
    }
}
