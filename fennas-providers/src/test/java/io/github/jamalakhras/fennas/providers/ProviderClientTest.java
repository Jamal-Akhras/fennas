package io.github.jamalakhras.fennas.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.config.Provider;
import io.github.jamalakhras.fennas.core.config.SecretRef;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ProviderClientTest {

    private static final byte[] BODY = "{\"model\":\"qwen3:32b\"}".getBytes(StandardCharsets.UTF_8);

    private final FakeProvider fake = new FakeProvider();
    private final HttpClient http = ProviderClient.newHttpClient();
    private final ProviderClient client = new ProviderClient(http, 1_024);

    @AfterEach
    void close() {
        fake.close();
        http.close();
    }

    private static @Nullable String noClientHeader(String name) {
        return null;
    }

    private static Provider provider(WireFormat format, String baseUrl, @Nullable SecretRef apiKey) {
        return new Provider(format, URI.create(baseUrl), apiKey, null, Duration.ofSeconds(5));
    }

    private Provider openAi() {
        return provider(WireFormat.OPENAI, fake.baseUrl(), null);
    }

    private Provider withTimeout(long millis) {
        return new Provider(WireFormat.OPENAI, URI.create(fake.baseUrl()), null, null, Duration.ofMillis(millis));
    }

    private ProviderResponse send(Provider provider) {
        return client.send(provider, null, BODY, ProviderClientTest::noClientHeader);
    }

    private ProviderStream stream(Provider provider) {
        return client.stream(provider, null, BODY, ProviderClientTest::noClientHeader);
    }

    @Test
    void anExpiredStreamLifetimeDoesNotStartAnExchange() {
        assertThatThrownBy(() -> client.stream(openAi(), null, BODY, ProviderClientTest::noClientHeader, Duration.ZERO))
                .isInstanceOfSatisfying(
                        ProviderUnavailableException.class,
                        e -> assertThat(e.timedOut()).isTrue());
        assertThat(fake.received()).isEmpty();
    }

    @Test
    void theStreamHeaderWaitUsesTheShorterLifetime() {
        fake.delay(Duration.ofSeconds(2));
        assertThatThrownBy(() ->
                        client.stream(openAi(), null, BODY, ProviderClientTest::noClientHeader, Duration.ofMillis(250)))
                .isInstanceOfSatisfying(
                        ProviderUnavailableException.class,
                        e -> assertThat(e.timedOut()).isTrue())
                .hasMessageContaining("PT0.25S");
    }

    @Test
    void postsOpenAiRequestsWithABearerToken() {
        fake.respond(200, "{\"id\":\"chatcmpl-1\"}");

        ProviderResponse response = client.send(
                provider(WireFormat.OPENAI, fake.baseUrl() + "/v1", new SecretRef("KEY")),
                "sk-test",
                BODY,
                ProviderClientTest::noClientHeader);

        assertThat(response.status()).isEqualTo(200);
        assertThat(new String(response.body(), StandardCharsets.UTF_8)).isEqualTo("{\"id\":\"chatcmpl-1\"}");
        assertThat(response.contentType()).isEqualTo("application/json");
        assertThat(response.retryAfter()).isEqualTo("7");
        FakeProvider.Received request = fake.received().getFirst();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/v1/chat/completions");
        assertThat(request.headers().get("Authorization")).containsExactly("Bearer sk-test");
        assertThat(request.headers().get("Content-type")).containsExactly("application/json");
        assertThat(request.body()).isEqualTo("{\"model\":\"qwen3:32b\"}");
    }

    @Test
    void postsAnthropicRequestsWithAnApiKeyHeader() {
        client.send(
                provider(WireFormat.ANTHROPIC, fake.baseUrl(), new SecretRef("KEY")),
                "sk-ant-test",
                BODY,
                ProviderClientTest::noClientHeader);

        FakeProvider.Received request = fake.received().getFirst();
        assertThat(request.path()).isEqualTo("/v1/messages");
        assertThat(request.headers().get("X-api-key")).containsExactly("sk-ant-test");
        assertThat(request.headers()).doesNotContainKey("Authorization");
    }

    @Test
    void passesTheClientsAnthropicVersionAndBetaFlags() {
        Map<String, String> clientHeaders = Map.of(
                "anthropic-version", "2024-01-01", "anthropic-beta", "prompt-caching-2024-07-31", "cookie", "secret");

        client.send(provider(WireFormat.ANTHROPIC, fake.baseUrl(), null), null, BODY, clientHeaders::get);

        FakeProvider.Received request = fake.received().getFirst();
        assertThat(request.headers().get("Anthropic-version")).containsExactly("2024-01-01");
        assertThat(request.headers().get("Anthropic-beta")).containsExactly("prompt-caching-2024-07-31");
        assertThat(request.headers()).doesNotContainKey("Cookie");
    }

    @Test
    void defaultsTheAnthropicVersion() {
        send(provider(WireFormat.ANTHROPIC, fake.baseUrl(), null));

        FakeProvider.Received request = fake.received().getFirst();
        assertThat(request.headers().get("Anthropic-version")).containsExactly("2023-06-01");
        assertThat(request.headers()).doesNotContainKey("Anthropic-beta");
    }

    @Test
    void neverForwardsClientHeadersToOpenAiProviders() {
        Map<String, String> clientHeaders = Map.of("anthropic-version", "2024-01-01");

        client.send(provider(WireFormat.OPENAI, fake.baseUrl(), null), null, BODY, clientHeaders::get);

        assertThat(fake.received().getFirst().headers()).doesNotContainKey("Anthropic-version");
    }

    @Test
    void sendsNoCredentialsWhenTheProviderHasNoKey() {
        send(openAi());

        assertThat(fake.received().getFirst().headers()).doesNotContainKeys("Authorization", "X-api-key");
    }

    @Test
    void returnsProviderErrorsAsResponses() {
        fake.respond(429, "{\"error\":{\"message\":\"slow down\"}}");

        ProviderResponse response = send(openAi());

        assertThat(response.status()).isEqualTo(429);
    }

    @Test
    void reportsATimeout() {
        fake.delay(Duration.ofSeconds(2));
        Provider slow = withTimeout(200);

        assertThatThrownBy(() -> send(slow))
                .isInstanceOfSatisfying(
                        ProviderUnavailableException.class,
                        e -> assertThat(e.timedOut()).isTrue())
                .hasMessage("The provider did not answer within PT0.2S");
    }

    @Test
    void timesOutABodyThatArrivesTooSlowly() {
        fake.respond(200, "{\"choices\":[],\"usage\":{}}");
        fake.drip(Duration.ofMillis(50));
        Provider slow = withTimeout(300);
        long started = System.nanoTime();

        assertThatThrownBy(() -> send(slow))
                .isInstanceOfSatisfying(
                        ProviderUnavailableException.class,
                        e -> assertThat(e.timedOut()).isTrue())
                .hasMessage("The provider did not answer within PT0.3S");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(1));
    }

    @Test
    void refusesAResponseLargerThanTheLimit() {
        fake.respond(200, "x".repeat(1_025));

        assertThatThrownBy(() -> send(openAi()))
                .isInstanceOf(InvalidProviderResponseException.class)
                .hasMessage("The provider's response was larger than 1024 bytes");
    }

    @Test
    void acceptsAResponseExactlyAtTheLimit() {
        fake.respond(200, "x".repeat(1_024));

        assertThat(send(openAi()).body()).hasSize(1_024);
    }

    @Test
    void streamsEventsOneAtATime() throws Exception {
        fake.respond(200, "data: {\"n\":1}\r\n\r\n: comment\n\ndata: {\"n\":2}\nextra: x\n\ndata: [DONE]\n\n");

        try (ProviderStream stream = stream(openAi())) {
            assertThat(stream.status()).isEqualTo(200);
            assertThat(stream.nextEvent(Duration.ofSeconds(5))).containsExactly("data: {\"n\":1}");
            assertThat(stream.nextEvent(Duration.ofSeconds(5))).containsExactly(": comment");
            assertThat(stream.nextEvent(Duration.ofSeconds(5))).containsExactly("data: {\"n\":2}", "extra: x");
            assertThat(stream.nextEvent(Duration.ofSeconds(5))).containsExactly("data: [DONE]");
            assertThat(stream.nextEvent(Duration.ofSeconds(5))).isNull();
            assertThat(stream.nextEvent(Duration.ofSeconds(5))).isNull();
        }
    }

    @Test
    void readsAnErrorBodyInWhole() throws Exception {
        fake.respond(429, "{\"error\":{\"message\":\"slow down\"}}");

        try (ProviderStream stream = stream(openAi())) {
            ProviderResponse whole = stream.whole();

            assertThat(whole.status()).isEqualTo(429);
            assertThat(whole.errorMessage()).contains("slow down");
            assertThat(whole.retryAfter()).isEqualTo("7");
        }
    }

    @Test
    void stopsAStreamThatGoesQuietForTooLong() throws Exception {
        fake.respond(200, "data: {\"n\":1}\n\n");
        fake.drip(Duration.ofMillis(400));
        Provider slow = withTimeout(200);

        try (ProviderStream stream = stream(slow)) {
            assertThatThrownBy(() -> stream.nextEvent(Duration.ofSeconds(5)))
                    .isInstanceOfSatisfying(
                            ProviderUnavailableException.class,
                            e -> assertThat(e.timedOut()).isTrue());
        }
    }

    @Test
    void stopsAStreamLargerThanTheLimit() throws Exception {
        fake.respond(200, "data: " + "x".repeat(2_000) + "\n\n");

        try (ProviderStream stream = stream(openAi())) {
            assertThatThrownBy(() -> stream.nextEvent(Duration.ofSeconds(5)))
                    .isInstanceOf(InvalidProviderResponseException.class)
                    .hasMessage("The provider's response was larger than 1024 bytes");
        }
    }

    @Test
    void reportsATimeoutBeforeTheStreamStarts() {
        fake.delay(Duration.ofSeconds(2));
        Provider slow = withTimeout(200);

        assertThatThrownBy(() -> stream(slow))
                .isInstanceOfSatisfying(
                        ProviderUnavailableException.class,
                        e -> assertThat(e.timedOut()).isTrue());
    }

    @Test
    void reportsAnUnreachableProvider() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        Provider unreachable = provider(WireFormat.OPENAI, "http://127.0.0.1:" + closedPort, null);

        assertThatThrownBy(() -> send(unreachable))
                .isInstanceOfSatisfying(
                        ProviderUnavailableException.class,
                        e -> assertThat(e.timedOut()).isFalse())
                .hasMessage("The provider could not be reached");
    }
}
