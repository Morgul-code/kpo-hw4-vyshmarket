package ru.hse.vyshmarket.payments.inbox;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;
import ru.hse.vyshmarket.payments.account.AccountRepository;
import ru.hse.vyshmarket.payments.outbox.PaymentResultOutbox;

@Service
public class PaymentProcessor {
    private final PaymentInbox inbox;
    private final AccountRepository accounts;
    private final PaymentResultOutbox results;

    public PaymentProcessor(PaymentInbox inbox, AccountRepository accounts, PaymentResultOutbox results) {
        this.inbox = inbox;
        this.accounts = accounts;
        this.results = results;
    }

    @Transactional
    public boolean processNext() {
        Optional<PaymentRequested> pending = inbox.lockNextPending();
        if (pending.isEmpty()) {
            return false;
        }

        PaymentRequested request = pending.get();
        boolean paid = accounts.tryDebit(request.userId(), request.amount());
        PaymentResult.Outcome outcome = paid ? PaymentResult.Outcome.SUCCEEDED : PaymentResult.Outcome.DECLINED;
        results.enqueue(new PaymentResult(UUID.randomUUID(), request.orderId(), request.userId(), outcome));
        inbox.markProcessed(request.eventId());
        return true;
    }
}
