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
 *
 * <p>{@link #lockById} reads with SELECT ... FOR UPDATE: the row stays locked until the transaction ends and a second
 * locking reader waits for the first one to commit, then sees the committed balance.
 */
public class JdbcAccountRepository implements AccountRepository {

    private static final String COLUMNS = "id, external_ref, name, status, credit_balance, created_at";

    private final JdbcClient jdbc;

    public JdbcAccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Account> findById(String id) {
        return selectById(id, "");
    }

    @Override
    public Optional<Account> lockById(String id) {
        return selectById(id, " FOR UPDATE");
    }

    private Optional<Account> selectById(String id, String lockClause) {
        String sql = "SELECT " + COLUMNS + " FROM accounts WHERE id = :id" + lockClause;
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
                JdbcRepositorySupport.decimal(account.creditBalance()),
                JdbcRepositorySupport.toUtc(account.createdAt())
        );
    }

    @Override
    public void updateStatus(String id, AccountStatus status) {
        JdbcRepositorySupport.execute(jdbc, "UPDATE accounts SET status = :status WHERE id = :id",
                JdbcRepositorySupport.params("status", status.name(), "id", id));
    }

    @Override
    public void updateCreditBalance(String id, Money creditBalance) {
        JdbcRepositorySupport.execute(jdbc, "UPDATE accounts SET credit_balance = :balance WHERE id = :id",
                JdbcRepositorySupport.params("balance", JdbcRepositorySupport.decimal(creditBalance), "id", id));
    }

    private static Account mapAccount(ResultSet rs) throws SQLException {
        return new Account(
                rs.getString("id"),
                rs.getString("external_ref"),
                rs.getString("name"),
                AccountStatus.valueOf(rs.getString("status")),
                JdbcRepositorySupport.readMoney(rs, "credit_balance"),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
