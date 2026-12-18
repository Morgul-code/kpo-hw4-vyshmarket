package ru.hse.vyshmarket.payments.inbox;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;

@Repository
public class PaymentInbox {
    private final JdbcClient jdbc;

    public PaymentInbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void store(PaymentRequested request) {
        jdbc.sql("""
                INSERT INTO payment_inbox (event_id, order_id, user_id, amount)
                VALUES (:eventId, :orderId, :userId, :amount)
                ON CONFLICT DO NOTHING
                """)
                .param("eventId", request.eventId())
                .param("orderId", request.orderId())
                .param("userId", request.userId())
                .param("amount", request.amount())
                .update();
    }

    Optional<PaymentRequested> lockNextPending() {
        return jdbc.sql("""
                SELECT event_id, order_id, user_id, amount
                FROM payment_inbox
                WHERE processed_at IS NULL
                ORDER BY received_at, event_id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
                """)
                .query(PaymentRequested.class)
                .optional();
    }

    void markProcessed(UUID eventId) {
        jdbc.sql("UPDATE payment_inbox SET processed_at = CURRENT_TIMESTAMP WHERE event_id = :eventId")
                .param("eventId", eventId)
                .update();
    }
}
