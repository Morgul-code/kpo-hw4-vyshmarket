package ru.hse.vyshmarket.orders.outbox;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentRequestPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(PaymentRequestPublisher.class);
    private static final int BATCH_SIZE = 20;
    private static final int CONFIRM_TIMEOUT_SECONDS = 5;

    private final PaymentRequestOutbox outbox;
    private final RabbitTemplate rabbit;
    private final JsonMapper json;

    public PaymentRequestPublisher(PaymentRequestOutbox outbox, RabbitTemplate rabbit, JsonMapper json) {
        this.outbox = outbox;
        this.rabbit = rabbit;
        this.json = json;
    }

    @Scheduled(fixedDelayString = "${vyshmarket.outbox.poll-interval:1s}")
    public void publishPending() {
        for (PaymentRequested request : outbox.pending(BATCH_SIZE)) {
            try {
                publishConfirmed(request);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } catch (AmqpException | ExecutionException | TimeoutException exception) {
                LOG.warn("Payment request {} remains pending: {}", request.eventId(), exception.toString());
                return;
            }
            // A retry after a crash here sends the same eventId.
            outbox.markPublished(request.eventId());
        }
    }

    private void publishConfirmed(PaymentRequested request)
            throws InterruptedException, ExecutionException, TimeoutException {
        Message message = MessageBuilder.withBody(json.writeValueAsBytes(request))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setMessageId(request.eventId().toString())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        CorrelationData correlation = new CorrelationData();
        rabbit.send(PaymentRoutes.EXCHANGE, PaymentRoutes.REQUEST_KEY, message, correlation);

        CorrelationData.Confirm confirm = correlation.getFuture().get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        if (!confirm.ack()) {
            throw new AmqpException("RabbitMQ rejected the publish: " + confirm.reason());
        }
        if (correlation.getReturned() != null) {
            throw new AmqpException("RabbitMQ could not route the payment request");
        }
    }
}
