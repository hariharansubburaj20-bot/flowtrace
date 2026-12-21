package io.flowtrace.demo;

import jakarta.annotation.PostConstruct;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class LedgerRepository {

    private final JdbcTemplate jdbcTemplate;

    public LedgerRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void initSchema() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS accounts (
                    account_id VARCHAR(64) PRIMARY KEY,
                    customer_email VARCHAR(180) NOT NULL,
                    balance_cents BIGINT NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS ledger_entries (
                    entry_id VARCHAR(64) PRIMARY KEY,
                    account_id VARCHAR(64) NOT NULL,
                    transaction_id VARCHAR(64) NOT NULL,
                    amount_cents BIGINT NOT NULL,
                    status VARCHAR(32) NOT NULL,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """);
        jdbcTemplate.update("""
                MERGE INTO accounts (account_id, customer_email, balance_cents)
                KEY (account_id)
                VALUES ('acct-merchant-001', 'treasury@fintech-sandbox.local', 50000000)
                """);
        jdbcTemplate.update("""
                MERGE INTO accounts (account_id, customer_email, balance_cents)
                KEY (account_id)
                VALUES ('acct-buyer-042', 'buyer@fintech-sandbox.local', 15000000)
                """);
    }

    public Long findBalance(String accountId) {
        return jdbcTemplate.queryForObject(
                "SELECT balance_cents FROM accounts WHERE account_id = ?",
                Long.class,
                accountId
        );
    }

    public void debitAndRecordEntry(String accountId, String transactionId, long amountCents, String status) {
        jdbcTemplate.update(
                "UPDATE accounts SET balance_cents = balance_cents - ? WHERE account_id = ?",
                amountCents,
                accountId
        );
        jdbcTemplate.update(
                "INSERT INTO ledger_entries (entry_id, account_id, transaction_id, amount_cents, status) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(),
                accountId,
                transactionId,
                amountCents,
                status
        );
    }

    public void markSettled(String transactionId) {
        jdbcTemplate.update(
                "UPDATE ledger_entries SET status = ? WHERE transaction_id = ?",
                "SETTLED",
                transactionId
        );
    }
}
