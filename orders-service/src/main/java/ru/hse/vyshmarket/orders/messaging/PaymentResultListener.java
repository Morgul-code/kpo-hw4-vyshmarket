package ru.hse.vyshmarket.orders.messaging;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import ru.hse.vyshmarket.orders.order.OrderService;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentResultListener {
    private final OrderService orders;
    private final JsonMapper json;

    public PaymentResultListener(OrderService orders, JsonMapper json) {
        this.orders = orders;
        this.json = json;
    }

    @RabbitListener(queues = PaymentRoutes.RESULT_QUEUE)
    public void receive(Message message) {
        PaymentResult result;
        try {
            result = json.readValue(message.getBody(), PaymentResult.class);
        } catch (JacksonException exception) {
            throw new AmqpRejectAndDontRequeueException("Invalid payment result", exception);
        }
        if (result == null) {
            throw new AmqpRejectAndDontRequeueException("Payment result is missing");
        }

        // AUTO acknowledgement follows the commit of applyPaymentResult().
        orders.applyPaymentResult(result);
    }
}
