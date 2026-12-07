package com.example.billing.adapter.persistence;

import com.example.billing.application.CreditEntryRepository;
import com.example.billing.domain.CreditEntry;
import com.example.billing.domain.CreditEntryType;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for the credit journal of organizations.
 */
public class JdbcCreditEntryRepository extends JdbcKeyedJournalRepository<CreditEntry> implements CreditEntryRepository {

    private static final String COLUMNS = "id, account_id, entry_type, amount, balance_after, reference_id, reason, "
            + "idempotency_key, created_at";

    public JdbcCreditEntryRepository(JdbcClient jdbc) {
        super(jdbc, "credit_entries", COLUMNS, "account_id");
    }

    @Override
    Object[] values(CreditEntry entry) {
        return new Object[] {
            entry.id(),
            entry.accountId(),
            entry.type().name(),
            JdbcRepositorySupport.decimal(entry.amount()),
            JdbcRepositorySupport.decimal(entry.balanceAfter()),
            JdbcRepositorySupport.nullable(entry.referenceId()),
            entry.reason(),
            JdbcRepositorySupport.nullable(entry.idempotencyKey()),
            JdbcRepositorySupport.toUtc(entry.createdAt())
        };
    }

    @Override
    CreditEntry map(ResultSet rs) throws SQLException {
        return new CreditEntry(
                rs.getString("id"),
                rs.getString("account_id"),
                CreditEntryType.valueOf(rs.getString("entry_type")),
                JdbcRepositorySupport.readMoney(rs, "amount"),
                JdbcRepositorySupport.readMoney(rs, "balance_after"),
                JdbcRepositorySupport.readOptional(rs, "reference_id"),
                rs.getString("reason"),
                JdbcRepositorySupport.readOptional(rs, "idempotency_key"),
                JdbcRepositorySupport.readInstant(rs, "created_at")
        );
    }
}
