package ru.hse.vyshmarket.orders.outbox;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import ru.hse.vyshmarket.messaging.ConfirmedRabbitPublisher;

@Component
public class PaymentRequestPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(PaymentRequestPublisher.class);
    private static final int BATCH_SIZE = 20;

    private final PaymentRequestOutbox outbox;
    private final ConfirmedRabbitPublisher rabbit;

    public PaymentRequestPublisher(PaymentRequestOutbox outbox, ConfirmedRabbitPublisher rabbit) {
        this.outbox = outbox;
        this.rabbit = rabbit;
    }

    @Scheduled(fixedDelayString = "${vyshmarket.outbox.poll-interval:1s}")
    public void publishPending() {
        for (PaymentRequested request : outbox.pending(BATCH_SIZE)) {
            try {
                rabbit.publish(PaymentRoutes.EXCHANGE, PaymentRoutes.REQUEST_KEY, request.eventId(), request);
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
}
