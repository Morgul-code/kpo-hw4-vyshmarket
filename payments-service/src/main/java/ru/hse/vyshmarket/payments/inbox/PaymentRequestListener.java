package ru.hse.vyshmarket.payments.inbox;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentRequestListener {
    private final PaymentInbox inbox;
    private final JsonMapper json;

    public PaymentRequestListener(PaymentInbox inbox, JsonMapper json) {
        this.inbox = inbox;
        this.json = json;
    }

    @RabbitListener(queues = PaymentRoutes.REQUEST_QUEUE)
    public void receive(Message message) {
        PaymentRequested request;
        try {
            request = json.readValue(message.getBody(), PaymentRequested.class);
        } catch (JacksonException exception) {
            throw new AmqpRejectAndDontRequeueException("Invalid payment request", exception);
        }
        if (request == null) {
            throw new AmqpRejectAndDontRequeueException("Payment request is missing");
        }

        // The listener's AUTO acknowledgement follows the commit of store().
        inbox.store(request);
    }
}
