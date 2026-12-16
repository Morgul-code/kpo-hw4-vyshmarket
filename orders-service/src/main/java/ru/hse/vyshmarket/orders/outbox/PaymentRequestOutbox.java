package ru.hse.vyshmarket.orders.outbox;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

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
}
