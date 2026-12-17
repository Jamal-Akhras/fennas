package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Currency;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class BudgetTransitionTest {
    private static final ApiKey KEY = ApiKey.generate(new SecureRandom());
    private static final AuditKeys.NewKeys KEYS = AuditKeys.generate(new SecureRandom());
    private static final Map<String, String> ENV = Map.of("SIGN", KEYS.signingKey(), "HMAC", KEYS.hmacKey());
    private static final String RESPONSE = "{\"usage\":{\"prompt_tokens\":0,\"completion_tokens\":2}}";

    @TempDir
    private Path directory;

    private Path write(FakeProvider provider, String period, String mode) throws IOException {
        String budget = period.isEmpty() ? "" : ", budget: { limit: 1, period: " + period + " }";
        String audit = mode.equals("off") ? "audit: { mode: off }" : """
                audit:
                  mode: %s
                  directory: audit
                  publicKey: %s
                  signingKey: ${env:SIGN}
                  hmacKey: ${env:HMAC}
                """.formatted(mode, KEYS.publicKey());
        return Files.writeString(directory.resolve("fennas.yaml"), """
                providers:
                  local: { format: openai, baseUrl: "%s/v1" }
                models:
                  model:
                    provider: local
                    upstream: real
                    price: { input: 0, output: 1000, cacheRead: 0, cacheWrite: 0 }
                    maxOutputTokens: { default: 10, cap: 10 }
                tenants:
                  tenant: { models: [model]%s }
                keys:
                  - { id: %s, tenant: tenant, sha256: %s }
                %s
                """.formatted(
                        provider.baseUrl(), budget, KEY.id(), KEY.sha256(), audit));
    }

    private static void call(Gateway gateway) {
        call(gateway, KEY, "call-" + System.nanoTime(), null);
    }

    private static void call(Gateway gateway, ApiKey key, String traceId, @Nullable String requestId) {
        gateway.complete(
                traceId,
                WireFormat.OPENAI,
                Optional.of(key.value()),
                new ByteArrayInputStream("{\"model\":\"model\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8)),
                name -> name.equals(AttemptHeaders.REQUEST_ID) ? requestId : null,
                TestGateway.NOT_STREAMED);
    }

    private static void streamingCall(Gateway gateway, CountDownLatch opened, CountDownLatch release) {
        gateway.complete(
                "stream-" + System.nanoTime(),
                WireFormat.OPENAI,
                Optional.of(KEY.value()),
                new ByteArrayInputStream(
                        "{\"model\":\"model\",\"stream\":true,\"messages\":[]}".getBytes(StandardCharsets.UTF_8)),
                name -> null,
                new StreamTarget() {
                    @Override
                    public void open(Map<String, String> headers) throws IOException {
                        opened.countDown();
                        try {
                            if (!release.await(10, TimeUnit.SECONDS)) {
                                throw new IOException("The test did not release the stream");
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException(e);
                        }
                    }

                    @Override
                    public void write(byte[] event) {}
                });
    }

    private static long spent(Gateway gateway) {
        Budget budget = Objects.requireNonNull(
                Objects.requireNonNull(gateway.config().tenants().get("tenant")).budget());
        return gateway.budgetStore().spent("tenant", budget).nanos();
    }

    @Test
    void unrelatedTenantCorrectionAndAdmissionFinishWhileAStreamIsOpen() throws Exception {
        ApiKey correcting = ApiKey.generate(new SecureRandom());
        ApiKey arriving = ApiKey.generate(new SecureRandom());
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Path config = write(provider, "monthly", "sync");
            String extraTenants = """
                      correcting: { models: [model], budget: { limit: 1, period: monthly } }
                      arriving: { models: [model], budget: { limit: 1, period: monthly } }
                    keys:
                      - { id: %s, tenant: correcting, sha256: %s }
                      - { id: %s, tenant: arriving, sha256: %s }
                    """.formatted(correcting.id(), correcting.sha256(), arriving.id(), arriving.sha256());
            Files.writeString(config, Files.readString(config).replace("keys:\n", extraTenants));
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                String trace = UUID.randomUUID().toString();
                provider.respond(200, RESPONSE);
                call(gateway, correcting, trace, UUID.randomUUID().toString());
                provider.respond(200, "data: " + RESPONSE + "\n\ndata: [DONE]\n\n");
                CountDownLatch opened = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                var stream = threads.submit(() -> streamingCall(gateway, opened, release));
                try {
                    assertThat(opened.await(5, TimeUnit.SECONDS)).isTrue();
                    provider.respond(200, RESPONSE);
                    Currency usd = Currency.getInstance("USD");
                    Money original = new Money(2_000_000, usd);
                    Money corrected = new Money(3_000_000, usd);
                    var correction = threads.submit(
                            () -> gateway.adjustCharge("correcting", trace, UUID.randomUUID(), original, corrected));
                    var admitted = threads.submit(
                            () -> call(gateway, arriving, UUID.randomUUID().toString(), null));
                    assertThat(correction.get(3, TimeUnit.SECONDS).state())
                            .isEqualTo(ChargeAdjustmentResult.State.APPLIED);
                    admitted.get(3, TimeUnit.SECONDS);
                    Budget budget = Objects.requireNonNull(
                            Objects.requireNonNull(gateway.config().tenants().get("correcting"))
                                    .budget());
                    assertThat(gateway.budgetStore().spent("correcting", budget))
                            .isEqualTo(corrected);
                    assertThat(stream.isDone()).isFalse();
                } finally {
                    release.countDown();
                }
                stream.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void receiptDoesNotTreatUnreportedUsageAsFree() throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            provider.respond(200, "{\"choices\":[]}");
            Path config = write(provider, "", "sync");
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                var unknown = callForEvidence(gateway);
                assertThat(unknown.accounting()).isEqualTo(AttemptEvidence.Accounting.UNKNOWN);
                assertThat(unknown.charge()).isNull();
                Files.writeString(config, Files.readString(config).replace("output: 1000", "output: 0"));
                gateway.reload();
                var free = callForEvidence(gateway);
                assertThat(free.accounting()).isEqualTo(AttemptEvidence.Accounting.ZERO);
                assertThat(Objects.requireNonNull(free.charge()).nanos()).isZero();
            }
        }
    }

    private static AttemptEvidence callForEvidence(Gateway gateway) {
        UUID id = UUID.randomUUID();
        gateway.complete(
                UUID.randomUUID().toString(),
                WireFormat.OPENAI,
                Optional.of(KEY.value()),
                new ByteArrayInputStream("{\"model\":\"model\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8)),
                Map.of(AttemptHeaders.REQUEST_ID, id.toString())::get,
                TestGateway.NOT_STREAMED);
        return Objects.requireNonNull(gateway.receiptAudit())
                .findAttempt("tenant", id)
                .orElseThrow()
                .evidence();
    }

    @Test
    void samePeriodCurrencyChangeCannotReinterpretAnExistingBalance() throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            provider.respond(200, RESPONSE);
            Path config = write(provider, "monthly", "sync");
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                call(gateway);
                String version = gateway.configVersion();
                Files.writeString(config, "currency: EUR\n" + Files.readString(config));
                assertThatThrownBy(gateway::reload)
                        .isInstanceOfSatisfying(
                                ReloadRejected.class,
                                error -> assertThat(error.code()).isEqualTo(ReloadRejected.RESTART_REQUIRED));
                assertThat(gateway.configVersion()).isEqualTo(version);
                assertThat(spent(gateway)).isEqualTo(2_000_000);
            }
        }
    }

    private static void awaitBudgetWait(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (thread.getState() != Thread.State.TIMED_WAITING
                || Arrays.stream(thread.getStackTrace())
                        .noneMatch(frame -> frame.getClassName()
                                        .equals("java.util.concurrent.locks.ReentrantReadWriteLock$WriteLock")
                                && frame.getMethodName().equals("tryLock"))) {
            assertThat(thread.isAlive()).isTrue();
            assertThat(System.nanoTime() - deadline).isNegative();
            Thread.sleep(10);
        }
    }

    @Test
    void drainFinishesAcceptedWorkAndRefusesNewDispatch() throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            provider.respond(200, "data: " + RESPONSE + "\n\ndata: [DONE]\n\n");
            Path config = write(provider, "monthly", "sync");
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                CountDownLatch opened = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                var first = threads.submit(() -> streamingCall(gateway, opened, release));
                try {
                    assertThat(opened.await(10, TimeUnit.SECONDS)).isTrue();
                    assertThat(gateway.drain(Duration.ZERO)).isFalse();
                    assertThat(gateway.draining()).isTrue();
                    assertThatThrownBy(() -> call(gateway))
                            .isInstanceOfSatisfying(
                                    GatewayException.class,
                                    error -> assertThat(error.code()).isEqualTo("gateway_draining"));
                } finally {
                    release.countDown();
                }
                first.get(10, TimeUnit.SECONDS);
                assertThat(gateway.drain(Duration.ofSeconds(5))).isTrue();
                assertThat(spent(gateway)).isEqualTo(2_000_000);
                assertThat(provider.received()).hasSize(1);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"sync", "async"})
    void addingAndReaddingABudgetIncludesCompletedUnbudgetedCalls(String mode) throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            provider.respond(200, RESPONSE);
            Path config = write(provider, "", mode);
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                call(gateway);
                write(provider, "monthly", mode);
                gateway.reload();
                assertThat(spent(gateway)).isEqualTo(2_000_000);
                assertThat(gateway.reload().changed()).isFalse();
                assertThat(spent(gateway)).isEqualTo(2_000_000);
                write(provider, "", mode);
                gateway.reload();
                call(gateway);
                write(provider, "monthly", mode);
                gateway.reload();
                assertThat(spent(gateway)).isEqualTo(4_000_000);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"sync", "async", "off"})
    void aPeriodChangeWaitsForTheActualOutcomeOfAnActiveCall(String mode) throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            provider.respond(200, "data: " + RESPONSE + "\n\ndata: [DONE]\n\n");
            Path config = write(provider, "monthly", mode);
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                CountDownLatch opened = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                var call = threads.submit(() -> streamingCall(gateway, opened, release));
                try {
                    assertThat(opened.await(5, TimeUnit.SECONDS)).isTrue();
                    write(provider, "daily", mode);
                    var reload = threads.submit(gateway::reload);
                    assertThatThrownBy(() -> reload.get(100, TimeUnit.MILLISECONDS))
                            .isInstanceOf(TimeoutException.class);
                    release.countDown();
                    call.get(5, TimeUnit.SECONDS);
                    assertThat(reload.get(5, TimeUnit.SECONDS).changed()).isTrue();
                } finally {
                    release.countDown();
                }
                assertThat(spent(gateway)).isEqualTo(mode.equals("off") ? 0 : 2_000_000);
                Budget budget = Objects.requireNonNull(
                        Objects.requireNonNull(gateway.config().tenants().get("tenant"))
                                .budget());
                assertThat(gateway.budgetStore().reserved("tenant", budget).nanos())
                        .isZero();
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"monthly,daily,0", "daily,monthly,2000000"})
    void auditOffChangesTheCalendarUsedByTheLedger(String before, String after, long nextDay) throws Exception {
        MovingClock clock = new MovingClock();
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            provider.respond(200, RESPONSE);
            Path config = write(provider, before, "off");
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, clock)) {
                call(gateway);
                write(provider, after, "off");
                gateway.reload();
                assertThat(spent(gateway)).isZero();
                call(gateway);
                clock.now = clock.now.plus(Duration.ofDays(1));
                assertThat(spent(gateway)).isEqualTo(nextDay);
                clock.now = Instant.parse("2027-01-01T00:00:00Z");
                assertThat(spent(gateway)).isZero();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "anthropic"})
    void anIncompletePaidStreamKeepsItsReservation(String format) throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            String usage = format.equals("openai")
                    ? RESPONSE
                    : "{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":0,\"output_tokens\":0}}}"
                            + "\n\ndata: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":2}}";
            provider.respond(200, "data: " + usage + "\n\n");
            Path config = write(provider, "monthly", "sync");
            Files.writeString(config, Files.readString(config).replace("format: openai", "format: " + format));
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                gateway.complete(
                        "truncated-" + format,
                        format.equals("openai") ? WireFormat.OPENAI : WireFormat.ANTHROPIC,
                        Optional.of(KEY.value()),
                        new ByteArrayInputStream(
                                "{\"model\":\"model\",\"max_tokens\":10,\"stream\":true,\"messages\":[]}"
                                        .getBytes(StandardCharsets.UTF_8)),
                        name -> null,
                        new StreamTarget() {
                            @Override
                            public void open(Map<String, String> headers) {}

                            @Override
                            public void write(byte[] event) {}
                        });
                assertThat(spent(gateway)).isEqualTo(10_000_000);
            }
        }
    }

    @ParameterizedTest
    @CsvSource({"openai,true", "anthropic,true", "openai,false", "anthropic,false"})
    void terminalLinesAtEofMustEndWithANewline(String format, boolean newline) throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            String usage = format.equals("openai")
                    ? RESPONSE
                    : "{\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":0,\"output_tokens\":1}}}"
                            + "\n\ndata: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":2}}";
            String terminal =
                    format.equals("openai") ? "data: [DONE]" : "event: message_stop\ndata: {\"type\":\"message_stop\"}";
            provider.respond(200, "data: " + usage + "\n\n" + terminal + (newline ? "\n" : ""));
            Path config = write(provider, "monthly", "sync");
            Files.writeString(config, Files.readString(config).replace("format: openai", "format: " + format));
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                ByteArrayOutputStream response = new ByteArrayOutputStream();
                gateway.complete(
                        "terminal-" + format,
                        format.equals("openai") ? WireFormat.OPENAI : WireFormat.ANTHROPIC,
                        Optional.of(KEY.value()),
                        new ByteArrayInputStream(
                                "{\"model\":\"model\",\"max_tokens\":10,\"stream\":true,\"messages\":[]}"
                                        .getBytes(StandardCharsets.UTF_8)),
                        name -> null,
                        new StreamTarget() {
                            @Override
                            public void open(Map<String, String> headers) {}

                            @Override
                            public void write(byte[] event) {
                                response.writeBytes(event);
                            }
                        });
                assertThat(spent(gateway)).isEqualTo(newline ? 2_000_000 : 10_000_000);
                if (newline) {
                    assertThat(response.toString(StandardCharsets.UTF_8))
                            .contains(terminal)
                            .doesNotContain("ended before its terminal event");
                } else {
                    assertThat(response.toString(StandardCharsets.UTF_8)).contains("ended before its terminal event");
                }
            }
        }
    }

    @Test
    void aBusyGatewayRejectsTheEditAndThenAdmitsQueuedCalls() throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            provider.respond(200, "data: " + RESPONSE + "\n\ndata: [DONE]\n\n");
            Path config = write(provider, "monthly", "sync");
            try (Gateway gateway = TestGateway.start(config, ENV::get, http, Clock.systemUTC())) {
                CountDownLatch opened = new CountDownLatch(1);
                CountDownLatch release = new CountDownLatch(1);
                var call = threads.submit(() -> streamingCall(gateway, opened, release));
                try {
                    assertThat(opened.await(5, TimeUnit.SECONDS)).isTrue();
                    byte[] bytes = Files.readAllBytes(config);
                    String version = gateway.configVersion();
                    ConfigOperation operation = new ConfigOperation("calendar", "tenants", document -> {
                        document.put(
                                "tenants",
                                Map.of(
                                        "tenant",
                                        Map.of(
                                                "models", java.util.List.of("model"),
                                                "budget", Map.of("limit", 1, "period", "daily"))));
                        return document;
                    });
                    var edit = new FutureTask<>(() -> gateway.edit(version, java.util.List.of(operation)));
                    Thread editing = Thread.ofPlatform().start(edit);
                    try {
                        awaitBudgetWait(editing);
                        provider.respond(200, RESPONSE);
                        CountDownLatch arriving = new CountDownLatch(1);
                        var queuedCall = threads.submit(() -> {
                            arriving.countDown();
                            call(gateway);
                        });
                        assertThat(arriving.await(2, TimeUnit.SECONDS)).isTrue();
                        assertThatThrownBy(() -> queuedCall.get(100, TimeUnit.MILLISECONDS))
                                .isInstanceOf(TimeoutException.class);
                        assertThatThrownBy(() -> edit.get(6, TimeUnit.SECONDS))
                                .isInstanceOf(ExecutionException.class)
                                .cause()
                                .isInstanceOf(ReloadRejected.class)
                                .hasMessageContaining("Active requests did not finish");
                        queuedCall.get(2, TimeUnit.SECONDS);
                    } finally {
                        edit.cancel(true);
                        editing.join(5_000);
                        assertThat(editing.isAlive()).isFalse();
                    }
                    assertThat(call.isDone()).isFalse();
                    assertThat(provider.received()).hasSize(2);
                    assertThat(spent(gateway)).isEqualTo(2_000_000);
                    assertThat(Files.readAllBytes(config)).isEqualTo(bytes);
                    assertThat(gateway.configVersion()).isEqualTo(version);
                    Budget budget = Objects.requireNonNull(
                            Objects.requireNonNull(gateway.config().tenants().get("tenant"))
                                    .budget());
                    assertThat(gateway.budgetStore().reserved("tenant", budget).nanos())
                            .isEqualTo(10_000_000);
                } finally {
                    release.countDown();
                }
                call.get(5, TimeUnit.SECONDS);
                assertThat(spent(gateway)).isEqualTo(4_000_000);
            }
        }
    }

    private static final class MovingClock extends Clock {
        private Instant now = Instant.parse("2026-12-09T12:00:00Z");

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
