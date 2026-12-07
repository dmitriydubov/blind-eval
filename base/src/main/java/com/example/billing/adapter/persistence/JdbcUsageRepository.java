package com.example.billing.adapter.persistence;

import com.example.billing.application.UsageRepository;
import com.example.billing.domain.UsageRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for metered usage events.
 */
public class JdbcUsageRepository implements UsageRepository {

    private static final String COLUMNS =
            "id, subscription_id, idempotency_key, metric, units, recorded_at, created_at";

    private final JdbcClient jdbc;

    public JdbcUsageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<UsageRecord> findByIdempotencyKey(String subscriptionId, String idempotencyKey) {
        String sql = "SELECT " + COLUMNS + " FROM usage_records WHERE subscription_id = :subId AND idempotency_key = :key";
        return JdbcRepositorySupport.queryOptional(jdbc, sql,
                JdbcRepositorySupport.params("subId", subscriptionId, "key", idempotencyKey), JdbcUsageRepository::mapUsage);
    }

    @Override
    public boolean insertIfAbsent(UsageRecord record) {
        return JdbcRepositorySupport.tryInsertRow(
                jdbc,
                "usage_records",
                COLUMNS,
                record.id(),
                record.subscriptionId(),
                record.idempotencyKey(),
                record.metric(),
                record.units(),
                JdbcRepositorySupport.toUtc(record.recordedAt()),
                JdbcRepositorySupport.toUtc(record.createdAt())
        );
    }

    @Override
    public long sumUnitsInPeriod(String subscriptionId, Instant periodStartInclusive, Instant periodEndExclusive) {
        return jdbc.sql("SELECT COALESCE(SUM(units), 0) FROM usage_records "
                        + "WHERE subscription_id = :subId AND recorded_at >= :startAt AND recorded_at < :endAt")
                .params(JdbcRepositorySupport.params(
                        "subId", subscriptionId,
                        "startAt", JdbcRepositorySupport.toUtc(periodStartInclusive),
                        "endAt", JdbcRepositorySupport.toUtc(periodEndExclusive)))
                .query(Long.class)
                .single();
    }

    @Override
    public List<UsageRecord> findBySubscription(String subscriptionId) {
        String sql = "SELECT " + COLUMNS + " FROM usage_records WHERE subscription_id = :subId ORDER BY recorded_at ASC, id ASC";
        return JdbcRepositorySupport.queryList(jdbc, sql, Map.of("subId", subscriptionId), JdbcUsageRepository::mapUsage);
    }

    private static UsageRecord mapUsage(ResultSet rs) throws SQLException {
        return new UsageRecord(
                rs.getString("id"),
                rs.getString("subscription_id"),
                rs.getString("idempotency_key"),
                rs.getString("metric"),
                rs.getLong("units"),
                JdbcRepositorySupport.readInstant(rs, "recorded_at"),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
