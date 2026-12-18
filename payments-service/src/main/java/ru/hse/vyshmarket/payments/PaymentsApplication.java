package ru.hse.vyshmarket.payments;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import ru.hse.vyshmarket.messaging.ConfirmedRabbitPublisher;

@SpringBootApplication
@Import(ConfirmedRabbitPublisher.class)
public class PaymentsApplication {

    public static void main(String[] args) {
        SpringApplication.run(PaymentsApplication.class, args);
    }
}
