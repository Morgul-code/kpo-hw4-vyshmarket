package ru.hse.vyshmarket.payments.outbox;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import ru.hse.vyshmarket.messaging.ConfirmedRabbitPublisher;

@Component
public class PaymentResultPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(PaymentResultPublisher.class);
    private static final int BATCH_SIZE = 20;

    private final PaymentResultOutbox outbox;
    private final ConfirmedRabbitPublisher rabbit;

    public PaymentResultPublisher(PaymentResultOutbox outbox, ConfirmedRabbitPublisher rabbit) {
        this.outbox = outbox;
        this.rabbit = rabbit;
    }

    @Scheduled(fixedDelayString = "${vyshmarket.outbox.poll-interval:1s}")
    public void publishPending() {
        for (PaymentResult result : outbox.pending(BATCH_SIZE)) {
            try {
                rabbit.publish(PaymentRoutes.EXCHANGE, PaymentRoutes.RESULT_KEY, result.eventId(), result);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return;
            } catch (AmqpException | ExecutionException | TimeoutException exception) {
                LOG.warn("Payment result {} remains pending: {}", result.eventId(), exception.toString());
                return;
            }
            outbox.markPublished(result.eventId());
        }
    }
}
