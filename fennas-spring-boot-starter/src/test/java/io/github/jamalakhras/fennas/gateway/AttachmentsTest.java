package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.github.jamalakhras.fennas.testsupport.TestPorts;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class AttachmentsTest {

    private static final AuditKeys.NewKeys AUDIT_KEYS = AuditKeys.generate(new SecureRandom());
    private static final Map<String, String> ENVIRONMENT =
            Map.of("FENNAS_AUDIT_SIGNING_KEY", AUDIT_KEYS.signingKey(), "FENNAS_AUDIT_HMAC_KEY", AUDIT_KEYS.hmacKey());
    private static final Map<String, ApiKey> KEYS = Map.of(
            "a", ApiKey.generate(new SecureRandom()),
            "b", ApiKey.generate(new SecureRandom()),
            "c", ApiKey.generate(new SecureRandom()),
            "lax", ApiKey.generate(new SecureRandom()),
            "plain", ApiKey.generate(new SecureRandom()));
    private static final String ANSWER = "{\"id\":\"c\",\"model\":\"qwen3:32b\",\"choices\":[{\"index\":0,"
            + "\"message\":{\"role\":\"assistant\",\"content\":\"Hi\"}}],"
            + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":1}}";
    private static final String JANE = "jane@example.com";
    private static final String SECRET = "sk-proj-" + "a1B2".repeat(12);
    private static final String IMAGE = "data:image/png;base64,";
    private static final String PATH = "messages[0].content[1]";
    private static final String FOR_CLASS = " for data class 'internal'";

    private record Answer(int status, @Nullable String code, String message, String trace) {}

    private final FakeProvider provider = new FakeProvider();
    private final HttpClient http = ProviderClient.newHttpClient();
    private final ExecutorService callers = Executors.newCachedThreadPool();
    private final AtomicInteger traces = new AtomicInteger();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @TempDir
    private Path directory;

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

    private Path config() throws IOException {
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
                  down: { format: openai, baseUrl: "http://127.0.0.1:%2$d/v1", region: local }
                models:
                  qwen3: { provider: ollama, upstream: "qwen3:32b", price: free }
                  fell: { provider: down, upstream: "qwen3:32b", price: free, fallback: [qwen3] }
                tenants:
                  a: { models: [qwen3, fell], dataClass: internal, policy: private }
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
                audit:
                  mode: sync
                  directory: audit
                  publicKey: %4$s
                  signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
                  hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
                """.formatted(
                        provider.baseUrl(), TestPorts.free(), keys, AUDIT_KEYS.publicKey()));
    }

    private Gateway start(FakeReader reader, int threads, Duration limit) throws IOException {
        return TestGateway.start(
                config(), ENVIRONMENT::get, http, Clock.systemUTC(), new AttachmentReading(reader, threads, limit));
    }

    private Gateway start(FakeReader reader) throws IOException {
        return start(reader, 4, Duration.ofSeconds(30));
    }

    private static String imageBody(String model, String data) {
        return "{\"model\":\"" + model + "\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + IMAGE
                + data + "\"}}]}]}";
    }

    private static String imageBody(String data) {
        return imageBody("qwen3", data);
    }

    private static String pdfBody(String data) {
        return "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"file\",\"file\":{\"file_data\":"
                + "\"data:application/pdf;base64," + data + "\"}}]}]}";
    }

    private static String twoImagesBody(String first, String second) {
        return "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + IMAGE
                + first + "\"}},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + IMAGE + second + "\"}}]}]}";
    }

    private Answer call(Gateway gateway, String tenant, String body) {
        return call(gateway, tenant, body, name -> null);
    }

    private Answer call(Gateway gateway, String tenant, String body, Function<String, @Nullable String> headers) {
        String trace = "trace-" + traces.incrementAndGet();
        try {
            Gateway.Result result = gateway.complete(
                            trace,
                            WireFormat.OPENAI,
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

    private Future<Answer> callLater(Gateway gateway, String tenant, String body) {
        return callers.submit(() -> call(gateway, tenant, body));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < end) {
            Thread.sleep(10);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private Answer callWhenFree(Gateway gateway, String tenant, String body) throws InterruptedException {
        Answer answer = call(gateway, tenant, body);
        for (int i = 0; i < 200 && answer.status() == 503; i++) {
            Thread.sleep(10);
            answer = call(gateway, tenant, body);
        }
        return answer;
    }

    private Intent intentOf(Answer answer) throws IOException {
        return GatewayTestSupport.auditRecordsIn(directory.resolve("audit"), answer.trace()).stream()
                .filter(Intent.class::isInstance)
                .map(Intent.class::cast)
                .findFirst()
                .orElseThrow();
    }

    private static double busy(String tenant) {
        return GatewayTestSupport.count(GatewayMetrics.ATTACHMENTS_BUSY, "tenant", tenant);
    }

    @Test
    void refusesAnImageHoldingAnEmailNamingThePart() throws Exception {
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Write", JANE));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.code()).isEqualTo("policy_denied");
            assertThat(answer.message())
                    .isEqualTo("This request contains an email address in the image at '" + PATH
                            + "', where Fennas cannot replace it, so this policy refuses it" + FOR_CLASS);
            assertThat(provider.received()).isEmpty();
            Intent intent = intentOf(answer);
            assertThat(intent.allowed()).isFalse();
            assertThat(intent.redactions()).isNull();
        }
    }

    @Test
    void refusesASecretInAPdfAsARefusedValue() throws Exception {
        FakeReader reader = new FakeReader().on("doc", FakeReader.text("Key", SECRET));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", pdfBody("doc"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("This request contains a secret such as an API key or private key in the PDF at '" + PATH
                            + "', which this policy refuses" + FOR_CLASS)
                    .doesNotContain(SECRET);
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void sendsAnImageWithNothingFoundAsItCame() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Hello", "world"));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(provider.received().getFirst().body()).contains("\"url\":\"" + IMAGE + "one\"");
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void sendsFilesUnreadWhenThePolicyAllowsIt() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text(JANE));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "lax", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(provider.received().getFirst().body()).contains(IMAGE + "one");
            assertThat(reader.calls()).isZero();
        }
    }

    @Test
    void readsNothingWhenThePolicyHasNoDetectors() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text(JANE));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "plain", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(reader.calls()).isZero();
        }
    }

    @Test
    void refusesFilesWhenNoReaderIsInstalled() throws Exception {
        try (Gateway gateway = TestGateway.start(config(), ENVIRONMENT::get, http, Clock.systemUTC())) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("This gateway cannot read the image at '" + PATH
                            + "' because the fennas-attachments module is not installed, so this policy refuses it"
                            + FOR_CLASS + ". Add the module, or allow 'unread-attachments' for that class");
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void refusesAnUnreadableFileWithItsReason() throws Exception {
        FakeReader reader = new FakeReader().on("one", () -> {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it is not a PNG, as its media type says");
        });
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("Fennas cannot read the image at '" + PATH
                            + "': it is not a PNG, as its media type says, so this policy refuses it" + FOR_CLASS);
        }
    }

    @Test
    void refusesAFileOverACapWith413() throws Exception {
        FakeReader reader = new FakeReader().on("one", () -> {
            throw new UnreadableAttachmentException(
                    Reason.TOO_LARGE, "is 9000 by 9000 pixels, more than the 64,000,000 Fennas reads");
        });
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(413);
            assertThat(answer.code()).isEqualTo("request_too_large");
            assertThat(answer.message())
                    .isEqualTo("The image at '" + PATH
                            + "' is 9000 by 9000 pixels, more than the 64,000,000 Fennas reads");
        }
    }

    @Test
    void refusesWhenReadingPassesItsTimeLimit() throws Exception {
        FakeReader reader = new FakeReader().on("slow", FakeReader.after(Duration.ofSeconds(5)));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(1))) {
            long started = System.nanoTime();
            Answer answer = call(gateway, "a", imageBody("slow"));

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            assertThat(answer.status()).isEqualTo(500);
            assertThat(answer.code()).isEqualTo("redaction_timeout");
            assertThat(answer.message())
                    .isEqualTo("Fennas could not finish reading the image at '" + PATH
                            + "' within 1s, so it was not sent");
            await(reader::interrupted);
        }
    }

    @Test
    void answersBusyWhenEveryReaderIsTaken() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("held", FakeReader.until(release));
        try (Gateway gateway = start(reader, 1, Duration.ofSeconds(30))) {
            Future<Answer> first = callLater(gateway, "a", imageBody("held"));
            await(() -> reader.running() == 1);
            double before = busy("b");

            Answer second = call(gateway, "b", imageBody("other"));

            assertThat(second.status()).isEqualTo(503);
            assertThat(second.code()).isEqualTo("reader_busy");
            assertThat(second.message())
                    .isEqualTo("Fennas is reading as many images and PDFs as it can at once; try again shortly");
            assertThat(busy("b")).isEqualTo(before + 1);
            assertThat(GatewayTestSupport.auditRecordsIn(directory.resolve("audit"), second.trace()))
                    .isEmpty();

            release.countDown();
            assertThat(first.get().status()).isEqualTo(200);
            assertThat(callWhenFree(gateway, "b", imageBody("other")).status()).isEqualTo(200);
        }
    }

    @Test
    void readsAFileOnceAcrossTurnsOfOneTenant() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Hello"));
        try (Gateway gateway = start(reader)) {
            assertThat(call(gateway, "a", imageBody("one")).status()).isEqualTo(200);
            assertThat(call(gateway, "a", imageBody("one")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(1);

            assertThat(call(gateway, "b", imageBody("one")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(2);
        }
    }

    private static AttachmentText laterCandidate() {
        return FakeReader.text(List.of(List.of("Card ", "x"), List.of("Card ", JANE)), "Card", "x");
    }

    @Test
    void cachesEveryCandidate() throws Exception {
        FakeReader reader = new FakeReader().on("one", laterCandidate());
        try (Gateway gateway = start(reader)) {
            Answer first = call(gateway, "a", imageBody("one"));
            Answer second = call(gateway, "a", imageBody("one"));

            assertThat(first.status()).isEqualTo(403);
            assertThat(second.message()).isEqualTo(first.message());
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void refusesAValueFoundOnlyInALaterCandidate() throws Exception {
        FakeReader reader = new FakeReader().on("one", laterCandidate());
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message()).startsWith("This request contains an email address in the image at '");
        }
    }

    @Test
    void startsTheScanTimeLimitAfterReading() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("slow", FakeReader.after(Duration.ofSeconds(1)));
        try (Gateway gateway = FennasAutoConfiguration.start(
                ConfigFile.read(config()),
                ENVIRONMENT::get,
                new ProviderClient(http, 1_024 * 1_024),
                Clock.systemUTC(),
                1_000_000,
                Duration.ofMinutes(1),
                Duration.ofMillis(200),
                Tracer.NOOP,
                new AttachmentReading(reader, 4, Duration.ofSeconds(30)))) {
            call(gateway, "a", imageBody("warm-up"));
            call(gateway, "a", imageBody("warm-up"));
            Answer answer = call(gateway, "a", imageBody("slow"));

            assertThat(answer.status()).isEqualTo(200);
        }
    }

    @Test
    void refusesAStackOverflowFromAReaderAsUnreadable() throws Exception {
        FakeReader reader = new FakeReader().on("one", () -> {
            throw new StackOverflowError("secret text " + JANE);
        });
        Logger logger = (Logger) LoggerFactory.getLogger(AttachmentReading.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("Fennas cannot read the image at '" + PATH + "', so this policy refuses it" + FOR_CLASS);
            assertThat(appender.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Reading an image or PDF failed with java.lang.StackOverflowError");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void refusesAFileInADryRunAsARealCallWould() throws Exception {
        FakeReader reader = new FakeReader().on("one", FakeReader.text(JANE));
        try (Gateway gateway = start(reader)) {
            Answer answer =
                    call(gateway, "a", imageBody("one"), name -> Gateway.DRY_RUN_HEADER.equals(name) ? "true" : null);

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message()).startsWith("This request contains an email address in the image at '");
        }
    }

    @Test
    void readsOnceWhenTheRequestFallsBack() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Hello"));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("fell", "one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(provider.received()).hasSize(1);
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void answersAtTheLimitWhileTheReaderFinishesItsCall() throws Exception {
        FakeReader reader = new FakeReader()
                .on("one", FakeReader.stubbornFor(Duration.ofSeconds(3)))
                .on("two", FakeReader.stubbornFor(Duration.ofSeconds(3)));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(1))) {
            long started = System.nanoTime();
            Answer answer = call(gateway, "a", twoImagesBody("one", "two"));
            Duration took = Duration.ofNanos(System.nanoTime() - started);

            assertThat(took).isLessThan(Duration.ofMillis(1_500));
            assertThat(answer.status()).isEqualTo(500);
            assertThat(answer.code()).isEqualTo("redaction_timeout");
            assertThat(answer.message()).contains("the image at '" + PATH + "' within 1s");
            assertThat(reader.running()).isEqualTo(1);

            await(() -> reader.running() == 0);
            Thread.sleep(300);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThan(Duration.ofMillis(2_900));
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void stopsBetweenFilesAfterTheLimit() throws Exception {
        FakeReader reader = new FakeReader()
                .on("one", FakeReader.stubbornFor(Duration.ofMillis(1_500)))
                .on("two", FakeReader.stubbornFor(Duration.ofMillis(1_500)));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(1))) {
            Answer answer = call(gateway, "a", twoImagesBody("one", "two"));

            assertThat(answer.status()).isEqualTo(500);
            await(() -> reader.running() == 0);
            Thread.sleep(300);
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void letsOneTenantHoldHalfTheReaders() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("a1", FakeReader.until(release)).on("a2", FakeReader.until(release));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(30))) {
            Future<Answer> first = callLater(gateway, "a", imageBody("a1"));
            Future<Answer> second = callLater(gateway, "a", imageBody("a2"));
            await(() -> reader.running() == 2);
            double before = busy("a");

            Answer third = call(gateway, "a", imageBody("a3"));
            Answer other = call(gateway, "b", imageBody("b1"));

            assertThat(third.status()).isEqualTo(503);
            assertThat(third.code()).isEqualTo("reader_busy");
            assertThat(third.message())
                    .isEqualTo("Fennas is reading as many images and PDFs as it can at once; try again shortly");
            assertThat(busy("a")).isEqualTo(before + 1);
            assertThat(other.status()).isEqualTo(200);

            release.countDown();
            assertThat(first.get().status()).isEqualTo(200);
            assertThat(second.get().status()).isEqualTo(200);
        }
    }

    @Test
    void countsAnAbandonedReadAgainstItsTenant() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader()
                .on("s1", FakeReader.stubbornFor(Duration.ofSeconds(3)))
                .on("s2", FakeReader.stubbornFor(Duration.ofSeconds(3)));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(1))) {
            Future<Answer> first = callLater(gateway, "a", imageBody("s1"));
            Future<Answer> second = callLater(gateway, "a", imageBody("s2"));
            assertThat(first.get().status()).isEqualTo(500);
            assertThat(second.get().status()).isEqualTo(500);

            assertThat(call(gateway, "a", imageBody("a3")).status()).isEqualTo(503);

            await(() -> reader.running() == 0);
            assertThat(callWhenFree(gateway, "a", imageBody("a3")).status()).isEqualTo(200);
        }
    }

    @Test
    void bindsOneReaderWhenThereIsOne() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("a1", FakeReader.until(release));
        try (Gateway gateway = start(reader, 1, Duration.ofSeconds(30))) {
            Future<Answer> held = callLater(gateway, "a", imageBody("a1"));
            await(() -> reader.running() == 1);

            assertThat(call(gateway, "a", imageBody("a2")).code()).isEqualTo("reader_busy");
            assertThat(call(gateway, "b", imageBody("b1")).code()).isEqualTo("reader_busy");

            release.countDown();
            held.get();
        }
    }

    @Test
    void boundsNothingWhenEverythingIsCached() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("a1", FakeReader.until(release)).on("a2", FakeReader.until(release));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(30))) {
            assertThat(call(gateway, "a", imageBody("cached")).status()).isEqualTo(200);
            Future<Answer> first = callLater(gateway, "a", imageBody("a1"));
            Future<Answer> second = callLater(gateway, "a", imageBody("a2"));
            await(() -> reader.running() == 2);

            assertThat(call(gateway, "a", imageBody("cached")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(3);

            release.countDown();
            first.get();
            second.get();
        }
    }

    @Test
    void releasesTheTenantWhenThePoolRejects() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("b1", FakeReader.until(release)).on("c1", FakeReader.until(release));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(30))) {
            Future<Answer> fromB = callLater(gateway, "b", imageBody("b1"));
            Future<Answer> fromC = callLater(gateway, "c", imageBody("c1"));
            await(() -> reader.running() == 2);

            assertThat(call(gateway, "a", imageBody("a1")).code()).isEqualTo("reader_busy");

            release.countDown();
            fromB.get();
            fromC.get();
            await(() -> reader.running() == 0);
            assertThat(callWhenFree(gateway, "a", imageBody("a1")).status()).isEqualTo(200);
        }
    }

    private static final class StuckPool extends ThreadPoolExecutor {

        private volatile boolean stuck = true;

        StuckPool() {
            super(4, 4, 0, TimeUnit.MILLISECONDS, new SynchronousQueue<>());
        }

        @Override
        public void execute(Runnable task) {
            if (!stuck) {
                super.execute(task);
            }
        }
    }

    @Test
    void givesTheTenantItsReaderBackWhenAJobIsCancelledBeforeItStarts() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader();
        StuckPool pool = new StuckPool();
        try (AttachmentReading reading = new AttachmentReading(reader, 4, Duration.ofMillis(200), pool);
                Gateway gateway = TestGateway.start(config(), ENVIRONMENT::get, http, Clock.systemUTC(), reading)) {
            for (int i = 0; i < 3; i++) {
                Answer answer = call(gateway, "a", imageBody("stuck" + i));
                assertThat(answer.code()).isEqualTo("redaction_timeout");
            }
            pool.stuck = false;

            assertThat(call(gateway, "a", imageBody("first")).status()).isEqualTo(200);
            assertThat(call(gateway, "a", imageBody("second")).status()).isEqualTo(200);
            assertThat(call(gateway, "a", imageBody("third")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(3);
        }
    }

    private static String[] manyWords(int count) {
        String[] words = new String[count];
        Arrays.fill(words, "word");
        return words;
    }

    @Test
    void readsAgainAReadingOfMoreThanFiftyThousandWords() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader()
                .on("big", FakeReader.text(manyWords(50_001)))
                .on("limit", FakeReader.text(manyWords(50_000)));
        try (Gateway gateway = start(reader)) {
            call(gateway, "a", imageBody("big"));
            call(gateway, "a", imageBody("big"));
            assertThat(reader.calls()).isEqualTo(2);

            call(gateway, "a", imageBody("limit"));
            call(gateway, "a", imageBody("limit"));
            assertThat(reader.calls()).isEqualTo(3);
        }
    }

    @Test
    void evictsTheOldestReadingsWhenTheCacheHoldsMoreThanHalfAMillionWords() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader();
        for (int i = 0; i <= 10; i++) {
            reader.on("file" + i, FakeReader.text(manyWords(50_000)));
        }
        try (Gateway gateway = start(reader)) {
            for (int i = 0; i <= 10; i++) {
                assertThat(call(gateway, "a", imageBody("file" + i)).status()).isEqualTo(200);
            }
            assertThat(reader.calls()).isEqualTo(11);

            call(gateway, "a", imageBody("file10"));
            assertThat(reader.calls()).isEqualTo(11);

            call(gateway, "a", imageBody("file0"));
            assertThat(reader.calls()).isEqualTo(12);
        }
    }
}
