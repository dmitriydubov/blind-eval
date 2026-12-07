package com.example.billing.adapter.persistence;

import com.example.billing.application.AccountRepository;
import com.example.billing.domain.Account;
import com.example.billing.domain.AccountStatus;
import com.example.billing.domain.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for customer accounts and their credit balance.
 */
public class JdbcAccountRepository implements AccountRepository {

    private static final String COLUMNS = "id, external_ref, name, status, credit_balance, created_at";

    private final JdbcClient jdbc;

    public JdbcAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Account> findById(String id) {
        String sql = "SELECT " + COLUMNS + " FROM accounts WHERE id = :id";
        return JdbcRepositorySupport.queryOptional(jdbc, sql, Map.of("id", id), JdbcAccountRepository::mapAccount);
    }

    @Override
    public Optional<Account> lockById(String id) {
        String sql = "SELECT " + COLUMNS + " FROM accounts WHERE id = :id FOR UPDATE";
        return JdbcRepositorySupport.queryOptional(jdbc, sql, Map.of("id", id), JdbcAccountRepository::mapAccount);
    }

    @Override
    public boolean insertIfAbsent(Account account) {
        return JdbcRepositorySupport.tryInsertRow(
                jdbc,
                "accounts",
                COLUMNS,
                account.id(),
                account.externalRef(),
                account.name(),
                account.status().name(),
                account.creditBalance().asBigDecimal(),
                JdbcRepositorySupport.toUtc(account.createdAt())
        );
    }

    @Override
    public void updateStatus(String id, AccountStatus status) {
        JdbcRepositorySupport.execute(jdbc, "UPDATE accounts SET status = :status WHERE id = :id",
                JdbcRepositorySupport.params("status", status.name(), "id", id));
    }

    @Override
    public boolean updateCreditBalance(String id, Money expected, Money next) {
        String sql = "UPDATE accounts SET credit_balance = :next WHERE id = :id AND credit_balance = :expected";
        return JdbcRepositorySupport.execute(jdbc, sql, JdbcRepositorySupport.params(
                "next", next.asBigDecimal(), "id", id, "expected", expected.asBigDecimal())) == 1;
    }

    private static Account mapAccount(ResultSet rs) throws SQLException {
        return new Account(
                rs.getString("id"),
                rs.getString("external_ref"),
                rs.getString("name"),
                AccountStatus.valueOf(rs.getString("status")),
                Money.ofDecimal(rs.getBigDecimal("credit_balance")),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
