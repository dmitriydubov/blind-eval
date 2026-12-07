package com.example.billing.adapter.persistence;

import com.example.billing.application.SubscriptionRepository;
import com.example.billing.domain.Subscription;
import com.example.billing.domain.SubscriptionStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for subscriptions with optimistic version checks.
 */
public class JdbcSubscriptionRepository implements SubscriptionRepository {

    private final JdbcClient jdbc;

    public JdbcSubscriptionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Subscription> findById(String id) {
        String sql = "SELECT id, account_id, plan_code, seats, status, period_start, period_end, created_at, version "
                + "FROM subscriptions WHERE id = :id";
        return JdbcRepositorySupport.queryOptional(jdbc, sql, Map.of("id", id), JdbcSubscriptionRepository::mapSubscription);
    }

    @Override
    public boolean existsNonCanceledByAccount(String accountId) {
        Long count = jdbc.sql("SELECT COUNT(*) FROM subscriptions WHERE account_id = :accountId AND status <> 'CANCELED'")
                .param("accountId", accountId)
                .query(Long.class)
                .single();
        return count > 0L;
    }

    @Override
    public void insert(Subscription sub) {
        String sql = "INSERT INTO subscriptions (id, account_id, plan_code, seats, status, period_start, period_end, created_at, version) "
                + "VALUES (:id, :accountId, :planCode, :seats, :status, :periodStart, :periodEnd, :createdAt, :version)";
        JdbcRepositorySupport.execute(jdbc, sql, subscriptionParams(sub, sub.version()));
    }

    @Override
    public boolean update(Subscription sub, long expectedVersion) {
        String sql = "UPDATE subscriptions SET plan_code = :planCode, seats = :seats, status = :status, "
                + "period_start = :periodStart, period_end = :periodEnd, version = :version "
                + "WHERE id = :id AND version = :expectedVersion";
        Map<String, Object> values = subscriptionParams(sub, expectedVersion);
        return JdbcRepositorySupport.execute(jdbc, sql, values) == 1;
    }

    private static Map<String, Object> subscriptionParams(Subscription sub, long expectedVersion) {
        return JdbcRepositorySupport.params(
                "id", sub.id(),
                "accountId", sub.accountId(),
                "planCode", sub.planCode(),
                "seats", sub.seats(),
                "status", sub.status().name(),
                "periodStart", sub.periodStart(),
                "periodEnd", sub.periodEnd(),
                "createdAt", JdbcRepositorySupport.toUtc(sub.createdAt()),
                "version", sub.version(),
                "expectedVersion", expectedVersion
        );
    }

    private static Subscription mapSubscription(ResultSet rs) throws SQLException {
        return new Subscription(
                rs.getString("id"),
                rs.getString("account_id"),
                rs.getString("plan_code"),
                rs.getInt("seats"),
                SubscriptionStatus.valueOf(rs.getString("status")),
                rs.getObject("period_start", LocalDate.class),
                rs.getObject("period_end", LocalDate.class),
                JdbcRepositorySupport.readInstant(rs, "created_at"),
                rs.getLong("version")
        );
    }
}
