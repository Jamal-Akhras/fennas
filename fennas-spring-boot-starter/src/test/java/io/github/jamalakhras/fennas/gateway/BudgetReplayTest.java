package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult.State;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.money.Usage;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.gateway.audit.AuditJson;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;

class BudgetReplayTest {

    private static final ApiKey KEY = ApiKey.generate(new SecureRandom());
    private static final AuditKeys.NewKeys AUDIT_KEYS = AuditKeys.generate(new SecureRandom());
    private static final Map<String, String> ENVIRONMENT =
            Map.of("FENNAS_AUDIT_SIGNING_KEY", AUDIT_KEYS.signingKey(), "FENNAS_AUDIT_HMAC_KEY", AUDIT_KEYS.hmacKey());
    private static final String TEN_TOKENS =
            "{\"choices\":[],\"usage\":{\"prompt_tokens\":0,\"completion_tokens\":10}}";

    private final FakeProvider provider = new FakeProvider();
    private final HttpClient http = ProviderClient.newHttpClient();

    @TempDir
    private Path directory;

    @AfterEach
    void stop() {
        provider.close();
        http.close();
    }

    private Gateway start() throws IOException {
        return start("total", Clock.systemUTC());
    }

    private Path config() {
        return directory.resolve("fennas.yaml");
    }

    private Gateway start(String period, Clock clock) throws IOException {
        Files.writeString(
                config(), """
                providers:
                  ollama: { format: openai, baseUrl: "%s/v1" }
                models:
                  metered-model:
                    provider: ollama
                    upstream: "qwen3:32b"
                    price: { input: 0, output: 1000, cacheRead: 0, cacheWrite: 0 }
                    maxOutputTokens: { default: 10, cap: 10 }
                tenants:
                  metered: { models: [metered-model], budget: { limit: 0.05, period: %s } }
                keys:
                  - { id: %s, tenant: metered, sha256: %s }
                audit:
                  mode: sync
                  directory: audit
                  publicKey: %s
                  signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
                  hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
                """.formatted(provider.baseUrl(), period, KEY.id(), KEY.sha256(), AUDIT_KEYS.publicKey()));
        return TestGateway.start(config(), ENVIRONMENT::get, http, clock);
    }

    private static Intent intent(String id, @Nullable String user) {
        return new Intent(
                id,
                Instant.now(),
                "metered",
                KEY.id(),
                WireFormat.OPENAI,
                "metered-model",
                "ollama",
                "qwen3:32b",
                null,
                "a".repeat(64),
                "b".repeat(64),
                List.of(),
                Decision.ALLOW,
                Money.of(new BigDecimal("0.05"), Currency.getInstance("USD")),
                null,
                user);
    }

    private static HttpStatus call(Gateway gateway) {
        return call(gateway, "trace-" + System.nanoTime(), null);
    }

    private static HttpStatus call(Gateway gateway, String traceId, @Nullable UUID requestId) {
        try {
            gateway.complete(
                    traceId,
                    WireFormat.OPENAI,
                    Optional.of(KEY.value()),
                    new ByteArrayInputStream(
                            "{\"model\":\"metered-model\",\"messages\":[]}".getBytes(StandardCharsets.UTF_8)),
                    name -> requestId != null && name.equals(AttemptHeaders.REQUEST_ID) ? requestId.toString() : null,
                    TestGateway.NOT_STREAMED);
            return HttpStatus.OK;
        } catch (GatewayException e) {
            return e.status();
        }
    }

    @Test
    void replacesTheChargeOnceForAdmissionAndReplay() throws Exception {
        provider.respond(200, TEN_TOKENS);
        String trace = UUID.randomUUID().toString();
        UUID increase = UUID.randomUUID();
        Currency usd = Currency.getInstance("USD");
        Money original = Money.of(new BigDecimal("0.01"), usd);
        Money increaseTo = Money.of(new BigDecimal("0.05"), usd);
        Money decreaseTo = Money.of(new BigDecimal("0.04"), usd);
        try (Gateway gateway = start()) {
            assertThat(call(gateway, trace, UUID.randomUUID())).isEqualTo(HttpStatus.OK);
            assertThat(gateway.adjustCharge("metered", trace, increase, original, increaseTo)
                            .state())
                    .isEqualTo(State.APPLIED);
            assertThat(call(gateway)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
        try (Gateway gateway = start()) {
            assertThat(gateway.adjustCharge("metered", trace, increase, original, increaseTo)
                            .state())
                    .isEqualTo(State.REPLAY);
            assertThat(call(gateway)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(gateway.adjustCharge("metered", trace, UUID.randomUUID(), increaseTo, decreaseTo)
                            .state())
                    .isEqualTo(State.APPLIED);
            assertThat(call(gateway)).isEqualTo(HttpStatus.OK);
            assertThat(call(gateway)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
        try (Gateway gateway = start()) {
            assertThat(call(gateway)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
    }

    @Test
    void usesTheOriginalUtcWindowDuringCorrectionAndRecount() throws Exception {
        provider.respond(200, TEN_TOKENS);
        String trace = UUID.randomUUID().toString();
        Currency usd = Currency.getInstance("USD");
        Money original = Money.of(new BigDecimal("0.01"), usd);
        Money corrected = Money.of(new BigDecimal("0.03"), usd);
        Clock firstDay = Clock.fixed(Instant.parse("2026-11-16T23:59:59Z"), ZoneOffset.UTC);
        Clock nextDay = Clock.fixed(Instant.parse("2026-11-17T00:00:00Z"), ZoneOffset.UTC);
        try (Gateway gateway = start("daily", firstDay)) {
            assertThat(call(gateway, trace, UUID.randomUUID())).isEqualTo(HttpStatus.OK);
        }
        try (Gateway gateway = start("daily", nextDay)) {
            assertThat(gateway.adjustCharge("metered", trace, UUID.randomUUID(), original, corrected)
                            .state())
                    .isEqualTo(State.APPLIED);
            assertThat(spent(gateway)).isEqualTo(new Money(0, usd));
            assertThat(call(gateway)).isEqualTo(HttpStatus.OK);
            assertThat(spent(gateway)).isEqualTo(original);

            Files.writeString(config(), Files.readString(config()).replace("period: daily", "period: total"));
            assertThat(gateway.reload().changed()).isTrue();
            assertThat(spent(gateway)).isEqualTo(original.plus(corrected));
        }
        try (Gateway gateway = start("total", nextDay)) {
            assertThat(spent(gateway)).isEqualTo(original.plus(corrected));
        }
    }

    @Test
    void competingCorrectionsApplyOnlyOneChangeToTheOriginalCharge() throws Exception {
        provider.respond(200, TEN_TOKENS);
        Currency usd = Currency.getInstance("USD");
        Money original = Money.of(new BigDecimal("0.01"), usd);
        Money lower = Money.of(new BigDecimal("0.005"), usd);
        Money higher = Money.of(new BigDecimal("0.02"), usd);
        String trace = UUID.randomUUID().toString();
        Money winner;
        try (Gateway gateway = start();
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(call(gateway, trace, UUID.randomUUID())).isEqualTo(HttpStatus.OK);
            var start = new CyclicBarrier(2);
            var first = workers.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return gateway.adjustCharge("metered", trace, UUID.randomUUID(), original, lower)
                        .state();
            });
            var second = workers.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return gateway.adjustCharge("metered", trace, UUID.randomUUID(), original, higher)
                        .state();
            });
            State firstState = first.get(20, TimeUnit.SECONDS);
            assertThat(List.of(firstState, second.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(State.APPLIED, State.CONFLICT);
            winner = firstState == State.APPLIED ? lower : higher;
            assertThat(spent(gateway)).isEqualTo(winner);
        }
        try (Gateway restarted = start()) {
            assertThat(spent(restarted)).isEqualTo(winner);
            assertThat(provider.received()).hasSize(1);
        }
    }

    private static Money spent(Gateway gateway) {
        var tenant = Objects.requireNonNull(gateway.config().tenants().get("metered"));
        Budget budget = Objects.requireNonNull(tenant.budget());
        return gateway.budgetStore().spent("metered", budget);
    }

    @Test
    void remembersWhatATenantSpentAcrossARestart() throws Exception {
        provider.respond(200, TEN_TOKENS);
        try (Gateway gateway = start()) {
            for (int i = 0; i < 4; i++) {
                assertThat(call(gateway)).isEqualTo(HttpStatus.OK);
            }
        }

        try (Gateway restarted = start()) {
            assertThat(call(restarted)).isEqualTo(HttpStatus.OK);
            assertThat(call(restarted)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
    }

    @Test
    void chargesTheFullReservationOfACallThatNeverFinished() throws Exception {
        try (Gateway gateway = start()) {
            assertThat(gateway.auditHealthy()).isTrue();
        }
        Intent unfinished = intent("crashed", null);
        Files.writeString(
                directory.resolve("audit").resolve("fennas-audit-00000099.jsonl"), AuditJson.write(unfinished) + "\n");
        provider.respond(200, TEN_TOKENS);

        try (Gateway restarted = start()) {
            assertThat(call(restarted)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
    }

    @Test
    void replaysAnAttributedIntentAndItsOutcomeForTheSameSpendAsAnUnattributedOne() throws Exception {
        for (String user : new String[] {null, "a91d" + "7".repeat(60)}) {
            try (Gateway gateway = start()) {
                assertThat(gateway.auditHealthy()).isTrue();
            }
            Intent finished = intent("finished", user);
            Outcome outcome = new Outcome(
                    "finished",
                    Instant.now(),
                    Outcome.Result.RESPONDED,
                    200,
                    new Usage(0, 40, 0, 0),
                    Money.of(new BigDecimal("0.04"), Currency.getInstance("USD")),
                    Duration.ofMillis(5),
                    "c".repeat(64));
            Path file = directory.resolve("audit").resolve("fennas-audit-00000099.jsonl");
            Files.writeString(file, AuditJson.write(finished) + "\n" + AuditJson.write(outcome) + "\n");
            provider.respond(200, TEN_TOKENS);

            try (Gateway restarted = start()) {
                assertThat(call(restarted)).isEqualTo(HttpStatus.OK);
                assertThat(call(restarted)).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            }
            try (var files = Files.list(directory.resolve("audit"))) {
                for (Path left : files.toList()) {
                    Files.delete(left);
                }
            }
        }
    }

    @Test
    void skipsALineTornByACrashButRefusesToStartOnAnUnreadableOne() throws Exception {
        try (Gateway gateway = start()) {
            assertThat(gateway.auditHealthy()).isTrue();
        }
        Path audit = directory.resolve("audit");
        Files.writeString(audit.resolve("fennas-audit-00000098.jsonl"), "{\"v\":1,\"type\":\"inte");
        try (Gateway restarted = start()) {
            assertThat(restarted.auditHealthy()).isTrue();
        }

        Files.writeString(audit.resolve("fennas-audit-00000097.jsonl"), "not json\n");
        assertThatThrownBy(this::start)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cannot be read; run audit verify");
        Files.delete(audit.resolve("fennas-audit-00000097.jsonl"));
        try (Gateway restarted = start()) {
            assertThat(restarted.auditHealthy()).isTrue();
        }
    }
}
