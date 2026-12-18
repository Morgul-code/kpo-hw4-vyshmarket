package ru.hse.vyshmarket.contracts.payment;

public final class PaymentRoutes {
    public static final String EXCHANGE = "vyshmarket.payments";
    public static final String REQUEST_KEY = "payment.requested.v1";
    public static final String REQUEST_QUEUE = "vyshmarket.payments.requests.v1";
    public static final String RESULT_KEY = "payment.result.v1";
    public static final String RESULT_QUEUE = "vyshmarket.orders.payment-results.v1";

    private PaymentRoutes() {
    }
}
