package ru.hse.vyshmarket.orders.order;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {
    private final JdbcClient jdbc;

    public OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Order create(UUID id, UUID userId, long amount, String description) {
        return jdbc.sql("""
                INSERT INTO orders (id, user_id, amount, description)
                VALUES (:id, :userId, :amount, :description)
                RETURNING id, user_id, amount, description, status, created_at
                """)
                .param("id", id)
                .param("userId", userId)
                .param("amount", amount)
                .param("description", description)
                .query(Order.class)
                .single();
    }

    boolean finalizePayment(UUID orderId, UUID userId, OrderStatus finalStatus) {
        return jdbc.sql("""
                UPDATE orders
                SET status = :finalStatus
                WHERE id = :orderId AND user_id = :userId AND status = 'NEW'
                """)
                .param("finalStatus", finalStatus.name())
                .param("orderId", orderId)
                .param("userId", userId)
                .update() == 1;
    }

    public List<Order> listForUser(UUID userId) {
        return jdbc.sql("""
                SELECT id, user_id, amount, description, status, created_at
                FROM orders
                WHERE user_id = :userId
                ORDER BY created_at DESC, id DESC
                """)
                .param("userId", userId)
                .query(Order.class)
                .list();
    }

    public Optional<Order> findForUser(UUID orderId, UUID userId) {
        return jdbc.sql("""
                SELECT id, user_id, amount, description, status, created_at
                FROM orders
                WHERE id = :orderId AND user_id = :userId
                """)
                .param("orderId", orderId)
                .param("userId", userId)
                .query(Order.class)
                .optional();
    }
}
