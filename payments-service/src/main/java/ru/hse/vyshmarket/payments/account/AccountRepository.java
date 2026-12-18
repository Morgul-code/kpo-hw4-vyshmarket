package ru.hse.vyshmarket.payments.account;

import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {
    private static final String NUMERIC_VALUE_OUT_OF_RANGE = "22003";

    private final JdbcClient jdbc;

    public AccountRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Account> create(UUID userId) {
        return jdbc.sql("""
                INSERT INTO accounts (user_id)
                VALUES (:userId)
                ON CONFLICT (user_id) DO NOTHING
                RETURNING user_id, balance
                """)
                .param("userId", userId)
                .query(Account.class)
                .optional();
    }

    public Optional<Account> find(UUID userId) {
        return jdbc.sql("""
                SELECT user_id, balance
                FROM accounts
                WHERE user_id = :userId
                """)
                .param("userId", userId)
                .query(Account.class)
                .optional();
    }

    public Optional<Account> topUp(UUID userId, long amount) {
        try {
            return jdbc.sql("""
                    UPDATE accounts
                    SET balance = balance + :amount
                    WHERE user_id = :userId
                    RETURNING user_id, balance
                    """)
                    .param("userId", userId)
                    .param("amount", amount)
                    .query(Account.class)
                    .optional();
        } catch (DataIntegrityViolationException exception) {
            if (exception.getMostSpecificCause() instanceof SQLException cause
                    && NUMERIC_VALUE_OUT_OF_RANGE.equals(cause.getSQLState())) {
                throw new BalanceLimitExceededException(exception);
            }
            throw exception;
        }
    }

    public boolean tryDebit(UUID userId, long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
        return jdbc.sql("""
                UPDATE accounts
                SET balance = balance - :amount
                WHERE user_id = :userId AND balance >= :amount
                """)
                .param("userId", userId)
                .param("amount", amount)
                .update() == 1;
    }
}
