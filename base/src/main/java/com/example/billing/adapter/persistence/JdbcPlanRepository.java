package com.example.billing.adapter.persistence;

import com.example.billing.application.PlanRepository;
import com.example.billing.domain.BillingCycle;
import com.example.billing.domain.Money;
import com.example.billing.domain.Plan;
import com.example.billing.domain.PlanTier;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for tariff plans.
 */
public class JdbcPlanRepository implements PlanRepository {

    private static final String COLUMNS =
            "code, name, tier, billing_cycle, base_price, included_units, overage_unit_price, active";

    private final JdbcClient jdbc;

    public JdbcPlanRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Plan> findByCode(String code) {
        String sql = "SELECT " + COLUMNS + " FROM plans WHERE code = :code";
        return JdbcRepositorySupport.queryOptional(jdbc, sql, Map.of("code", code), JdbcPlanRepository::mapPlan);
    }

    @Override
    public List<Plan> findAll(boolean activeOnly) {
        String filter = activeOnly ? " WHERE active = TRUE ORDER BY code" : " ORDER BY code";
        return JdbcRepositorySupport.queryList(jdbc, "SELECT " + COLUMNS + " FROM plans" + filter, Map.of(), JdbcPlanRepository::mapPlan);
    }

    @Override
    public boolean insertIfAbsent(Plan plan) {
        String sql = "INSERT INTO plans (" + COLUMNS + ") "
                + "VALUES (:code, :name, :tier, :cycle, :basePrice, :includedUnits, :overagePrice, :active)";
        try {
            JdbcRepositorySupport.execute(jdbc, sql, JdbcRepositorySupport.params(
                    "code", plan.code(),
                    "name", plan.name(),
                    "tier", plan.tier().name(),
                    "cycle", plan.cycle().name(),
                    "basePrice", plan.basePrice().asBigDecimal(),
                    "includedUnits", plan.includedUnits(),
                    "overagePrice", plan.overageUnitPrice().asBigDecimal(),
                    "active", plan.active()
            ));
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public void updateActive(String code, boolean active) {
        JdbcRepositorySupport.execute(jdbc, "UPDATE plans SET active = :active WHERE code = :code",
                JdbcRepositorySupport.params("active", active, "code", code));
    }

    private static Plan mapPlan(ResultSet rs) throws SQLException {
        return new Plan(
                rs.getString("code"),
                rs.getString("name"),
                PlanTier.valueOf(rs.getString("tier")),
                BillingCycle.valueOf(rs.getString("billing_cycle")),
                Money.ofDecimal(rs.getBigDecimal("base_price")),
                rs.getLong("included_units"),
                Money.ofDecimal(rs.getBigDecimal("overage_unit_price")),
                rs.getBoolean("active")
        );
    }
}
