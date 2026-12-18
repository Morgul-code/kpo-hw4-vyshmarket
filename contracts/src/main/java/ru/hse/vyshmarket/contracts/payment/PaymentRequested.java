package ru.hse.vyshmarket.contracts.payment;

import java.util.Objects;
import java.util.UUID;

public record PaymentRequested(UUID eventId, UUID orderId, UUID userId, long amount) {

    public PaymentRequested {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(userId, "userId");
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
    }
}
