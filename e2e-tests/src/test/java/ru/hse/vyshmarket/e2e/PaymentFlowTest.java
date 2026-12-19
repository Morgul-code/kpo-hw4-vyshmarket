package ru.hse.vyshmarket.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers(parallel = true)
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

    @Test
    void finishesTheOrderAndDebitsTheAccount() throws Exception {
        UUID userId = fundedAccount(1000);

        String orderPath = createOrder(userId, 700);
        awaitStatus(userId, orderPath, "FINISHED");

        assertBalance(userId, 300);
    }

    @Test
    void cancelsTheOrderAndKeepsTheBalanceWhenFundsAreInsufficient() throws Exception {
        UUID userId = fundedAccount(200);

        String orderPath = createOrder(userId, 700);
        awaitStatus(userId, orderPath, "CANCELLED");

        assertBalance(userId, 200);
    }

    @Test
    void cancelsTheOrderWhenTheUserHasNoAccount() throws Exception {
        UUID userId = UUID.randomUUID();

        String orderPath = createOrder(userId, 700);
        awaitStatus(userId, orderPath, "CANCELLED");

        assertThat(request(PAYMENTS, "GET", ACCOUNT_PATH, userId, null).statusCode()).isEqualTo(404);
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
        assertThat(json(request(PAYMENTS, "POST", ACCOUNT_PATH, userId, null), 201).get("balance").asLong())
                .isZero();
        JsonNode credited = json(request(PAYMENTS, "POST", ACCOUNT_PATH + "/top-ups", userId,
                "{\"amount\":%d}".formatted(amount)), 200);
        assertThat(credited.get("balance").asLong()).isEqualTo(amount);
        return userId;
    }

    private String createOrder(UUID userId, long amount) throws IOException, InterruptedException {
        var response = request(ORDERS, "POST", ORDERS_PATH, userId,
                "{\"amount\":%d,\"description\":\"Test order\"}".formatted(amount));
        JsonNode created = json(response, 201);
        assertThat(created.get("status").asString()).isEqualTo("NEW");
        String path = ORDERS_PATH + "/" + created.get("id").asString();
        assertThat(response.headers().firstValue("location")).contains(path);
        return path;
    }

    private void awaitStatus(UUID userId, String orderPath, String status) {
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode order = json(request(ORDERS, "GET", orderPath, userId, null), 200);
            assertThat(order.get("status").asString()).isEqualTo(status);
        });
    }

    private void assertBalance(UUID userId, long expected) throws IOException, InterruptedException {
        JsonNode account = json(request(PAYMENTS, "GET", ACCOUNT_PATH, userId, null), 200);
        assertThat(account.get("balance").asLong()).isEqualTo(expected);
    }

    private HttpResponse<String> request(GenericContainer<?> service, String method, String path, UUID userId,
                                         String payload) throws IOException, InterruptedException {
        URI uri = URI.create("http://" + service.getHost() + ":" + service.getMappedPort(HTTP_PORT) + path);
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
