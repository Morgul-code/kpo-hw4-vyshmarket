package ru.hse.vyshmarket.orders.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import ru.hse.vyshmarket.orders.order.Order;
import ru.hse.vyshmarket.orders.order.OrderService;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "vyshmarket.outbox.scheduling.enabled=false"
)
class PaymentRequestPublisherTest {
    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    private static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine")
            .withAdminUser("orders-test")
            .withAdminPassword("orders-test");

    @DynamicPropertySource
    static void serviceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", BROKER::getHost);
        registry.add("spring.rabbitmq.port", BROKER::getAmqpPort);
        registry.add("spring.rabbitmq.username", BROKER::getAdminUsername);
        registry.add("spring.rabbitmq.password", BROKER::getAdminPassword);
        registry.add("spring.rabbitmq.virtual-host", () -> "/");
    }

    @Autowired
    private OrderService orders;

    @Autowired
    private PaymentRequestPublisher publisher;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private AmqpAdmin admin;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private JsonMapper json;

    @Test
    void retainsUnroutableRequestAndPublishesSameEventAfterBindingExists() {
        DirectExchange exchange = new DirectExchange(PaymentRoutes.EXCHANGE);
        Queue requests = new Queue(PaymentRoutes.REQUEST_QUEUE);
        admin.declareExchange(exchange);
        admin.declareQueue(requests);

        Order order = orders.create(UUID.randomUUID(), 1250, "Test order");
        UUID eventId = jdbc.sql("SELECT event_id FROM payment_request_outbox WHERE order_id = :orderId")
                .param("orderId", order.id())
                .query(UUID.class)
                .single();

        publisher.publishPending();

        assertThat(isPublished(eventId)).isFalse();
        assertThat(rabbit.receive(requests.getName())).isNull();

        admin.declareBinding(BindingBuilder.bind(requests).to(exchange).with(PaymentRoutes.REQUEST_KEY));
        publisher.publishPending();

        assertThat(isPublished(eventId)).isTrue();
        Message received = rabbit.receive(requests.getName());
        assertThat(received).isNotNull();
        assertThat(received.getMessageProperties().getMessageId()).isEqualTo(eventId.toString());
        assertThat(received.getMessageProperties().getContentType()).isEqualTo(MessageProperties.CONTENT_TYPE_JSON);
        assertThat(received.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(json.readValue(received.getBody(), PaymentRequested.class))
                .isEqualTo(new PaymentRequested(eventId, order.id(), order.userId(), order.amount()));

        publisher.publishPending();
        assertThat(rabbit.receive(requests.getName())).isNull();
    }

    private boolean isPublished(UUID eventId) {
        return jdbc.sql("SELECT published_at IS NOT NULL FROM payment_request_outbox WHERE event_id = :eventId")
                .param("eventId", eventId)
                .query(Boolean.class)
                .single();
    }
}
