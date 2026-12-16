package ru.hse.vyshmarket.payments.account;

class BalanceLimitExceededException extends RuntimeException {

    BalanceLimitExceededException(Throwable cause) {
        super("Account balance would exceed its limit", cause);
    }
}
