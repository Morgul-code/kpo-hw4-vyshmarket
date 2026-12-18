package ru.hse.vyshmarket.payments.inbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "vyshmarket.inbox.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class PaymentInboxWorker {
    private static final int BATCH_SIZE = 20;

    private final PaymentProcessor processor;

    public PaymentInboxWorker(PaymentProcessor processor) {
        this.processor = processor;
    }

    @Scheduled(fixedDelayString = "${vyshmarket.inbox.poll-interval:1s}")
    public void processPending() {
        for (int i = 0; i < BATCH_SIZE; i++) {
            if (!processor.processNext()) {
                return;
            }
        }
    }
}
