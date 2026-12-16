package ru.hse.vyshmarket.orders.order;

import java.time.OffsetDateTime;
import java.util.UUID;

public record Order(
        UUID id,
        UUID userId,
        long amount,
        String description,
        OrderStatus status,
        OffsetDateTime createdAt
) {
}
