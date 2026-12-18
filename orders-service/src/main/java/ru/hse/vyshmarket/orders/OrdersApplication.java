package ru.hse.vyshmarket.orders;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;
import ru.hse.vyshmarket.messaging.ConfirmedRabbitPublisher;

@SpringBootApplication
@Import(ConfirmedRabbitPublisher.class)
public class OrdersApplication {

    public static void main(String[] args) {
        SpringApplication.run(OrdersApplication.class, args);
    }
}
