package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult;
import io.github.jamalakhras.fennas.core.audit.InclusionProof;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Currency;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class ReceiptsHttpTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String RECEIPTS = "/v1/receipts";
    private static final String PRIVATE_PROMPT = "This private prompt does not belong in a receipt.";
    private static final SecureRandom RANDOM = new SecureRandom();

    @TempDir
    Path directory;

    private final ApiKey firstInference = ApiKey.generate(RANDOM);
    private final ApiKey secondInference = ApiKey.generate(RANDOM);
    private final ApiKey firstReceipt = ApiKey.generate(RANDOM);
    private final ApiKey secondReceipt = ApiKey.generate(RANDOM);

    @Test
    void recoversSealedTenantOnlyEvidenceByBothIdsAfterRestartAndKeyRotation() throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient client = HttpClient.newHttpClient()) {
            provider.respond(200, GatewayTestSupport.QWEN_ANSWER);
            AuditKeys.NewKeys original = AuditKeys.generate(RANDOM);
            String id = UUID.randomUUID().toString();
            String firstTrace;
            String secondTrace;
            JsonNode correction;
            try (var app = start(provider, original, true, "--fennas.receipts.max-indexed-attempts=2")) {
                firstTrace = chat(client, app, firstInference, id);
                String path = RECEIPTS + "/by-request/" + id;
                var first = get(client, app, firstReceipt.value(), path);
                assertThat(first.statusCode()).isEqualTo(200);
                assertThat(first.headers().firstValue("Cache-Control")).contains("no-store");
                assertThat(first.body())
                        .contains(firstTrace, id)
                        .doesNotContain(PRIVATE_PROMPT, firstInference.value(), "retry-key-for-" + id);
                assertThat(get(client, app, secondReceipt.value(), path).statusCode())
                        .isEqualTo(404);
                assertThat(get(client, app, firstInference.value(), path).statusCode())
                        .isEqualTo(401);
                assertThat(get(client, app, "not-a-tenant-key", path).statusCode())
                        .isEqualTo(401);
                assertThat(get(client, app, firstReceipt.value(), Endpoints.OPENAI_MODELS)
                                .statusCode())
                        .isEqualTo(401);
                assertThat(adjust(app, firstTrace, 30_000, 20_000).state())
                        .isEqualTo(ChargeAdjustmentResult.State.APPLIED);
                correction = JSON.readTree(
                                get(client, app, firstReceipt.value(), path).body())
                        .path("adjustment");
                verify(correction, original.publicKey());
                assertThat(correction.path("record").path("id").asString()).isEqualTo(firstTrace);
                assertThat(correction.path("record").path("tenant").asString()).isEqualTo("first");
                secondTrace = chat(client, app, secondInference, id);
                var atCapacity =
                        sendChat(client, app, firstInference, UUID.randomUUID().toString());
                assertThat(atCapacity.statusCode()).isEqualTo(503);
            }

            AuditKeys.NewKeys rotated = AuditKeys.generate(RANDOM);
            try (var app = startWithPreviousKey(provider, rotated, true, original.publicKey())) {
                var first = get(client, app, firstReceipt.value(), RECEIPTS + "/by-trace/" + firstTrace);
                assertThat(first.statusCode()).isEqualTo(200);
                assertThat(first.body())
                        .doesNotContain(secondTrace, PRIVATE_PROMPT, "requestFingerprint", "idempotencyTag");
                JsonNode receipt = JSON.readTree(first.body());
                assertThat(receipt.path("schema_version").asInt()).isEqualTo(1);
                assertThat(receipt.path("recovered").asBoolean()).isTrue();
                verify(receipt.path("intent"), original.publicKey());
                verify(receipt.path("latest"), original.publicKey());
                JsonNode evidence = receipt.path("latest").path("record").path("evidence");
                assertThat(evidence.path("result").asString()).isEqualTo("SUCCESS");
                assertThat(new BigDecimal(evidence.path("charge").path("amount").asString()))
                        .isEqualByComparingTo("0.000030000");
                assertThat(evidence.path("charge").path("currency").asString()).isEqualTo("USD");
                JsonNode latestRecord = receipt.path("latest").path("record");
                assertThat(receipt.path("audit_intent").path("leaf_hash").asString())
                        .isEqualTo(latestRecord.path("intentHash").asString());
                JsonNode auditOutcome = receipt.path("audit_outcome");
                assertThat(auditOutcome.path("leaf_hash").asString())
                        .isEqualTo(latestRecord.path("outcomeHash").asString());
                assertThat(auditOutcome.path("seal_state").asString()).isEqualTo("sealed");
                assertThat(auditOutcome.path("proof").has("encoding")).isFalse();
                assertThat(receipt.path("adjustment")).isEqualTo(correction);
                verify(receipt.path("adjustment"), original.publicKey());
                assertThat(correction.path("record").path("originalOutcomeHash").asString())
                        .isEqualTo(latestRecord.path("outcomeHash").asString());
                assertThat(adjust(app, firstTrace, 20_000, 10_000).state())
                        .isEqualTo(ChargeAdjustmentResult.State.APPLIED);
                var adjusted = batch(client, app, firstReceipt, "{\"lookups\":[{\"request_id\":\"" + id + "\"}]}");
                assertThat(adjusted.statusCode()).isEqualTo(200);
                var latest =
                        JSON.readTree(adjusted.body()).path("results").get(0).path("receipt");
                assertThat(latest.path("latest")).isEqualTo(receipt.path("latest"));
                var nextCorrection = latest.path("adjustment");
                verify(nextCorrection, rotated.publicKey());
                assertThat(nextCorrection
                                .path("record")
                                .path("previousAdjustmentHash")
                                .asString())
                        .isEqualTo(correction.path("proof").path("leafHash").asString());
                assertThat(new BigDecimal(nextCorrection
                                .path("record")
                                .path("correctedTotal")
                                .path("amount")
                                .asString()))
                        .isEqualByComparingTo("0.000010000");

                var second = get(client, app, secondReceipt.value(), RECEIPTS + "/by-request/" + id);
                assertThat(second.statusCode()).isEqualTo(200);
                assertThat(second.body()).contains(secondTrace).doesNotContain(firstTrace);
                var foreign = get(client, app, secondReceipt.value(), RECEIPTS + "/by-trace/" + firstTrace);
                var unknown = get(client, app, secondReceipt.value(), RECEIPTS + "/by-trace/" + UUID.randomUUID());
                assertThat(foreign.statusCode()).isEqualTo(404);
                assertThat(foreign.body()).isEqualTo(unknown.body()).contains("receipt_not_found");

                var batch = batch(client, app, secondReceipt, """
                        {"lookups":[{"request_id":"%s"},{"trace_id":"%s"},{"trace_id":"%s"}]}
                        """.formatted(id, firstTrace, secondTrace));
                assertThat(batch.statusCode()).isEqualTo(200);
                var results = JSON.readTree(batch.body()).path("results");
                assertThat(results.size()).isEqualTo(3);
                assertThat(results.get(0).path("receipt")).isEqualTo(JSON.readTree(second.body()));
                assertThat(results.get(1).path("status").asString()).isEqualTo("not_found");
                assertThat(results.get(2).path("receipt")).isEqualTo(JSON.readTree(second.body()));
            }
            try (var app = startWithPreviousKey(
                    provider,
                    rotated,
                    true,
                    original.publicKey(),
                    "--fennas.receipts.lookup-retention=PT0.000000001S")) {
                var expired = get(client, app, firstReceipt.value(), RECEIPTS + "/by-request/" + id);
                assertThat(expired.statusCode()).isEqualTo(410);
                assertThat(expired.body()).contains("receipt_expired").doesNotContain(firstTrace, "proof");
                var foreign = get(client, app, firstReceipt.value(), RECEIPTS + "/by-trace/" + secondTrace);
                assertThat(foreign.statusCode()).isEqualTo(404);
                var batch = batch(client, app, firstReceipt, """
                        {"lookups":[{"request_id":"%s"},{"trace_id":"%s"},{"trace_id":"%s"},{"request_id":"%s"}]}
                        """.formatted(id, secondTrace, firstTrace, id));
                var results = JSON.readTree(batch.body()).path("results");
                assertThat(results.get(0).path("status").asString()).isEqualTo("expired");
                assertThat(results.get(0).path("receipt").isNull()).isTrue();
                assertThat(results.get(1).path("status").asString()).isEqualTo("not_found");
                assertThat(results.get(2)).isEqualTo(results.get(0));
                assertThat(results.get(3)).isEqualTo(results.get(0));
            }
            assertThat(provider.received()).hasSize(2);
        }
    }

    @Test
    void boundsBatchAndDoesNotClaimMissingEvidenceMeansNoDispatch() throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient client = HttpClient.newHttpClient();
                var app = start(provider, AuditKeys.generate(RANDOM), false)) {
            var missing = get(client, app, firstReceipt.value(), RECEIPTS + "/by-request/" + UUID.randomUUID());
            assertThat(missing.statusCode()).isEqualTo(503);
            assertThat(missing.body()).contains("receipt_unavailable").doesNotContain("not dispatched");
            String lookup = "{\"request_id\":\"" + UUID.randomUUID() + "\"}";
            String tooMany = "{\"lookups\":[" + String.join(",", Collections.nCopies(101, lookup)) + "]}";
            assertThat(batch(client, app, firstReceipt, tooMany).statusCode()).isEqualTo(400);
            assertThat(batch(client, app, firstReceipt, " ".repeat(16 * 1024 + 1))
                            .statusCode())
                    .isEqualTo(413);
            assertThat(batch(client, app, firstReceipt, "{\"lookups\":[]} {}").statusCode())
                    .isEqualTo(400);
            assertThat(get(client, app, firstReceipt.value(), RECEIPTS + "/by-trace/1-1-1-1-1")
                            .statusCode())
                    .isEqualTo(400);
        }
    }

    @Test
    void retentionExpiresAtTheConfiguredBoundary() {
        Instant claimedAt = Instant.parse("2026-12-15T18:00:00Z");
        ReceiptProperties properties = new ReceiptProperties(Duration.ofHours(1), null);
        assertThat(properties.expired(claimedAt, claimedAt.plusSeconds(3599).plusNanos(999_999_999)))
                .isFalse();
        assertThat(properties.expired(claimedAt, claimedAt.plusSeconds(3600))).isTrue();
        assertThat(new ReceiptProperties(null, null).expired(claimedAt, claimedAt.plusSeconds(3601)))
                .isFalse();
    }

    private ConfigurableApplicationContext start(
            FakeProvider provider, AuditKeys.NewKeys keys, boolean audit, String... options) throws Exception {
        return startWithPreviousKey(provider, keys, audit, null, options);
    }

    private ConfigurableApplicationContext startWithPreviousKey(
            FakeProvider provider,
            AuditKeys.NewKeys keys,
            boolean audit,
            @Nullable String previousKey,
            String... options)
            throws Exception {
        Path config = Files.writeString(
                directory.resolve("fennas.yaml"),
                """
                providers:
                  local: { format: openai, baseUrl: "%s/v1", region: local }
                models:
                  qwen3:
                    provider: local
                    upstream: "qwen3:32b"
                    price: { input: 3, output: 15, cacheRead: 0, cacheWrite: 0 }
                tenants:
                  first: { models: [qwen3] }
                  second: { models: [qwen3] }
                keys:
                  - { id: %s, tenant: first, sha256: %s }
                  - { id: %s, tenant: second, sha256: %s }
                  - { id: %s, tenant: first, sha256: %s, scope: receipts }
                  - { id: %s, tenant: second, sha256: %s, scope: receipts }
                """.formatted(
                                        provider.baseUrl(),
                                        firstInference.id(),
                                        firstInference.sha256(),
                                        secondInference.id(),
                                        secondInference.sha256(),
                                        firstReceipt.id(),
                                        firstReceipt.sha256(),
                                        secondReceipt.id(),
                                        secondReceipt.sha256())
                        + (audit
                                ? """
                        audit:
                          mode: sync
                          directory: '%s'
                          publicKey: %s
                          signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
                          hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
                        """.formatted(directory.resolve("audit"), keys.publicKey())
                                : "audit: { mode: off }\n")
                        + (previousKey == null ? "" : "  trustedPreviousPublicKeys: ['" + previousKey + "']\n"));
        List<String> args = new ArrayList<>(List.of(
                "--spring.config.location=optional:classpath:/no-application-config/",
                "--server.port=0",
                "--management.metrics.use-global-registry=false",
                "--fennas.config=" + config,
                "--FENNAS_AUDIT_SIGNING_KEY=" + keys.signingKey(),
                "--FENNAS_AUDIT_HMAC_KEY=" + keys.hmacKey()));
        args.addAll(List.of(options));
        return new SpringApplicationBuilder(TestApplication.class).run(args.toArray(String[]::new));
    }

    private static void verify(JsonNode checkpoint, String publicKey) throws IOException {
        assertThat(checkpoint.path("seal_state").asString()).isEqualTo("sealed");
        InclusionProof proof = JSON.treeToValue(checkpoint.path("proof"), InclusionProof.class);
        JsonNode sealJson = checkpoint.path("seal");
        Seal seal = new Seal(
                sealJson.path("batch").asLong(),
                sealJson.path("records").asInt(),
                Instant.parse(sealJson.path("time").asString()),
                sealJson.path("previous").asString(),
                sealJson.path("root").asString(),
                sealJson.path("key_id").asString(),
                sealJson.path("hmac_key_id").asString(),
                sealJson.path("signature").asString());
        assertThat(proof.verifies()).isTrue();
        assertThat(proof.root()).isEqualTo(seal.root());
        assertThat(proof.size()).isEqualTo(seal.records());
        assertThat(seal.signedBy(AuditKeys.publicKey(publicKey))).isTrue();
        assertThat(Base64.getDecoder().decode(proof.encoding())).isEqualTo(encode(checkpoint.path("record")));
    }

    private static byte[] encode(JsonNode record) throws IOException {
        if (record.path("type").asString().equals("charge_adjustment")) {
            return encodeAdjustment(record);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            assertThat(record.path("v").asInt()).isEqualTo(5);
            assertThat(record.path("type").asString()).isEqualTo("attempt");
            out.writeByte(5);
            out.writeByte(4);
            text(out, record.path("id").asString());
            Instant time = Instant.parse(record.path("time").asString());
            out.writeLong(time.getEpochSecond());
            out.writeInt(time.getNano());
            text(out, record.path("tenant").asString());
            optionalText(out, record.path("requestId"));
            text(out, record.path("endpoint").asString());
            out.writeBoolean(record.path("dryRun").asBoolean());
            out.writeInt(record.path("sequence").asInt());
            JsonNode evidence = record.path("evidence");
            for (String field : List.of("admission", "dispatch", "result", "accounting")) {
                text(out, evidence.path(field).asString());
            }
            optionalText(out, evidence.path("failure"));
            for (String field : List.of("estimate", "reserved", "released", "charge")) {
                JsonNode amount = evidence.path(field);
                out.writeBoolean(!amount.isNull());
                if (!amount.isNull()) {
                    money(out, amount);
                }
            }
            optionalText(out, evidence.path("window"));
            optionalText(out, evidence.path("period"));
            optionalText(out, record.path("requestCommitment"));
            optionalText(out, record.path("claimCommitment"));
            optionalText(out, record.path("intentHash"));
            optionalText(out, record.path("outcomeHash"));
        }
        return bytes.toByteArray();
    }

    private static byte[] encodeAdjustment(JsonNode record) throws IOException {
        assertThat(record.path("v").asInt()).isEqualTo(6);
        assertThat(record.path("reason").asString()).isEqualTo("RECONCILIATION");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(6);
            out.writeByte(5);
            text(out, record.path("id").asString());
            instant(out, record.path("time"));
            text(out, record.path("tenant").asString());
            text(out, record.path("adjustmentId").asString());
            instant(out, record.path("settledAt"));
            money(out, record.path("expectedCurrent"));
            money(out, record.path("correctedTotal"));
            out.write(HexFormat.of().parseHex(record.path("originalOutcomeHash").asString()));
            optionalText(out, record.path("previousAdjustmentHash"));
            text(out, record.path("reason").asString());
        }
        return bytes.toByteArray();
    }

    private static void instant(DataOutputStream out, JsonNode value) throws IOException {
        Instant time = Instant.parse(value.asString());
        out.writeLong(time.getEpochSecond());
        out.writeInt(time.getNano());
    }

    private static void money(DataOutputStream out, JsonNode amount) throws IOException {
        text(out, amount.path("currency").asString());
        out.writeLong(new BigDecimal(amount.path("amount").asString())
                .movePointRight(9)
                .longValueExact());
    }

    private static ChargeAdjustmentResult adjust(
            ConfigurableApplicationContext app, String traceId, long expected, long corrected) {
        Currency usd = Currency.getInstance("USD");
        return app.getBean(Gateway.class)
                .adjustCharge("first", traceId, UUID.randomUUID(), new Money(expected, usd), new Money(corrected, usd));
    }

    private static void optionalText(DataOutputStream out, JsonNode value) throws IOException {
        out.writeBoolean(value.isString());
        if (value.isString()) {
            text(out, value.asString());
        }
    }

    private static void text(DataOutputStream out, String value) throws IOException {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(utf8.length);
        out.write(utf8);
    }

    private static String chat(HttpClient client, ConfigurableApplicationContext app, ApiKey key, String id)
            throws Exception {
        var response = sendChat(client, app, key, id);
        assertThat(response.statusCode()).isEqualTo(200);
        return response.headers().firstValue(TraceIdFilter.HEADER).orElseThrow();
    }

    private static HttpResponse<String> sendChat(
            HttpClient client, ConfigurableApplicationContext app, ApiKey key, String id) throws Exception {
        var request = request(app, key.value(), Endpoints.OPENAI_CHAT)
                .header(AttemptHeaders.REQUEST_ID, id)
                .header(AttemptHeaders.IDEMPOTENCY_KEY, "retry-key-for-" + id)
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"model":"qwen3","messages":[{"role":"user","content":"%s"}]}
                        """.formatted(PRIVATE_PROMPT)))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(
            HttpClient client, ConfigurableApplicationContext app, String credential, String path) throws Exception {
        return client.send(request(app, credential, path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> batch(
            HttpClient client, ConfigurableApplicationContext app, ApiKey key, String body) throws Exception {
        var request = request(app, key.value(), RECEIPTS + "/batch")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpRequest.Builder request(ConfigurableApplicationContext app, String credential, String path) {
        int port = app.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + credential)
                .header("Content-Type", "application/json");
    }
}
