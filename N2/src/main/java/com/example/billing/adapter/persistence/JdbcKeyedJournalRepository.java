package com.example.billing.adapter.persistence;

import com.example.billing.application.KeyedJournal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence of an append-only table whose rows belong to one owner, carry an optional idempotency key
 * unique per owner and are numbered by the identity column seq in insertion order.
 *
 * <p>Rows are listed by seq; the order matches the order of writes because every insert happens while the owner's
 * organization row is locked.
 */
abstract class JdbcKeyedJournalRepository<T> implements KeyedJournal<T> {

    private final JdbcClient jdbc;
    private final String table;
    private final String columns;
    private final String ownerColumn;

    JdbcKeyedJournalRepository(JdbcClient jdbc, String table, String columns, String ownerColumn) {
        this.jdbc = jdbc;
        this.table = table;
        this.columns = columns;
        this.ownerColumn = ownerColumn;
    }

    @Override
    public void insert(T row) {
        JdbcRepositorySupport.insertRow(jdbc, table, columns, values(row));
    }

    @Override
    public Optional<T> findByIdempotencyKey(String ownerId, String idempotencyKey) {
        String sql = select() + " WHERE " + ownerColumn + " = :owner AND idempotency_key = :key";
        return JdbcRepositorySupport.queryOptional(jdbc, sql,
                JdbcRepositorySupport.params("owner", ownerId, "key", idempotencyKey), this::map);
    }

    @Override
    public List<T> findByOwner(String ownerId) {
        String sql = select() + " WHERE " + ownerColumn + " = :owner ORDER BY seq ASC";
        return JdbcRepositorySupport.queryList(jdbc, sql, Map.of("owner", ownerId), this::map);
    }

    /** Column values of a row in the order of the column list. */
    abstract Object[] values(T row);

    abstract T map(ResultSet rs) throws SQLException;

    private String select() {
        return "SELECT " + columns + " FROM " + table;
    }
}
