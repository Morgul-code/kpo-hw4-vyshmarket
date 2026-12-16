package ru.hse.vyshmarket.orders.order;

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
}
