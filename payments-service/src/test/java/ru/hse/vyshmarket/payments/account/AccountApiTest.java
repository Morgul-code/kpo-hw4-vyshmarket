package ru.hse.vyshmarket.payments.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "vyshmarket.inbox.scheduling.enabled=false"
})
class AccountApiTest {
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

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
    private JsonMapper json;

    @Test
    void createsOneAccountPerUserEvenWithConcurrentRequests() throws Exception {
        UUID userId = UUID.randomUUID();

        List<HttpResponse<String>> responses = sendConcurrently(createRequest(userId), 8);

        assertThat(responses).extracting(HttpResponse::statusCode)
                .containsExactlyInAnyOrder(201, 409, 409, 409, 409, 409, 409, 409);
        HttpResponse<String> created = responses.stream()
                .filter(response -> response.statusCode() == 201)
                .findFirst().orElseThrow();
        assertThat(created.headers().firstValue("location")).contains("/api/payments/account");
        assertThat(json.readTree(created.body()).path("userId").asString()).isEqualTo(userId.toString());
        assertThat(balance(created)).isZero();
    }

    @Test
    void readsAndChangesOnlyTheRequestingUsersAccount() throws Exception {
        UUID owner = UUID.randomUUID();
        UUID otherUser = UUID.randomUUID();
        assertThat(send(createRequest(owner)).statusCode()).isEqualTo(201);
        assertThat(balance(send(topUpRequest(owner, "{\"amount\":2500}")))).isEqualTo(2500);

        assertThat(send(balanceRequest(otherUser)).statusCode()).isEqualTo(404);
        assertThat(send(topUpRequest(otherUser, "{\"amount\":100}")).statusCode()).isEqualTo(404);
        assertThat(send(createRequest(otherUser)).statusCode()).isEqualTo(201);
        assertThat(balance(send(balanceRequest(otherUser)))).isZero();
        assertThat(balance(send(balanceRequest(owner)))).isEqualTo(2500);
    }

    @Test
    void requiresAUserIdHeader() throws Exception {
        HttpRequest.Builder request = accountRequest("").GET();

        assertThat(send(request.build()).statusCode()).isEqualTo(400);
        assertThat(send(request.header("X-User-Id", "not-a-uuid").build()).statusCode()).isEqualTo(400);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{}", "{\"amount\":null}", "{\"amount\":0}", "{\"amount\":-1}",
            "{\"amount\":1.5}", "{\"amount\":\"10\"}", "{\"amount\":9223372036854775808}"
    })
    void rejectsInvalidAmountsWithoutChangingBalance(String body) throws Exception {
        UUID userId = UUID.randomUUID();
        assertThat(send(createRequest(userId)).statusCode()).isEqualTo(201);

        assertThat(send(topUpRequest(userId, body)).statusCode()).isEqualTo(400);
        assertThat(balance(send(balanceRequest(userId)))).isZero();
    }

    @Test
    void rejectsOverflowWithoutChangingBalance() throws Exception {
        UUID userId = UUID.randomUUID();
        assertThat(send(createRequest(userId)).statusCode()).isEqualTo(201);
        assertThat(balance(send(topUpRequest(userId, "{\"amount\":9223372036854775807}"))))
                .isEqualTo(Long.MAX_VALUE);

        assertThat(send(topUpRequest(userId, "{\"amount\":1}")).statusCode()).isEqualTo(409);
        assertThat(balance(send(balanceRequest(userId)))).isEqualTo(Long.MAX_VALUE);
    }

    @Test
    void concurrentTopUpsDoNotLoseUpdates() throws Exception {
        UUID userId = UUID.randomUUID();
        int requests = 20;
        long amount = 125;
        assertThat(send(createRequest(userId)).statusCode()).isEqualTo(201);

        List<HttpResponse<String>> responses = sendConcurrently(
                topUpRequest(userId, "{\"amount\":%d}".formatted(amount)), requests);

        List<Long> expectedBalances = LongStream.rangeClosed(1, requests)
                .map(credits -> credits * amount)
                .boxed()
                .toList();
        assertThat(responses).extracting(this::balance).containsExactlyInAnyOrderElementsOf(expectedBalances);
        assertThat(balance(send(balanceRequest(userId)))).isEqualTo(requests * amount);
    }

    private HttpRequest.Builder accountRequest(String suffix) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/payments/account" + suffix))
                .timeout(Duration.ofSeconds(10));
    }

    private HttpRequest balanceRequest(UUID userId) {
        return accountRequest("").header("X-User-Id", userId.toString()).GET().build();
    }

    private HttpRequest createRequest(UUID userId) {
        return accountRequest("").header("X-User-Id", userId.toString())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
    }

    private HttpRequest topUpRequest(UUID userId, String body) {
        return accountRequest("/top-ups")
                .header("X-User-Id", userId.toString())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private List<HttpResponse<String>> sendConcurrently(HttpRequest request, int count) throws Exception {
        var responses = IntStream.range(0, count)
                .mapToObj(index -> HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString()))
                .toList();
        CompletableFuture.allOf(responses.toArray(CompletableFuture<?>[]::new)).get(15, TimeUnit.SECONDS);
        return responses.stream().map(CompletableFuture::join).toList();
    }

    private long balance(HttpResponse<String> response) {
        assertThat(response.statusCode()).as("HTTP response body: %s", response.body()).isIn(200, 201);
        var balance = json.readTree(response.body()).path("balance");
        assertThat(balance.isIntegralNumber()).isTrue();
        return balance.asLong();
    }
}
