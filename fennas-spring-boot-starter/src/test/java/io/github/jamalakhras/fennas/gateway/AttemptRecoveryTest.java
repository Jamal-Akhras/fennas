package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AttemptRecoveryTest {
    private static final String REQUEST = """
            {"model":"model","max_tokens":10,"stream":true,"messages":[{"role":"user","content":"test"}],
             "tools":[{"type":"function","function":{"name":"lookup","parameters":{"type":"object"}}}]}
            """;
    private static final StreamTarget DISCARD = new StreamTarget() {
        @Override
        public void open(Map<String, String> headers) {}

        @Override
        public void write(byte[] event) {}
    };

    @TempDir
    Path folder;

    @Test
    void duplicateDuringCallAndAfterLostResponseCannotDispatchOrReserveAgain() throws Exception {
        var random = new SecureRandom();
        ApiKey a = ApiKey.generate(random);
        ApiKey b = ApiKey.generate(random);
        var auditKeys = AuditKeys.generate(random);
        var env = Map.of("SIGN", auditKeys.signingKey(), "HMAC", auditKeys.hmacKey());
        String callerId = UUID.randomUUID().toString();
        String original = UUID.randomUUID().toString();
        var headers = Map.of(
                AttemptHeaders.REQUEST_ID,
                callerId,
                AttemptHeaders.IDEMPOTENCY_KEY,
                "operation-1",
                "X-User",
                "operator");
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            provider.respond(
                    200, "data: {\"usage\":{\"prompt_tokens\":0,\"completion_tokens\":2}}\n\ndata: [DONE]\n\n");
            Path config = Files.writeString(folder.resolve("fennas.yaml"), """
                    providers:
                      local: {format: openai, baseUrl: "%s/v1"}
                    models:
                      model:
                        provider: local
                        upstream: real
                        price: {input: 0, output: 1000, cacheRead: 0, cacheWrite: 0}
                        maxOutputTokens: {default: 10, cap: 10}
                    tenants:
                      a: {models: [model], userHeader: X-User, showCosts: true, budget: {limit: 1, period: daily}}
                      b: {models: [model], userHeader: X-User, showCosts: true, budget: {limit: 1, period: daily}}
                    keys:
                      - {id: %s, tenant: a, sha256: %s}
                      - {id: %s, tenant: b, sha256: %s}
                    audit:
                      mode: sync
                      directory: audit
                      publicKey: %s
                      signingKey: ${env:SIGN}
                      hmacKey: ${env:HMAC}
                    """.formatted(
                            provider.baseUrl(), a.id(), a.sha256(), b.id(), b.sha256(), auditKeys.publicKey()));
            try (Gateway gateway = TestGateway.start(config, env::get, http, Clock.systemUTC())) {
                CountDownLatch opened = new CountDownLatch(1);
                CountDownLatch disconnect = new CountDownLatch(1);
                var first = pool.submit(() -> post(gateway, a, original, REQUEST, headers, new StreamTarget() {
                    @Override
                    public void open(Map<String, String> responseHeaders) throws IOException {
                        opened.countDown();
                        try {
                            if (!disconnect.await(15, TimeUnit.SECONDS)) throw new IOException("test timed out");
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        throw new IOException("client disconnected");
                    }

                    @Override
                    public void write(byte[] event) {}
                }));
                try {
                    assertThat(opened.await(15, TimeUnit.SECONDS)).isTrue();
                    var replay = post(gateway, a, UUID.randomUUID().toString(), REQUEST, headers, DISCARD)
                            .orElseThrow();
                    assertThat(replay.status()).isEqualTo(202);
                    assertThat(replay.headers().get("Location")).endsWith(original);
                    assertThatThrownBy(() ->
                                    post(gateway, a, UUID.randomUUID().toString(), REQUEST + " ", headers, DISCARD))
                            .isInstanceOfSatisfying(
                                    GatewayException.class,
                                    e -> assertThat(e.code()).isEqualTo("attempt_conflict"));
                    Budget budget = Objects.requireNonNull(
                            Objects.requireNonNull(gateway.config().tenants().get("a"))
                                    .budget());
                    assertThat(gateway.budgetStore().reserved("a", budget).nanos())
                            .isEqualTo(10_000_000L);
                    assertThat(provider.received()).hasSize(1);
                    assertThat(provider.received().getFirst().headers().keySet())
                            .noneMatch(k -> k.equalsIgnoreCase(AttemptHeaders.REQUEST_ID)
                                    || k.equalsIgnoreCase(AttemptHeaders.IDEMPOTENCY_KEY)
                                    || k.equalsIgnoreCase("X-User"));
                } finally {
                    disconnect.countDown();
                }
                first.get(15, TimeUnit.SECONDS);
            }
            try (Gateway restarted = TestGateway.start(config, env::get, http, Clock.systemUTC())) {
                var replay = post(restarted, a, UUID.randomUUID().toString(), REQUEST, headers, DISCARD)
                        .orElseThrow();
                assertThat(replay.status()).isEqualTo(200);
                assertThat(replay.headers().get("Location")).endsWith(original);
                Budget budget = Objects.requireNonNull(
                        Objects.requireNonNull(restarted.config().tenants().get("a"))
                                .budget());
                assertThat(restarted.budgetStore().spent("a", budget).nanos()).isEqualTo(10_000_000L);
                assertThat(restarted.budgetStore().reserved("a", budget).nanos())
                        .isZero();
                assertThat(provider.received()).hasSize(1);
                post(restarted, b, UUID.randomUUID().toString(), REQUEST, headers, DISCARD);
                assertThat(provider.received()).hasSize(2);
                var ledger = Objects.requireNonNull(restarted.receiptAudit());
                var lost = ledger.findAttempt("a", UUID.fromString(callerId))
                        .orElseThrow()
                        .evidence();
                assertThat(lost.dispatch()).isEqualTo(AttemptEvidence.Dispatch.DISPATCHED);
                assertThat(lost.accounting()).isEqualTo(AttemptEvidence.Accounting.CONSERVATIVE);
                assertThat(Objects.requireNonNull(lost.charge()).nanos()).isEqualTo(10_000_000L);
                assertThat(Objects.requireNonNull(lost.released()).nanos()).isZero();
                assertThat(ledger.findAttempt("b", UUID.fromString(callerId))
                                .orElseThrow()
                                .attempt()
                                .traceId())
                        .isNotEqualTo(original);

                String simple = "{\"model\":\"model\",\"max_tokens\":10,\"messages\":[]}";
                UUID estimateId = UUID.randomUUID();
                post(
                        restarted,
                        a,
                        UUID.randomUUID().toString(),
                        simple,
                        Map.of(AttemptHeaders.REQUEST_ID, estimateId.toString(), Gateway.DRY_RUN_HEADER, "true"),
                        DISCARD);
                var estimate = ledger.findAttempt("a", estimateId).orElseThrow().evidence();
                assertThat(estimate.admission()).isEqualTo(AttemptEvidence.Admission.ESTIMATE);
                assertThat(estimate.dispatch()).isEqualTo(AttemptEvidence.Dispatch.NOT_DISPATCHED);
                assertThat(Objects.requireNonNull(estimate.estimate()).nanos()).isEqualTo(10_000_000L);
                assertThat(estimate.reserved()).isNull();
                assertThat(Objects.requireNonNull(estimate.charge()).nanos()).isZero();
                assertThat(provider.received()).hasSize(2);

                UUID throttledId = UUID.randomUUID();
                provider.respond(429, "{}");
                assertThatThrownBy(() -> post(
                                restarted,
                                a,
                                UUID.randomUUID().toString(),
                                simple,
                                Map.of(
                                        AttemptHeaders.REQUEST_ID,
                                        throttledId.toString(),
                                        AttemptHeaders.IDEMPOTENCY_KEY,
                                        "throttle"),
                                DISCARD))
                        .isInstanceOfSatisfying(
                                GatewayException.class,
                                e -> assertThat(e.code()).isEqualTo("provider_rate_limited"));
                var throttle =
                        ledger.findAttempt("a", throttledId).orElseThrow().evidence();
                assertThat(throttle.dispatch()).isEqualTo(AttemptEvidence.Dispatch.DISPATCHED);
                assertThat(throttle.failure()).isEqualTo("provider_rate_limited");
                assertThat(Objects.requireNonNull(throttle.charge()).nanos()).isZero();
                assertThat(provider.received()).hasSize(3);

                Files.writeString(config, Files.readString(config).replace("limit: 1,", "limit: 0.001,"));
                restarted.reload();
                UUID deniedId = UUID.randomUUID();
                assertThatThrownBy(() -> post(
                                restarted,
                                a,
                                UUID.randomUUID().toString(),
                                simple,
                                Map.of(AttemptHeaders.REQUEST_ID, deniedId.toString()),
                                DISCARD))
                        .isInstanceOfSatisfying(
                                GatewayException.class,
                                e -> assertThat(e.code()).isEqualTo("budget_exceeded"));
                var denial = ledger.findAttempt("a", deniedId).orElseThrow();
                assertThat(denial.evidence().dispatch()).isEqualTo(AttemptEvidence.Dispatch.NOT_DISPATCHED);
                assertThat(denial.evidence().failure()).isEqualTo("budget_exceeded");
                assertThat(Objects.requireNonNull(denial.evidence().charge()).nanos())
                        .isZero();
                assertThat(provider.received()).hasSize(3);
            }
        }
    }

    private static Optional<Gateway.Result> post(
            Gateway gateway, ApiKey key, String trace, String body, Map<String, String> headers, StreamTarget output) {
        return gateway.complete(
                trace,
                WireFormat.OPENAI,
                Optional.of(key.value()),
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                headers::get,
                output);
    }
}
