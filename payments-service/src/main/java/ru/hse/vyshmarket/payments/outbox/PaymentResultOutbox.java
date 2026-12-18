package ru.hse.vyshmarket.payments.outbox;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;

@Repository
public class PaymentResultOutbox {
    private final JdbcClient jdbc;

    public PaymentResultOutbox(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void enqueue(PaymentResult result) {
        jdbc.sql("""
                INSERT INTO payment_result_outbox (event_id, order_id, user_id, outcome)
                VALUES (:eventId, :orderId, :userId, :outcome)
                """)
                .param("eventId", result.eventId())
                .param("orderId", result.orderId())
                .param("userId", result.userId())
                .param("outcome", result.outcome().name())
                .update();
    }

    public List<PaymentResult> pending(int limit) {
        return jdbc.sql("""
                SELECT event_id, order_id, user_id, outcome
                FROM payment_result_outbox
                WHERE published_at IS NULL
                ORDER BY created_at, event_id
                LIMIT :limit
                """)
                .param("limit", limit)
                .query(PaymentResult.class)
                .list();
    }

    public void markPublished(UUID eventId) {
        jdbc.sql("""
                UPDATE payment_result_outbox
                SET published_at = CURRENT_TIMESTAMP
                WHERE event_id = :eventId AND published_at IS NULL
                """)
                .param("eventId", eventId)
                .update();
    }
}
