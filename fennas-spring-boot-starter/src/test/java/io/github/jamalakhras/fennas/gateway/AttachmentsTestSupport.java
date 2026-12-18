package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.github.jamalakhras.fennas.testsupport.TestPorts;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

abstract class AttachmentsTestSupport {

    static final AuditKeys.NewKeys AUDIT_KEYS = AuditKeys.generate(new SecureRandom());
    static final Map<String, String> ENVIRONMENT =
            Map.of("FENNAS_AUDIT_SIGNING_KEY", AUDIT_KEYS.signingKey(), "FENNAS_AUDIT_HMAC_KEY", AUDIT_KEYS.hmacKey());
    static final Map<String, ApiKey> KEYS = Map.of(
            "a", ApiKey.generate(new SecureRandom()),
            "b", ApiKey.generate(new SecureRandom()),
            "c", ApiKey.generate(new SecureRandom()),
            "lax", ApiKey.generate(new SecureRandom()),
            "plain", ApiKey.generate(new SecureRandom()));
    static final String ANSWER = "{\"id\":\"c\",\"model\":\"qwen3:32b\",\"choices\":[{\"index\":0,"
            + "\"message\":{\"role\":\"assistant\",\"content\":\"Hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":1}}";
    static final String IMAGE = "data:image/png;base64,";
    static final String PATH = "messages[0].content[1]";
    static final String FOR_CLASS = " for data class 'internal'";

    record Answer(int status, @Nullable String code, String message, String trace) {}

    final FakeProvider provider = new FakeProvider();
    final HttpClient http = ProviderClient.newHttpClient();
    final ExecutorService callers = Executors.newCachedThreadPool();
    final AtomicInteger traces = new AtomicInteger();
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @TempDir
    Path directory;

    @BeforeEach
    void measure() {
        Metrics.addRegistry(registry);
    }

    @AfterEach
    void stop() {
        Metrics.removeRegistry(registry);
        callers.shutdownNow();
        provider.close();
        http.close();
    }

    Path config() throws IOException {
        return config(false);
    }

    private Path config(boolean coverImages) throws IOException {
        String coverFeature = coverImages ? "    features:\n      cover-images: [internal]" : "";
        String keys = KEYS.entrySet().stream()
                .map(entry -> "  - { id: %s, tenant: %s, sha256: %s }"
                        .formatted(
                                entry.getValue().id(),
                                entry.getKey(),
                                entry.getValue().sha256()))
                .reduce("", (all, line) -> all + line + "\n");
        return Files.writeString(directory.resolve("fennas.yaml"), """
                dataClasses: [public, internal, confidential]
                providers:
                  ollama: { format: openai, baseUrl: "%1$s/v1", region: local }
                  anthropic: { format: anthropic, baseUrl: "%1$s/v1", region: local }
                  down: { format: openai, baseUrl: "http://127.0.0.1:%2$d/v1", region: local }
                models:
                  qwen3: { provider: ollama, upstream: "qwen3:32b", price: free }
                  claude: { provider: anthropic, upstream: "claude-test", price: free }
                  fell: { provider: down, upstream: "qwen3:32b", price: free, fallback: [qwen3] }
                tenants:
                  a: { models: [qwen3, fell, claude], dataClass: internal, policy: private }
                  b: { models: [qwen3], dataClass: internal, policy: private }
                  c: { models: [qwen3], dataClass: internal, policy: private }
                  lax: { models: [qwen3], dataClass: internal, policy: lax }
                  plain: { models: [qwen3], dataClass: internal }
                keys:
                %3$s
                detectors:
                  customer-id: { pattern: "CUST-[0-9]{6}" }
                policies:
                  default:
                    guards: [{ type: data-class, regions: { public: [us, local], internal: [us, local], confidential: [local] } }]
                  private:
                %5$s
                    guards: [{ type: data-class, regions: { public: [us, local], internal: [us, local], confidential: [local] } }]
                    redact:
                      email: [internal, confidential]
                      customer-id: [internal, confidential]
                    refuse:
                      secret: [public, internal, confidential]
                  lax:
                    guards: [{ type: data-class, regions: { public: [us, local], internal: [us, local], confidential: [local] } }]
                    redact:
                      email: [internal, confidential]
                    refuse:
                      secret: [public, internal, confidential]
                    features:
                      unread-attachments: [internal]
                      cover-images: [internal]
                audit:
                  mode: sync
                  directory: audit
                  publicKey: %4$s
                  signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
                  hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
                """.formatted(
                        provider.baseUrl(), TestPorts.free(), keys, AUDIT_KEYS.publicKey(), coverFeature));
    }

    Gateway start(FakeReader reader, int threads, Duration limit) throws IOException {
        return TestGateway.start(
                config(), ENVIRONMENT::get, http, Clock.systemUTC(), new AttachmentReading(reader, threads, limit));
    }

    Gateway startWithCoverImages(FakeReader reader) throws IOException {
        return startWithCoverImages(reader, 4, Duration.ofSeconds(30));
    }

    Gateway startWithCoverImages(FakeReader reader, int threads, Duration limit) throws IOException {
        Path file = config(true);
        return TestGateway.start(
                file, ENVIRONMENT::get, http, Clock.systemUTC(), new AttachmentReading(reader, threads, limit));
    }

    Gateway start(FakeReader reader) throws IOException {
        return start(reader, 4, Duration.ofSeconds(30));
    }

    static String imageBody(String model, String data) {
        return "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + IMAGE
                + data + "\"}}]}]}";
    }

    static String imageBody(String data) {
        return imageBody("qwen3", data);
    }

    Answer call(Gateway gateway, String tenant, String body) {
        return call(gateway, tenant, body, name -> null);
    }

    Answer call(Gateway gateway, String tenant, String body, Function<String, @Nullable String> headers) {
        return call(gateway, tenant, body, headers, WireFormat.OPENAI);
    }

    Answer call(
            Gateway gateway,
            String tenant,
            String body,
            Function<String, @Nullable String> headers,
            WireFormat format) {
        String trace = "trace-" + traces.incrementAndGet();
        try {
            Gateway.Result result = gateway.complete(
                            trace,
                            format,
                            Optional.of(Objects.requireNonNull(KEYS.get(tenant)).value()),
                            new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                            headers,
                            TestGateway.NOT_STREAMED)
                    .orElseThrow();
            return new Answer(result.status(), null, result.body(), trace);
        } catch (GatewayException e) {
            return new Answer(e.status().value(), e.code(), String.valueOf(e.getMessage()), trace);
        }
    }

    Future<Answer> callLater(Gateway gateway, String tenant, String body) {
        return callers.submit(() -> call(gateway, tenant, body));
    }

    static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < end) {
            Thread.sleep(10);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    Answer callWhenFree(Gateway gateway, String tenant, String body) throws InterruptedException {
        Answer answer = call(gateway, tenant, body);
        for (int i = 0; i < 200 && answer.status() == 503; i++) {
            Thread.sleep(10);
            answer = call(gateway, tenant, body);
        }
        return answer;
    }

    Intent intentOf(Answer answer) throws IOException {
        return GatewayTestSupport.auditRecordsIn(directory.resolve("audit"), answer.trace()).stream()
                .filter(Intent.class::isInstance)
                .map(Intent.class::cast)
                .findFirst()
                .orElseThrow();
    }

    static double busy(String tenant) {
        return GatewayTestSupport.count(GatewayMetrics.ATTACHMENTS_BUSY, "tenant", tenant);
    }
}
