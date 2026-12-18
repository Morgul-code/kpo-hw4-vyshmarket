package ru.hse.vyshmarket.payments.inbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import ru.hse.vyshmarket.payments.account.AccountRepository;
import ru.hse.vyshmarket.payments.outbox.PaymentResultOutbox;
import ru.hse.vyshmarket.payments.outbox.PaymentResultPublisher;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "vyshmarket.scheduling.enabled=false"
})
class PaymentProcessingTest {
    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    private static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine")
            .withAdminUser("payments-test")
            .withAdminPassword("payments-test");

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
    private AccountRepository accounts;

    @Autowired
    private PaymentInbox inbox;

    @Autowired
    private PaymentProcessor processor;

    @Autowired
    private PaymentResultOutbox outbox;

    @Autowired
    private PaymentResultPublisher publisher;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private AmqpAdmin admin;

    @Autowired
    private RabbitListenerEndpointRegistry listeners;

    @Autowired
    private RabbitTemplate rabbit;

    @Autowired
    private JsonMapper json;

    @Test
    void retriesAnInboxWriteAndDebitsOnlyOnceAcrossDuplicateDeliveries() {
        var exchange = new DirectExchange(PaymentRoutes.EXCHANGE);
        var queue = new Queue(PaymentRoutes.REQUEST_QUEUE);
        admin.declareExchange(exchange);
        admin.declareQueue(queue);
        admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with(PaymentRoutes.REQUEST_KEY));
        listeners.getListenerContainers().forEach(listener -> listener.start());

        UUID userId = fundedAccount(1000);
        PaymentRequested request = request(userId, 300);
        jdbc.sql("CREATE SEQUENCE test_inbox_attempts").update();
        jdbc.sql("""
                ALTER TABLE payment_inbox ADD CONSTRAINT test_fail_first_delivery
                CHECK (event_id <> '%s' OR nextval('test_inbox_attempts') > 1) NOT VALID
                """.formatted(request.eventId())).update();
        try {
            publish(request);
            awaitInbox(request);
            assertThat(jdbc.sql("SELECT last_value FROM test_inbox_attempts").query(Long.class).single())
                    .isGreaterThanOrEqualTo(2);
        } finally {
            jdbc.sql("ALTER TABLE payment_inbox DROP CONSTRAINT test_fail_first_delivery").update();
            jdbc.sql("DROP SEQUENCE test_inbox_attempts").update();
        }

        assertThat(balance(userId)).isEqualTo(1000);
        assertThat(processor.processNext()).isTrue();
        PaymentResult originalResult = resultFor(request.orderId()).orElseThrow();
        assertThat(originalResult.outcome()).isEqualTo(PaymentResult.Outcome.SUCCEEDED);

        publish(request);
        publish(new PaymentRequested(UUID.randomUUID(), request.orderId(), userId, request.amount()));
        // The listener processes this later message after both duplicates.
        PaymentRequested nextRequest = request(UUID.randomUUID(), 100);
        publish(nextRequest);
        awaitInbox(nextRequest);

        assertThat(processor.processNext()).isTrue();
        assertThat(processor.processNext()).isFalse();
        assertThat(balance(userId)).isEqualTo(700);
        assertThat(resultFor(request.orderId())).contains(originalResult);
        assertThat(jdbc.sql("SELECT event_id FROM payment_inbox WHERE order_id = :orderId")
                .param("orderId", request.orderId()).query(UUID.class).list()).containsExactly(request.eventId());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void declinesWhenTheAccountIsMissingOrItsBalanceIsTooLow(boolean accountExists) {
        UUID userId = accountExists ? fundedAccount(100) : UUID.randomUUID();
        var initialAccount = accounts.find(userId);
        PaymentRequested request = request(userId, 200);
        inbox.store(request);

        assertThat(processor.processNext()).isTrue();

        assertThat(resultFor(request.orderId()).orElseThrow().outcome()).isEqualTo(PaymentResult.Outcome.DECLINED);
        assertThat(accounts.find(userId)).isEqualTo(initialAccount);
        assertThat(processor.processNext()).isFalse();
    }

    @Test
    void keepsTheBalanceCorrectDuringConcurrentPaymentsAndTopUp() throws Exception {
        UUID userId = fundedAccount(1000);
        PaymentRequested first = request(userId, 1000);
        PaymentRequested second = request(userId, 1000);
        inbox.store(first);
        inbox.store(second);

        CountDownLatch start = new CountDownLatch(1);
        Callable<Boolean> pay = () -> {
            start.await();
            return processor.processNext();
        };
        try (var workers = Executors.newFixedThreadPool(3)) {
            var firstPayment = workers.submit(pay);
            var secondPayment = workers.submit(pay);
            var topUp = workers.submit(() -> {
                start.await();
                return accounts.topUp(userId, 500);
            });
            start.countDown();
            assertThat(firstPayment.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(secondPayment.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(topUp.get(10, TimeUnit.SECONDS)).isPresent();
        }

        assertThat(balance(userId)).isEqualTo(500);
        assertThat(List.of(resultFor(first.orderId()).orElseThrow().outcome(),
                resultFor(second.orderId()).orElseThrow().outcome()))
                .containsExactlyInAnyOrder(PaymentResult.Outcome.SUCCEEDED, PaymentResult.Outcome.DECLINED);
    }

    @Test
    void rollsBackTheDebitAndKeepsTheRequestPendingIfTheOutboxInsertFails() {
        UUID userId = fundedAccount(1000);
        PaymentRequested request = request(userId, 300);
        inbox.store(request);
        jdbc.sql("""
                ALTER TABLE payment_result_outbox ADD CONSTRAINT test_reject_one_result
                CHECK (order_id <> '%s')
                """.formatted(request.orderId())).update();
        try {
            assertThatThrownBy(processor::processNext).isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("test_reject_one_result");
            assertThat(balance(userId)).isEqualTo(1000);
            assertThat(resultFor(request.orderId())).isEmpty();
            assertThat(jdbc.sql("SELECT processed_at IS NULL FROM payment_inbox WHERE event_id = :eventId")
                    .param("eventId", request.eventId()).query(Boolean.class).single()).isTrue();
        } finally {
            jdbc.sql("ALTER TABLE payment_result_outbox DROP CONSTRAINT test_reject_one_result").update();
        }

        assertThat(processor.processNext()).isTrue();
        assertThat(balance(userId)).isEqualTo(700);
        assertThat(resultFor(request.orderId()).orElseThrow().outcome()).isEqualTo(PaymentResult.Outcome.SUCCEEDED);
    }

    @Test
    void retainsUnroutableResultsAndPublishesThemAfterTheBindingExists() {
        var exchange = new DirectExchange(PaymentRoutes.EXCHANGE);
        var queue = new Queue(PaymentRoutes.RESULT_QUEUE);
        admin.declareExchange(exchange);
        admin.declareQueue(queue);

        PaymentRequested request = request(UUID.randomUUID(), 100);
        inbox.store(request);
        assertThat(processor.processNext()).isTrue();
        PaymentResult result = resultFor(request.orderId()).orElseThrow();
        List<PaymentResult> pending = outbox.pending(20);
        assertThat(pending).contains(result);

        publisher.publishPending();

        assertThat(outbox.pending(20)).containsExactlyElementsOf(pending);
        assertThat(rabbit.receive(queue.getName())).isNull();

        admin.declareBinding(BindingBuilder.bind(queue).to(exchange).with(PaymentRoutes.RESULT_KEY));
        publisher.publishPending();

        assertThat(outbox.pending(20)).isEmpty();
        assertThat(resultFor(request.orderId())).contains(result);
        for (PaymentResult expected : pending) {
            Message message = rabbit.receive(queue.getName());
            assertThat(message).isNotNull();
            assertThat(message.getMessageProperties().getMessageId()).isEqualTo(expected.eventId().toString());
            assertThat(message.getMessageProperties().getReceivedDeliveryMode()).isEqualTo(MessageDeliveryMode.PERSISTENT);
            assertThat(json.readValue(message.getBody(), PaymentResult.class)).isEqualTo(expected);
        }

        publisher.publishPending();
        assertThat(rabbit.receive(queue.getName())).isNull();
    }

    private void publish(PaymentRequested request) {
        rabbit.send(PaymentRoutes.EXCHANGE, PaymentRoutes.REQUEST_KEY,
                MessageBuilder.withBody(json.writeValueAsBytes(request))
                        .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                        .build());
    }

    private void awaitInbox(PaymentRequested request) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbc.sql("SELECT event_id, order_id, user_id, amount FROM payment_inbox WHERE event_id = :id")
                        .param("id", request.eventId()).query(PaymentRequested.class).optional()).contains(request));
    }

    private PaymentRequested request(UUID userId, long amount) {
        return new PaymentRequested(UUID.randomUUID(), UUID.randomUUID(), userId, amount);
    }

    private UUID fundedAccount(long amount) {
        UUID userId = UUID.randomUUID();
        accounts.create(userId);
        accounts.topUp(userId, amount);
        return userId;
    }

    private long balance(UUID userId) {
        return accounts.find(userId).orElseThrow().balance();
    }

    private Optional<PaymentResult> resultFor(UUID orderId) {
        return jdbc.sql("SELECT event_id, order_id, user_id, outcome FROM payment_result_outbox WHERE order_id = :id")
                .param("id", orderId)
                .query(PaymentResult.class)
                .optional();
    }
}
