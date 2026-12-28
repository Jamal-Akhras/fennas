package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AuditEntry;
import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.AuditLog;
import io.github.jamalakhras.fennas.core.audit.AuditSink;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult.State;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.budget.BudgetStore;
import io.github.jamalakhras.fennas.core.budget.InMemoryBudgetStore;
import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.micrometer.tracing.Tracer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;

class AuditFailureTest {

    private static final ApiKey KEY = ApiKey.generate(new SecureRandom());
    private static final ApiKey RECEIPT_KEY = ApiKey.generate(new SecureRandom());
    private static final AuditKeys.NewKeys AUDIT_KEYS = AuditKeys.generate(new SecureRandom());
    private static final Budget BUDGET =
            new Budget(Money.of(new BigDecimal("0.01"), Currency.getInstance("USD")), Period.TOTAL);
    private static final String REQUEST = "{\"model\":\"metered-model\",\"messages\":[]}";

    private final FakeProvider provider = new FakeProvider();
    private final HttpClient httpClient = ProviderClient.newHttpClient();
    private final InMemoryBudgetStore budgets = new InMemoryBudgetStore(Clock.systemUTC());

    @TempDir
    private Path directory;

    @AfterEach
    void stop() {
        provider.close();
        httpClient.close();
    }

    private Gateway gateway(AuditSink sink) throws IOException {
        return gateway(sink, budgets);
    }

    private Gateway gateway(AuditSink sink, BudgetStore store) throws IOException {
        Path config = Files.writeString(directory.resolve("fennas.yaml"), """
                providers:
                  ollama: { format: openai, baseUrl: "%s/v1" }
                models:
                  metered-model:
                    provider: ollama
                    upstream: "qwen3:32b"
                    price: { input: 1, output: 2, cacheRead: 1, cacheWrite: 1 }
                    maxOutputTokens: { default: 1000, cap: 1000 }
                tenants:
                  metered: { models: [metered-model], budget: { limit: 0.01, period: total } }
                keys:
                  - { id: %s, tenant: metered, sha256: %s }
                  - { id: %s, tenant: metered, sha256: %s, scope: receipts }
                audit: { mode: off }
                """.formatted(
                        provider.baseUrl(), KEY.id(), KEY.sha256(), RECEIPT_KEY.id(), RECEIPT_KEY.sha256()));
        AuditKeys keys = AuditKeys.of(AUDIT_KEYS.publicKey(), AUDIT_KEYS.signingKey(), AUDIT_KEYS.hmacKey());
        return new Gateway(
                ConfigFile.read(config),
                name -> null,
                new ProviderClient(httpClient, 1_024 * 1_024),
                store,
                AuditLog.start(sink, keys, Clock.systemUTC(), true),
                Clock.systemUTC(),
                1_000_000,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1),
                Tracer.NOOP);
    }

    @Test
    void retainsTheCorrectionButClosesAdmissionWhenItsBudgetUpdateFails() throws Exception {
        provider.respond(200, "{\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}");
        AtomicInteger writes = new AtomicInteger();
        BudgetStore failingBudget = (BudgetStore) Proxy.newProxyInstance(
                BudgetStore.class.getClassLoader(), new Class<?>[] {BudgetStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("adjust")) {
                        writes.incrementAndGet();
                        throw new IllegalStateException("Budget storage failed after audit commit");
                    }
                    return method.invoke(budgets, args);
                });
        try (Gateway gateway = gateway(new FailingSink(entries -> false), failingBudget)) {
            String trace = UUID.randomUUID().toString();
            String requestId = UUID.randomUUID().toString();
            assertThat(gateway.complete(
                            trace,
                            WireFormat.OPENAI,
                            Optional.of(KEY.value()),
                            body(),
                            name -> AttemptHeaders.REQUEST_ID.equals(name) ? requestId : null,
                            TestGateway.NOT_STREAMED))
                    .isPresent();
            Money original = budgets.spent("metered", BUDGET);
            UUID correction = UUID.randomUUID();
            assertThat(gateway.adjustCharge("metered", trace, correction, original, BUDGET.limit())
                            .state())
                    .isEqualTo(State.CAPACITY);
            assertThat(gateway.draining()).isTrue();
            assertThat(gateway.auditHealthy()).isTrue();
            assertThat(budgets.spent("metered", BUDGET)).isEqualTo(original);
            assertThat(gateway.adjustCharge("metered", trace, correction, original, BUDGET.limit())
                            .state())
                    .isEqualTo(State.CAPACITY);
            assertThat(writes.get()).isEqualTo(1);

            assertThatThrownBy(() -> gateway.complete(
                            UUID.randomUUID().toString(),
                            WireFormat.OPENAI,
                            Optional.of(KEY.value()),
                            body(),
                            name -> null,
                            TestGateway.NOT_STREAMED))
                    .isInstanceOfSatisfying(
                            GatewayException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
            assertThat(provider.received()).hasSize(1);

            ReceiptsController receipts = new ReceiptsController(gateway, new ReceiptProperties(null, null));
            HttpHeaders headers = new HttpHeaders();
            headers.setBearerAuth(RECEIPT_KEY.value());
            ReceiptView receipt = receipts.byRequest(requestId, headers, new MockHttpServletResponse());
            assertThat(receipt.auditStatus()).isEqualTo("available");
            ReceiptAdjustmentView adjustment = Objects.requireNonNull(receipt.adjustment());
            assertThat(adjustment.sealState()).isEqualTo("sealed");
            assertThat(adjustment.proof()).isNotNull();
            assertThat(adjustment.record().path("adjustmentId").asString()).isEqualTo(correction.toString());
        }
    }

    private static ByteArrayInputStream body() {
        return new ByteArrayInputStream(REQUEST.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void refusesARequestWhoseIntentCannotBeWrittenAndReleasesItsReservation() throws Exception {
        try (Gateway gateway = gateway(new FailingSink(0))) {
            assertThatThrownBy(() -> gateway.complete(
                            "trace",
                            WireFormat.OPENAI,
                            Optional.of(KEY.value()),
                            body(),
                            h -> null,
                            TestGateway.NOT_STREAMED))
                    .isInstanceOfSatisfying(GatewayException.class, e -> {
                        assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                        assertThat(e.code()).isEqualTo("audit_unavailable");
                    });

            assertThat(provider.received()).isEmpty();
            assertThat(gateway.auditHealthy()).isFalse();
            assertThat(budgets.reserve("metered", BUDGET, BUDGET.limit())).isPresent();
        }
    }

    @Test
    void returnsTheResponseWhenOnlyTheOutcomeCannotBeWritten() throws Exception {
        provider.respond(200, "{\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":5}}");
        try (Gateway gateway = gateway(new FailingSink(1))) {
            var response = gateway.complete(
                            "trace",
                            WireFormat.OPENAI,
                            Optional.of(KEY.value()),
                            body(),
                            h -> null,
                            TestGateway.NOT_STREAMED)
                    .orElseThrow();

            assertThat(response.status()).isEqualTo(200);
            assertThat(provider.received()).hasSize(1);
        }
    }

    @Test
    void aFailedOutcomeWriteDoesNotTurnAnInFlightReceiptIntoAnAttestation() throws Exception {
        provider.respond(200, """
                data: {"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5}}

                data: [DONE]

                """);
        var failingOutcome = new FailingSink(entries -> entries.stream().anyMatch(Outcome.class::isInstance));
        try (Gateway gateway = gateway(failingOutcome)) {
            var receipts = new ReceiptsController(gateway, new ReceiptProperties(null, null));
            var headers = new HttpHeaders();
            headers.setBearerAuth(RECEIPT_KEY.value());
            var response = new MockHttpServletResponse();
            String requestId = UUID.randomUUID().toString();
            String unknownId = UUID.randomUUID().toString();
            String stream = "{\"model\":\"metered-model\",\"messages\":[],\"stream\":true}";
            StreamTarget consumer = new StreamTarget() {
                @Override
                public void open(Map<String, String> responseHeaders) {
                    ReceiptView inFlight = receipts.byRequest(requestId, headers, response);
                    assertThat(inFlight.auditStatus()).isEqualTo("available");
                    assertUnresolved(inFlight, "pending");
                    assertThatThrownBy(() -> receipts.byRequest(unknownId, headers, response))
                            .isInstanceOfSatisfying(
                                    GatewayException.class,
                                    error -> assertThat(error.code()).isEqualTo("receipt_not_found"));
                }

                @Override
                public void write(byte[] event) {}
            };
            assertThat(gateway.complete(
                            UUID.randomUUID().toString(),
                            WireFormat.OPENAI,
                            Optional.of(KEY.value()),
                            new ByteArrayInputStream(stream.getBytes(StandardCharsets.UTF_8)),
                            name -> AttemptHeaders.REQUEST_ID.equals(name) ? requestId : null,
                            consumer))
                    .isEmpty();

            assertThat(provider.received()).hasSize(1);
            assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            ReceiptView failed = receipts.byRequest(requestId, headers, response);
            assertThat(failed.auditStatus()).isEqualTo("unavailable");
            assertUnresolved(failed, "unavailable");
            assertThatThrownBy(() -> receipts.byRequest(unknownId, headers, response))
                    .isInstanceOfSatisfying(
                            GatewayException.class,
                            error -> assertThat(error.code()).isEqualTo("receipt_unavailable"));
        }
    }

    private static void assertUnresolved(ReceiptView receipt, String unsealedState) {
        ReceiptView.Checkpoint latest = Objects.requireNonNull(receipt.latest());
        assertThat(receipt.retrySafety()).isEqualTo("inconclusive");
        assertThat(receipt.auditOutcome()).isNull();
        // The idle writer may already have sealed this pending checkpoint; that does not attest an outcome.
        assertThat(latest.sealState()).isEqualTo(latest.proof() == null ? unsealedState : "sealed");
        assertThat(latest.seal() != null).isEqualTo(latest.proof() != null);
        var evidence = latest.record().path("evidence");
        assertThat(evidence.path("result").asString()).isEqualTo("PENDING");
        assertThat(evidence.path("dispatch").asString()).isEqualTo("UNKNOWN");
        assertThat(evidence.path("charge").isNull()).isTrue();
    }

    private static final class FailingSink implements AuditSink {

        private final Predicate<List<AuditEntry>> fails;

        FailingSink(int successfulWrites) {
            var writesLeft = new AtomicInteger(successfulWrites);
            this.fails = entries -> writesLeft.getAndDecrement() <= 0;
        }

        FailingSink(Predicate<List<AuditEntry>> fails) {
            this.fails = fails;
        }

        @Override
        public Optional<Seal> lastSeal() {
            return Optional.empty();
        }

        @Override
        public void write(List<AuditEntry> entries) throws IOException {
            if (fails.test(entries)) {
                throw new IOException("No space left on device");
            }
        }

        @Override
        public void close() {}
    }
}
