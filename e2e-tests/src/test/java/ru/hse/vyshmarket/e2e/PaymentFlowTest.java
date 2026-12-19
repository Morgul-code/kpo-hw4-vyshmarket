package ru.hse.vyshmarket.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitAllStrategy;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import ru.hse.vyshmarket.contracts.payment.PaymentRequested;
import ru.hse.vyshmarket.contracts.payment.PaymentResult;
import ru.hse.vyshmarket.contracts.payment.PaymentRoutes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers(parallel = true)
@Execution(ExecutionMode.SAME_THREAD)
class PaymentFlowTest {
    private static final String VHOST = "vyshmarket";
    private static final String RABBIT_USER = "e2e";
    private static final String PASSWORD = "e2e-password";
    private static final int HTTP_PORT = 8080;
    private static final String ACCOUNT_PATH = "/api/payments/account";
    private static final String ORDERS_PATH = "/api/orders";
    private static final Network NETWORK = Network.newNetwork();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Container
    private static final PostgreSQLContainer ORDERS_DB = database("orders");

    @Container
    private static final PostgreSQLContainer PAYMENTS_DB = database("payments");

    @Container
    private static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:4.2.9-management-alpine")
            .withAdminUser(RABBIT_USER)
            .withAdminPassword(PASSWORD)
            .withEnv("RABBITMQ_DEFAULT_VHOST", VHOST)
            .withNetwork(NETWORK)
            .withNetworkAliases("rabbitmq");

    @Container
    private static final GenericContainer<?> TOPOLOGY = new GenericContainer<>("curlimages/curl:8.20.0")
            .withNetwork(NETWORK)
            .dependsOn(BROKER)
            .withCopyFileToContainer(
                    MountableFile.forHostPath(System.getProperty("vyshmarket.rabbitmq.definitions")),
                    "/definitions.json")
            .withCommand("curl", "--fail-with-body", "--silent", "--show-error", "--retry", "3",
                    "--retry-connrefused", "--max-time", "10",
                    "--user", RABBIT_USER + ":" + PASSWORD,
                    "--header", "Content-Type: application/json", "--data-binary", "@/definitions.json",
                    "http://rabbitmq:15672/api/definitions/" + VHOST)
            .withStartupCheckStrategy(new OneShotStartupCheckStrategy().withTimeout(Duration.ofSeconds(40)));

    @Container
    private static final GenericContainer<?> ORDERS = application("orders", ORDERS_DB);

    @Container
    private static final GenericContainer<?> PAYMENTS = application("payments", PAYMENTS_DB);

    @Container
    private static final GenericContainer<?> GATEWAY = new GenericContainer<>(new ImageFromDockerfile().withDockerfile(
            Path.of(System.getProperty("vyshmarket.gateway.context"), "Dockerfile")))
            .withNetwork(NETWORK)
            .dependsOn(ORDERS, PAYMENTS)
            .withEnv("ORDERS_UPSTREAM", "orders-service:" + HTTP_PORT)
            .withEnv("PAYMENTS_UPSTREAM", "payments-service:" + HTTP_PORT)
            .withExposedPorts(HTTP_PORT)
            .waitingFor(new WaitAllStrategy()
                    .withStrategy(Wait.forHttp(ORDERS_PATH).forStatusCode(400)
                            .forResponsePredicate(body -> body.contains("X-User-Id")))
                    .withStrategy(Wait.forHttp(ACCOUNT_PATH).forStatusCode(400)
                            .forResponsePredicate(body -> body.contains("X-User-Id"))));

    @Test
    void routesTheOrderListForTheRequestedUser() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID orderId = createOrder(userId, 700);

        JsonNode orders = json(request("GET", ORDERS_PATH, userId, null), 200);
        assertThat(orders.size()).isEqualTo(1);
        assertThat(orders.get(0).get("id").asString()).isEqualTo(orderId.toString());
        assertThat(json(request("GET", ORDERS_PATH, UUID.randomUUID(), null), 200).size()).isZero();
        assertThat(request("GET", "/actuator/health", userId, null).statusCode()).isEqualTo(404);
    }

    @Test
    void finishesTheOrderAndDebitsTheAccount() throws Exception {
        UUID userId = fundedAccount(1000);

        UUID orderId = createOrder(userId, 700);
        awaitStatus(userId, orderId, "FINISHED");

        assertBalance(userId, 300);
    }

    @Test
    void cancelsTheOrderAndKeepsTheBalanceWhenFundsAreInsufficient() throws Exception {
        UUID userId = fundedAccount(200);

        UUID orderId = createOrder(userId, 700);
        awaitStatus(userId, orderId, "CANCELLED");

        assertBalance(userId, 200);
    }

    @Test
    void cancelsTheOrderWhenTheUserHasNoAccount() throws Exception {
        UUID userId = UUID.randomUUID();

        UUID orderId = createOrder(userId, 700);
        awaitStatus(userId, orderId, "CANCELLED");

        assertThat(request("GET", ACCOUNT_PATH, userId, null).statusCode()).isEqualTo(404);
    }

    @Test
    void redeliveredEventsDoNotDebitAgainOrChangeTheFinalStatus() throws Exception {
        UUID userId = fundedAccount(2000);
        UUID orderId = createOrder(userId, 600);
        awaitStatus(userId, orderId, "FINISHED");
        assertBalance(userId, 1400);

        UUID requestEventId = eventId(ORDERS_DB,
                "SELECT event_id FROM payment_request_outbox WHERE order_id = ?", orderId);
        UUID resultEventId = eventId(PAYMENTS_DB,
                "SELECT event_id FROM payment_result_outbox WHERE order_id = ?", orderId);
        publish(PaymentRoutes.REQUEST_KEY, requestEventId, new PaymentRequested(requestEventId, orderId, userId, 600));
        publish(PaymentRoutes.RESULT_KEY, resultEventId,
                new PaymentResult(resultEventId, orderId, userId, PaymentResult.Outcome.SUCCEEDED));
        UUID conflictingEventId = UUID.randomUUID();
        publish(PaymentRoutes.RESULT_KEY, conflictingEventId,
                new PaymentResult(conflictingEventId, orderId, userId, PaymentResult.Outcome.DECLINED));

        // This order passes through both queues after the replayed events.
        UUID laterOrderId = createOrder(userId, 300);
        awaitStatus(userId, laterOrderId, "FINISHED");

        assertStatus(userId, orderId, "FINISHED");
        assertBalance(userId, 1100);
    }

    @Test
    void finishesThePendingOrderWhenRabbitMqRestarts() throws Exception {
        UUID userId = fundedAccount(1000);
        UUID orderId;

        try {
            runRabbitCommand("stop_app");
            orderId = createOrder(userId, 700);
            await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(8)).untilAsserted(() -> {
                assertStatus(userId, orderId, "NEW");
                assertBalance(userId, 1000);
            });
        } finally {
            runRabbitCommand("start_app");
        }

        awaitStatus(userId, orderId, "FINISHED");
        assertBalance(userId, 300);
    }

    private static PostgreSQLContainer database(String name) {
        return new PostgreSQLContainer("postgres:17-alpine")
                .withDatabaseName(name)
                .withUsername(name)
                .withPassword(PASSWORD)
                .withNetwork(NETWORK)
                .withNetworkAliases(name + "-db");
    }

    private static GenericContainer<?> application(String name, PostgreSQLContainer database) {
        return new GenericContainer<>("eclipse-temurin:25-jre-noble")
                .withNetwork(NETWORK)
                .withNetworkAliases(name + "-service")
                .dependsOn(database, TOPOLOGY)
                .withEnv("SERVER_PORT", Integer.toString(HTTP_PORT))
                .withEnv("SPRING_DATASOURCE_URL", "jdbc:postgresql://" + name + "-db:5432/" + name)
                .withEnv("SPRING_DATASOURCE_USERNAME", database.getUsername())
                .withEnv("SPRING_DATASOURCE_PASSWORD", database.getPassword())
                .withEnv("SPRING_RABBITMQ_HOST", "rabbitmq")
                .withEnv("SPRING_RABBITMQ_USERNAME", RABBIT_USER)
                .withEnv("SPRING_RABBITMQ_PASSWORD", PASSWORD)
                .withEnv("SPRING_RABBITMQ_VIRTUAL_HOST", VHOST)
                .withCopyFileToContainer(MountableFile.forHostPath(System.getProperty("vyshmarket." + name + ".jar")),
                        "/application.jar")
                .withCommand("java", "-jar", "/application.jar")
                .withExposedPorts(HTTP_PORT)
                .waitingFor(Wait.forHttp("/actuator/health").forStatusCode(200));
    }

    private UUID fundedAccount(long amount) throws IOException, InterruptedException {
        UUID userId = UUID.randomUUID();
        JsonNode account = json(request("POST", ACCOUNT_PATH, userId, null), 201);
        assertThat(account.get("userId").asString()).isEqualTo(userId.toString());
        assertThat(account.get("balance").asLong()).isZero();
        JsonNode credited = json(request("POST", ACCOUNT_PATH + "/top-ups", userId,
                "{\"amount\":%d}".formatted(amount)), 200);
        assertThat(credited.get("balance").asLong()).isEqualTo(amount);
        return userId;
    }

    private UUID createOrder(UUID userId, long amount) throws IOException, InterruptedException {
        var response = request("POST", ORDERS_PATH, userId,
                "{\"amount\":%d,\"description\":\"Test order\"}".formatted(amount));
        JsonNode created = json(response, 201);
        assertThat(created.get("status").asString()).isEqualTo("NEW");
        UUID orderId = UUID.fromString(created.get("id").asString());
        assertThat(response.headers().firstValue("location")).contains(ORDERS_PATH + "/" + orderId);
        return orderId;
    }

    private void awaitStatus(UUID userId, UUID orderId, String status) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertStatus(userId, orderId, status));
    }

    private void assertStatus(UUID userId, UUID orderId, String expected) throws IOException, InterruptedException {
        JsonNode order = json(request("GET", ORDERS_PATH + "/" + orderId, userId, null), 200);
        assertThat(order.get("status").asString()).isEqualTo(expected);
    }

    private void assertBalance(UUID userId, long expected) throws IOException, InterruptedException {
        JsonNode account = json(request("GET", ACCOUNT_PATH, userId, null), 200);
        assertThat(account.get("balance").asLong()).isEqualTo(expected);
    }

    private UUID eventId(PostgreSQLContainer database, String sql, UUID orderId) throws SQLException {
        try (var connection = DriverManager.getConnection(
                database.getJdbcUrl(), database.getUsername(), database.getPassword());
             var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, orderId);
            try (var rows = statement.executeQuery()) {
                assertThat(rows.next()).as("Outbox event for order %s", orderId).isTrue();
                return rows.getObject("event_id", UUID.class);
            }
        }
    }

    private void publish(String routingKey, UUID eventId, Object event) throws IOException, InterruptedException {
        var publication = JSON.createObjectNode()
                .put("routing_key", routingKey)
                .put("payload_encoding", "string")
                .put("payload", JSON.writeValueAsString(event));
        publication.putObject("properties")
                .put("content_type", "application/json")
                .put("message_id", eventId.toString())
                .put("delivery_mode", 2);

        String credentials = Base64.getEncoder()
                .encodeToString((RABBIT_USER + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
        URI uri = URI.create(
                BROKER.getHttpUrl() + "/api/exchanges/" + VHOST + "/" + PaymentRoutes.EXCHANGE + "/publish");
        HttpRequest request = HttpRequest.newBuilder(uri)
                .version(HttpClient.Version.HTTP_1_1)
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Basic " + credentials)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(publication)))
                .build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(json(response, 200).get("routed").asBoolean()).isTrue();
    }

    private void runRabbitCommand(String command) throws IOException, InterruptedException {
        var result = BROKER.execInContainer("rabbitmqctl", "--quiet", "--timeout", "15", command);
        assertThat(result.getExitCode()).as("RabbitMQ %s: %s", command, result.getStderr()).isZero();
    }

    private HttpResponse<String> request(String method, String path, UUID userId, String payload)
            throws IOException, InterruptedException {
        URI uri = URI.create("http://" + GATEWAY.getHost() + ":" + GATEWAY.getMappedPort(HTTP_PORT) + path);
        var body = payload == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(payload);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(5))
                .header("X-User-Id", userId.toString())
                .header("Content-Type", "application/json")
                .method(method, body)
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isEqualTo(status);
        return JSON.readTree(response.body());
    }
}
