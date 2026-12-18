package ru.hse.vyshmarket.contracts.payment;

import java.util.Objects;
import java.util.UUID;

public record PaymentResult(UUID eventId, UUID orderId, UUID userId, Outcome outcome) {

    public PaymentResult {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(outcome, "outcome");
    }

    public enum Outcome {
        SUCCEEDED,
        DECLINED
    }
}
