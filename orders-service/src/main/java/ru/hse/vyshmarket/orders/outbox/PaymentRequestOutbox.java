package ru.hse.vyshmarket.orders.outbox;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;

@Repository
public class PaymentRequestOutbox {
    private final JdbcClient jdbc;

    public PaymentRequestOutbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(UUID orderId, UUID userId, long amount) {
        jdbc.sql("""
                INSERT INTO payment_request_outbox (event_id, order_id, user_id, amount)
                VALUES (:eventId, :orderId, :userId, :amount)
                """)
                .param("eventId", UUID.randomUUID())
                .param("orderId", orderId)
                .param("userId", userId)
                .param("amount", amount)
                .update();
    }

    public List<PaymentRequested> pending(int limit) {
        return jdbc.sql("""
                SELECT event_id, order_id, user_id, amount
                FROM payment_request_outbox
                WHERE published_at IS NULL
                ORDER BY created_at, event_id
                LIMIT :limit
                """)
                .param("limit", limit)
                .query(PaymentRequested.class)
                .list();
    }

    public void markPublished(UUID eventId) {
        jdbc.sql("""
                UPDATE payment_request_outbox
                SET published_at = CURRENT_TIMESTAMP
                WHERE event_id = :eventId AND published_at IS NULL
                """)
                .param("eventId", eventId)
                .update();
    }
}
