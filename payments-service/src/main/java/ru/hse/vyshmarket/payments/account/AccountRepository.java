package ru.hse.vyshmarket.payments.account;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AccountRepository {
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
}
