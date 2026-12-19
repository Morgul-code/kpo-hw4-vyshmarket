package ru.hse.vyshmarket.orders.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "vyshmarket.outbox.scheduling.enabled=false"
})
class OrderApiTest {
    @Container
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private OrderService orders;

    @Test
    void createsNewOrderAndQueuesOnePaymentRequest() {
        UUID userId = UUID.randomUUID();

        var response = postOrder(userId, """
                {"amount": 1250, "description": "Test order"}
                """).retrieve().toEntity(Order.class);

        Order order = response.getBody();
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(order).isNotNull();
        assertThat(response.getHeaders().getLocation()).isEqualTo(URI.create("/api/orders/" + order.id()));
        assertThat(order.userId()).isEqualTo(userId);
        assertThat(order.status()).isEqualTo(OrderStatus.NEW);
        assertThat(order.amount()).isEqualTo(1250);
        assertThat(order.description()).isEqualTo("Test order");
        assertThat(order.createdAt()).isNotNull();

        var paymentRequest = jdbc.sql("""
                SELECT p.event_id, p.user_id, p.amount, p.published_at
                FROM payment_request_outbox p
                JOIN orders o ON o.id = p.order_id
                WHERE o.id = :orderId AND o.status = 'NEW'
                """)
                .param("orderId", order.id())
                .query().singleRow();
        assertThat(paymentRequest.get("event_id")).isInstanceOf(UUID.class);
        assertThat(paymentRequest).containsEntry("user_id", userId).containsEntry("amount", 1250L);
        assertThat(paymentRequest.get("published_at")).isNull();
    }

    @Test
    void listsOnlyTheUsersOrdersWithNewestFirst() {
        UUID userId = UUID.randomUUID();
        Order newest = orders.create(userId, 1250, "Newest order");
        Order oldest = orders.create(userId, 900, "Oldest order");
        orders.create(UUID.randomUUID(), 100, "Another user's order");
        jdbc.sql("UPDATE orders SET created_at = :createdAt WHERE id = :orderId")
                .param("createdAt", newest.createdAt().minusDays(1))
                .param("orderId", oldest.id())
                .update();

        var response = listOrders(userId).retrieve().toEntity(Order[].class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).extracting(Order::id).containsExactly(newest.id(), oldest.id());
    }

    @Test
    void listsNoOrdersForAUserWithoutOrders() {
        var response = listOrders(UUID.randomUUID()).retrieve().toEntity(Order[].class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"SUCCEEDED, FINISHED, DECLINED", "DECLINED, CANCELLED, SUCCEEDED"})
    void ownerReadsTheFirstFinalStatus(
            PaymentResult.Outcome outcome, OrderStatus expectedStatus, PaymentResult.Outcome conflictingOutcome
    ) {
        UUID userId = UUID.randomUUID();
        Order order = orders.create(userId, 1250, "Test order");
        PaymentResult result = paymentResult(order, outcome);

        assertThat(orders.applyPaymentResult(result)).isTrue();
        assertThat(orders.applyPaymentResult(result)).isFalse();
        assertThat(orders.applyPaymentResult(paymentResult(order, conflictingOutcome))).isFalse();

        var response = getOrder(userId, order.id()).retrieve().toEntity(Order.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody())
                .isEqualTo(new Order(order.id(), userId, 1250, "Test order", expectedStatus, order.createdAt()));
    }

    @Test
    void ignoresResultsForAnUnknownOrderOrTheWrongUser() {
        UUID userId = UUID.randomUUID();
        Order order = orders.create(userId, 1250, "Test order");
        PaymentResult unknownOrder = new PaymentResult(
                UUID.randomUUID(), UUID.randomUUID(), userId, PaymentResult.Outcome.SUCCEEDED);
        PaymentResult wrongUser = new PaymentResult(
                UUID.randomUUID(), order.id(), UUID.randomUUID(), PaymentResult.Outcome.SUCCEEDED);

        assertThat(orders.applyPaymentResult(unknownOrder)).isFalse();
        assertThat(orders.applyPaymentResult(wrongUser)).isFalse();
        assertThat(orders.findForUser(order.id(), userId).orElseThrow().status()).isEqualTo(OrderStatus.NEW);
    }

    @Test
    void onlyOneConcurrentResultCanFinalizeTheOrder() throws Exception {
        UUID userId = UUID.randomUUID();
        Order order = orders.create(userId, 1250, "Test order");
        PaymentResult success = paymentResult(order, PaymentResult.Outcome.SUCCEEDED);
        PaymentResult decline = paymentResult(order, PaymentResult.Outcome.DECLINED);
        CountDownLatch start = new CountDownLatch(1);

        try (var workers = Executors.newFixedThreadPool(2)) {
            var successfulPayment = workers.submit(() -> {
                start.await();
                return orders.applyPaymentResult(success);
            });
            var declinedPayment = workers.submit(() -> {
                start.await();
                return orders.applyPaymentResult(decline);
            });
            start.countDown();

            boolean finished = successfulPayment.get(10, TimeUnit.SECONDS);
            boolean cancelled = declinedPayment.get(10, TimeUnit.SECONDS);
            assertThat(finished).isNotEqualTo(cancelled);
            assertThat(orders.findForUser(order.id(), userId).orElseThrow().status())
                    .isEqualTo(finished ? OrderStatus.FINISHED : OrderStatus.CANCELLED);
        }
    }

    @Test
    void hidesMissingAndOtherUsersOrders() {
        Order anotherUsersOrder = orders.create(UUID.randomUUID(), 1250, "Test order");
        UUID userId = UUID.randomUUID();

        var foreignOrderStatus = getOrder(userId, anotherUsersOrder.id())
                .exchange((request, response) -> response.getStatusCode());
        var missingOrderStatus = getOrder(userId, UUID.randomUUID())
                .exchange((request, response) -> response.getStatusCode());

        assertThat(foreignOrderStatus).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(missingOrderStatus).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void rollsBackOrderWhenTheOutboxInsertFails() {
        UUID userId = UUID.randomUUID();
        jdbc.sql("""
                ALTER TABLE payment_request_outbox
                ADD CONSTRAINT test_reject_payment_request CHECK (user_id <> '%s')
                """.formatted(userId)).update();

        try {
            assertThatThrownBy(() -> orders.create(userId, 1250, "Rejected payment request"))
                    .isInstanceOf(DataIntegrityViolationException.class)
                    .hasMessageContaining("test_reject_payment_request");

            long ordersForUser = jdbc.sql("SELECT count(*) FROM orders WHERE user_id = :userId")
                    .param("userId", userId)
                    .query(Long.class)
                    .single();
            assertThat(ordersForUser).isZero();
        } finally {
            jdbc.sql("ALTER TABLE payment_request_outbox DROP CONSTRAINT test_reject_payment_request").update();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"amount\":0,\"description\":\"Test order\"}",
            "{\"amount\":1.5,\"description\":\"Test order\"}",
            "{\"amount\":\"10\",\"description\":\"Test order\"}",
            "{\"amount\":100,\"description\":\" \"}",
            "{\"amount\":100,\"description\":\"test\\u0000order\"}"
    })
    void rejectsInvalidOrder(String body) {
        var status = postOrder(UUID.randomUUID(), body)
                .exchange((request, response) -> response.getStatusCode());

        assertThat(status).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private PaymentResult paymentResult(Order order, PaymentResult.Outcome outcome) {
        return new PaymentResult(UUID.randomUUID(), order.id(), order.userId(), outcome);
    }

    private RestClient.RequestBodySpec postOrder(UUID userId, String json) {
        return client().post()
                .uri("/api/orders")
                .header("X-User-Id", userId.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(json);
    }

    private RestClient.RequestHeadersSpec<?> getOrder(UUID userId, UUID orderId) {
        return client().get()
                .uri("/api/orders/{orderId}", orderId)
                .header("X-User-Id", userId.toString());
    }

    private RestClient.RequestHeadersSpec<?> listOrders(UUID userId) {
        return client().get()
                .uri("/api/orders")
                .header("X-User-Id", userId.toString());
    }

    private RestClient client() {
        return RestClient.create("http://127.0.0.1:" + port);
    }
}
