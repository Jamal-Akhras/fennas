package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence.Accounting;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence.Admission;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence.Dispatch;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence.Result;
import io.github.jamalakhras.fennas.core.audit.AttemptReceipt;
import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult.State;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ReceiptAccountingTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final ApiKey KEY = ApiKey.generate(RANDOM);
    private static final AuditKeys.NewKeys KEYS = AuditKeys.generate(RANDOM);
    private static final Map<String, String> ENV = Map.of("SIGN", KEYS.signingKey(), "HMAC", KEYS.hmacKey());
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-14T23:55:00Z"), ZoneOffset.UTC);
    private static final LocalDate WINDOW = LocalDate.of(2026, 12, 14);
    private static final Currency USD = Currency.getInstance("USD");
    private static final Money ZERO = new Money(0, USD);
    private static final Money HOLD = new Money(10_000_000, USD);
    private static final String CHAT = """
            {"model":"model","messages":[]}
            """;

    @TempDir
    Path directory;

    @Test
    void guardDenialConfirmsNoDispatchAndNoCharge() throws IOException {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                Gateway gateway = start(provider, http)) {
            UUID id = UUID.randomUUID();
            String oversized = """
                    {"model":"model","messages":[{"role":"user","content":"%s"}]}
                    """.formatted("x".repeat(512));

            assertThatThrownBy(() -> post(gateway, id, oversized, TestGateway.NOT_STREAMED))
                    .isInstanceOfSatisfying(
                            GatewayException.class, e -> assertThat(e.code()).isEqualTo("request_too_large"));

            AttemptReceipt receipt = receipt(gateway, id);
            assertThat(receipt.evidence())
                    .isEqualTo(new AttemptEvidence(
                            Admission.REFUSED,
                            Dispatch.NOT_DISPATCHED,
                            Result.FAILURE,
                            Accounting.ZERO,
                            "request_too_large",
                            null,
                            null,
                            null,
                            ZERO,
                            WINDOW,
                            Period.DAILY));
            assertThat(receipt.intentReference()).isNotNull();
            assertThat(receipt.outcomeReference()).isNull();
            assertThat(provider.received()).isEmpty();
            assertThat(spent(gateway)).isEqualTo(ZERO);
        }
    }

    @Test
    void interruptedProviderStreamKeepsTheReservationAndRecordsDispatch() throws IOException {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                Gateway gateway = start(provider, http)) {
            // The response reaches Fennas, but EOF before [DONE] leaves usage unconfirmed.
            provider.respond(200, """
                    data: {"choices":[{"index":0,"delta":{"content":"partial"}}]}

                    """);
            UUID id = UUID.randomUUID();
            ByteArrayOutputStream events = new ByteArrayOutputStream();
            post(gateway, id, """
                    {"model":"model","messages":[],"stream":true}
                    """, new StreamTarget() {
                @Override
                public void open(Map<String, String> headers) {}

                @Override
                public void write(byte[] event) {
                    events.writeBytes(event);
                }
            });

            assertThat(events.toString(StandardCharsets.UTF_8)).contains("partial", "stream_interrupted");
            AttemptReceipt receipt = receipt(gateway, id);
            assertThat(receipt.evidence())
                    .isEqualTo(new AttemptEvidence(
                            Admission.ADMITTED,
                            Dispatch.DISPATCHED,
                            Result.FAILURE,
                            Accounting.CONSERVATIVE,
                            "interrupted",
                            HOLD,
                            HOLD,
                            ZERO,
                            HOLD,
                            WINDOW,
                            Period.DAILY));
            assertThat(ReceiptView.of(receipt).retrySafety()).isEqualTo("do_not_redispatch");
            assertThat(provider.received()).hasSize(1);
            assertThat(spent(gateway)).isEqualTo(HOLD);
        }
    }

    @Test
    void providerTimeoutKeepsTheReservationWithoutClaimingNoDispatch() throws IOException {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                Gateway gateway = start(provider, http)) {
            provider.delay(Duration.ofSeconds(30));
            UUID id = UUID.randomUUID();

            assertThatThrownBy(() -> post(gateway, id, CHAT, TestGateway.NOT_STREAMED))
                    .isInstanceOfSatisfying(GatewayException.class, e -> {
                        assertThat(e.status().value()).isEqualTo(504);
                        assertThat(e.code()).isEqualTo("provider_timeout");
                    });

            AttemptReceipt receipt = receipt(gateway, id);
            assertThat(receipt.evidence())
                    .isEqualTo(new AttemptEvidence(
                            Admission.ADMITTED,
                            Dispatch.UNKNOWN,
                            Result.FAILURE,
                            Accounting.CONSERVATIVE,
                            "timed_out",
                            HOLD,
                            HOLD,
                            ZERO,
                            HOLD,
                            WINDOW,
                            Period.DAILY));
            assertThat(ReceiptView.of(receipt).retrySafety()).isEqualTo("inconclusive");
            assertThat(provider.received()).hasSize(1);
            assertThat(spent(gateway)).isEqualTo(HOLD);

            UUID adjustmentId = UUID.randomUUID();
            Money correctedTotal = new Money(4_000_000, USD);
            String trace = receipt.intent().id();
            assertThat(gateway.adjustCharge("tenant", trace, adjustmentId, HOLD, correctedTotal)
                            .state())
                    .isEqualTo(State.APPLIED);
            assertThat(gateway.adjustCharge("tenant", trace, adjustmentId, HOLD, correctedTotal)
                            .state())
                    .isEqualTo(State.REPLAY);

            AttemptReceipt adjusted = receipt(gateway, id);
            assertThat(adjusted.evidence()).isEqualTo(receipt.evidence());
            assertThat(Objects.requireNonNull(adjusted.latestAdjustment()).correctedTotal())
                    .isEqualTo(correctedTotal);
            ReceiptView view = ReceiptView.of(adjusted);
            assertThat(view.retrySafety()).isEqualTo("inconclusive");
            assertThat(Objects.requireNonNull(view.adjustment()).proof()).isNotNull();
            assertThat(spent(gateway)).isEqualTo(correctedTotal);

            post(gateway, id, CHAT, TestGateway.NOT_STREAMED);
            assertThat(provider.received()).hasSize(1);
            assertThat(spent(gateway)).isEqualTo(correctedTotal);
        }
    }

    @Test
    void providerServerErrorReleasesTheReservationButDoesNotEraseDispatch() throws IOException {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                Gateway gateway = start(provider, http)) {
            provider.respond(503, "{}");
            UUID id = UUID.randomUUID();

            assertThatThrownBy(() -> post(gateway, id, CHAT, TestGateway.NOT_STREAMED))
                    .isInstanceOfSatisfying(
                            GatewayException.class, e -> assertThat(e.code()).isEqualTo("provider_error"));

            AttemptReceipt receipt = receipt(gateway, id);
            assertThat(receipt.evidence())
                    .isEqualTo(new AttemptEvidence(
                            Admission.ADMITTED,
                            Dispatch.DISPATCHED,
                            Result.FAILURE,
                            Accounting.ZERO,
                            "provider_error",
                            HOLD,
                            HOLD,
                            HOLD,
                            ZERO,
                            WINDOW,
                            Period.DAILY));
            assertThat(ReceiptView.of(receipt).retrySafety()).isEqualTo("do_not_redispatch");
            assertThat(provider.received()).hasSize(1);
            assertThat(spent(gateway)).isEqualTo(ZERO);
        }
    }

    @ParameterizedTest
    @CsvSource({"OPENAI, true", "OPENAI, false", "ANTHROPIC, true", "ANTHROPIC, false"})
    void transportLossPreservesChargeAndRetryEvidenceAcrossRestart(WireFormat format, boolean successHeaders)
            throws IOException {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            if (successHeaders) {
                provider.respond(200, "{\"id\":\"partial");
                provider.truncateBody();
            } else {
                provider.disconnect();
            }
            UUID id = UUID.randomUUID();
            String body = format == WireFormat.OPENAI ? CHAT : """
                    {"model":"model","messages":[],"max_tokens":10}
                    """;
            String trace;
            AttemptEvidence evidence;
            try (Gateway gateway = start(provider.baseUrl(), http, format)) {
                assertThatThrownBy(() -> post(gateway, id, body, TestGateway.NOT_STREAMED, format))
                        .isInstanceOfSatisfying(GatewayException.class, failure -> {
                            assertThat(failure.status().value()).isEqualTo(502);
                            assertThat(failure.code()).isEqualTo("provider_unavailable");
                        });
                AttemptReceipt receipt = receipt(gateway, id);
                trace = receipt.intent().id();
                evidence = receipt.evidence();
                assertThat(evidence)
                        .isEqualTo(new AttemptEvidence(
                                Admission.ADMITTED,
                                successHeaders ? Dispatch.DISPATCHED : Dispatch.UNKNOWN,
                                Result.FAILURE,
                                Accounting.CONSERVATIVE,
                                Outcome.Result.TRANSPORT_LOST.code(),
                                HOLD,
                                HOLD,
                                ZERO,
                                HOLD,
                                WINDOW,
                                Period.DAILY));
                assertThat(spent(gateway)).isEqualTo(HOLD);
            }
            assertThat(provider.received()).hasSize(1);

            try (Gateway gateway = start(provider.baseUrl(), http, format)) {
                assertThat(spent(gateway)).isEqualTo(HOLD);
                Money corrected = new Money(4_000_000, USD);
                assertThat(gateway.adjustCharge("tenant", trace, UUID.randomUUID(), HOLD, corrected)
                                .state())
                        .isEqualTo(State.APPLIED);
                AttemptReceipt adjusted = receipt(gateway, id);
                assertThat(adjusted.evidence()).isEqualTo(evidence);
                ReceiptView view = ReceiptView.of(adjusted);
                assertThat(view.retrySafety()).isEqualTo(successHeaders ? "do_not_redispatch" : "inconclusive");
                assertThat(Objects.requireNonNull(view.adjustment()).proof()).isNotNull();
                post(gateway, id, body, TestGateway.NOT_STREAMED, format);
                assertThat(provider.received()).hasSize(1);
                assertThat(spent(gateway)).isEqualTo(corrected);
            }
        }
    }

    @Test
    void connectionRefusalReleasesTheHoldAndAttestsNoDispatch() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        UUID id = UUID.randomUUID();
        String baseUrl = "http://127.0.0.1:" + port;
        try (HttpClient http = ProviderClient.newHttpClient()) {
            try (Gateway gateway = start(baseUrl, http, WireFormat.OPENAI)) {
                assertThatThrownBy(() -> post(gateway, id, CHAT, TestGateway.NOT_STREAMED))
                        .isInstanceOfSatisfying(
                                GatewayException.class,
                                failure -> assertThat(failure.code()).isEqualTo("provider_unavailable"));
                AttemptReceipt receipt = receipt(gateway, id);
                assertThat(receipt.evidence().dispatch()).isEqualTo(Dispatch.NOT_DISPATCHED);
                assertThat(receipt.evidence().accounting()).isEqualTo(Accounting.ZERO);
                assertThat(receipt.evidence().released()).isEqualTo(HOLD);
                assertThat(spent(gateway)).isEqualTo(ZERO);
                assertThat(ReceiptView.of(receipt).retrySafety()).isEqualTo("inconclusive");
            }
            try (Gateway restarted = start(baseUrl, http, WireFormat.OPENAI)) {
                assertThat(ReceiptView.of(receipt(restarted, id)).retrySafety()).isEqualTo("no_dispatch_attested");
            }
        }
    }

    private Gateway start(FakeProvider provider, HttpClient http) throws IOException {
        return start(provider.baseUrl() + "/v1", http, WireFormat.OPENAI);
    }

    private Gateway start(String baseUrl, HttpClient http, WireFormat format) throws IOException {
        Path config = Files.writeString(directory.resolve("fennas.yaml"), """
                providers:
                  local: { format: %s, baseUrl: "%s", timeout: 5s }
                models:
                  model:
                    provider: local
                    upstream: real
                    price: { input: 0, output: 1000, cacheRead: 0, cacheWrite: 0 }
                    maxOutputTokens: { default: 10, cap: 10 }
                tenants:
                  tenant: { models: [model], budget: { limit: 1, period: daily } }
                keys:
                  - { id: %s, tenant: tenant, sha256: %s }
                policies:
                  default:
                    guards:
                      - { type: request-size, maxBytes: 256 }
                audit:
                  mode: sync
                  directory: audit
                  publicKey: %s
                  signingKey: ${env:SIGN}
                  hmacKey: ${env:HMAC}
                """.formatted(
                        format.configName(), baseUrl, KEY.id(), KEY.sha256(), KEYS.publicKey()));
        return TestGateway.start(config, ENV::get, http, CLOCK);
    }

    private static void post(Gateway gateway, UUID id, String body, StreamTarget stream) {
        post(gateway, id, body, stream, WireFormat.OPENAI);
    }

    private static void post(Gateway gateway, UUID id, String body, StreamTarget stream, WireFormat format) {
        Map<String, String> headers =
                Map.of(AttemptHeaders.REQUEST_ID, id.toString(), AttemptHeaders.IDEMPOTENCY_KEY, "accounting-" + id);
        gateway.complete(
                UUID.randomUUID().toString(),
                format,
                Optional.of(KEY.value()),
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                headers::get,
                stream);
    }

    private static AttemptReceipt receipt(Gateway gateway, UUID id) {
        return Objects.requireNonNull(gateway.receiptAudit())
                .findAttempt("tenant", id)
                .orElseThrow();
    }

    private static Money spent(Gateway gateway) {
        Budget budget = Objects.requireNonNull(
                Objects.requireNonNull(gateway.config().tenants().get("tenant")).budget());
        return gateway.budgetStore().spent("tenant", budget);
    }
}
