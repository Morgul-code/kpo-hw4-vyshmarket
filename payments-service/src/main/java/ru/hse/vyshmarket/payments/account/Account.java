package ru.hse.vyshmarket.payments.account;

import java.util.UUID;

public record Account(UUID userId, long balance) {
}
