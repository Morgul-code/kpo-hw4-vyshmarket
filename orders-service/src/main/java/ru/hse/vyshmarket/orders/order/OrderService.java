package ru.hse.vyshmarket.orders.order;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;
import ru.hse.vyshmarket.orders.outbox.PaymentRequestOutbox;

@Service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentRequestOutbox paymentRequests;

    public OrderService(OrderRepository orders, PaymentRequestOutbox paymentRequests) {
        this.orders = orders;
        this.paymentRequests = paymentRequests;
    }

    @Transactional
    public Order create(UUID userId, long amount, String description) {
        Order order = orders.create(UUID.randomUUID(), userId, amount, description);
        paymentRequests.enqueue(order.id(), order.userId(), order.amount());
        return order;
    }

    @Transactional
    public boolean applyPaymentResult(PaymentResult result) {
        OrderStatus finalStatus = switch (result.outcome()) {
            case SUCCEEDED -> OrderStatus.FINISHED;
            case DECLINED -> OrderStatus.CANCELLED;
        };
        return orders.finalizePayment(result.orderId(), result.userId(), finalStatus);
    }

    public List<Order> listForUser(UUID userId) {
        return orders.listForUser(userId);
    }

    public Optional<Order> findForUser(UUID orderId, UUID userId) {
        return orders.findForUser(orderId, userId);
    }
}
