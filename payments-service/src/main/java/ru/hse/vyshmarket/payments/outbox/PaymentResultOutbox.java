package ru.hse.vyshmarket.payments.outbox;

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
}
