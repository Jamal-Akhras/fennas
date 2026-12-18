package io.github.jamalakhras.fennas.server.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.server.FennasServerApplication;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.github.jamalakhras.fennas.testsupport.TestPorts;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OperatorAutomationTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ADMIN = "operator-test-token-long-enough-for-the-fixture";

    @TempDir
    Path folder;

    @Test
    void commandsUseSeparateCredentialsAndTheAuthenticatedStopSealsTheTrail() throws Exception {
        ApiKey inference = ApiKey.generate(RANDOM);
        ApiKey receipts = ApiKey.generate(RANDOM);
        AuditKeys.NewKeys audit = AuditKeys.generate(RANDOM);
        Path directory = folder.resolve("audit");
        int adminPort = TestPorts.free();
        String adminUrl = "http://127.0.0.1:" + adminPort;
        try (FakeProvider provider = new FakeProvider();
                HttpClient client = HttpClient.newHttpClient()) {
            provider.respond(200, """
                    {"model":"example","choices":[{"index":0,"message":{"role":"assistant","content":"OK"}}],
                    "usage":{"prompt_tokens":1,"completion_tokens":1}}
                    """);
            Path config = Files.writeString(folder.resolve("fennas.yaml"), """
                    providers:
                      example: { format: openai, baseUrl: "%s/v1", region: local }
                    models:
                      example: { provider: example, upstream: example, price: free }
                    tenants:
                      tenant: { models: [example] }
                    keys:
                      - { id: %s, tenant: tenant, sha256: %s }
                      - { id: %s, tenant: tenant, sha256: %s, scope: receipts }
                    audit:
                      mode: sync
                      directory: '%s'
                      publicKey: %s
                      signingKey: ${env:TEST_AUDIT_SIGNING_KEY}
                      hmacKey: ${env:TEST_AUDIT_HMAC_KEY}
                    """.formatted(
                            provider.baseUrl(),
                            inference.id(),
                            inference.sha256(),
                            receipts.id(),
                            receipts.sha256(),
                            directory,
                            audit.publicKey()));
            Map<String, String> adminEnvironment = Map.of("FENNAS_ADMIN_TOKEN", ADMIN);
            Map<String, String> receiptEnvironment = Map.of("FENNAS_RECEIPT_KEY", receipts.value());
            try (var app = new SpringApplicationBuilder(FennasServerApplication.class)
                    .run(
                            "--server.port=0",
                            "--fennas.admin.port=" + adminPort,
                            "--fennas.admin.address=127.0.0.1",
                            "--fennas.admin.token=" + ADMIN,
                            "--fennas.config=" + config,
                            "--management.server.port=0",
                            "--TEST_AUDIT_SIGNING_KEY=" + audit.signingKey(),
                            "--TEST_AUDIT_HMAC_KEY=" + audit.hmacKey())) {
                int publicPort = app.getEnvironment().getRequiredProperty("local.server.port", Integer.class);
                String publicUrl = "http://127.0.0.1:" + publicPort;
                Result ready = invoke(adminEnvironment, "readiness", "--url", adminUrl);
                assertThat(ready.exit()).isZero();
                assertThat(ready.body().path("data").path("ready").asBoolean()).isTrue();
                assertThat(ready.body().path("data").path("receipts_enabled").asBoolean())
                        .isTrue();

                var wrongPort = invoke(adminEnvironment, "stop", "--url", publicUrl);
                assertThat(wrongPort.exit()).isEqualTo(1);
                assertThat(wrongPort.body().path("data").path("http_status").asInt())
                        .isEqualTo(404);
                var wrongScope = invoke(Map.of("FENNAS_ADMIN_TOKEN", receipts.value()), "stop", "--url", adminUrl);
                assertThat(wrongScope.body().path("code").asString()).isEqualTo("admin_unauthorized");
                assertThat(app.isActive()).isTrue();

                UUID requestId = UUID.randomUUID();
                var chat = client.send(
                        HttpRequest.newBuilder(URI.create(publicUrl + "/v1/chat/completions"))
                                .header("Authorization", "Bearer " + inference.value())
                                .header("Content-Type", "application/json")
                                .header("X-Fennas-Request-Id", requestId.toString())
                                .POST(HttpRequest.BodyPublishers.ofString("{\"model\":\"example\",\"messages\":[]}"))
                                .build(),
                        HttpResponse.BodyHandlers.discarding());
                assertThat(chat.statusCode()).isEqualTo(200);
                var receipt = invoke(
                        receiptEnvironment, "reconcile", "--url", publicUrl, "--request-id", requestId.toString());
                assertThat(receipt.exit()).isZero();
                assertThat(receipt.body()
                                .path("data")
                                .path("intent")
                                .path("record")
                                .path("requestId")
                                .asString())
                        .isEqualTo(requestId.toString());

                String traceId = chat.headers().firstValue("X-Fennas-Trace-Id").orElseThrow();
                var byTrace = invoke(receiptEnvironment, "reconcile", "--url", publicUrl, "--trace-id", traceId);
                assertThat(byTrace.exit()).isZero();
                assertThat(byTrace.body().path("data").path("intent").path("record"))
                        .isEqualTo(receipt.body().path("data").path("intent").path("record"));

                var stopped = invoke(adminEnvironment, "stop", "--url", adminUrl, "--timeout-seconds", "5");
                assertThat(stopped.exit()).isZero();
                assertThat(stopped.body().path("data").path("drained").asBoolean())
                        .isTrue();
                long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
                while (app.isActive() && System.nanoTime() < deadline) {
                    Thread.sleep(Duration.ofMillis(20));
                }
                assertThat(app.isActive()).isFalse();
            }
        }
        var verification =
                invoke(Map.of(), "audit", "verify", "--json", "--public-key", audit.publicKey(), directory.toString());
        assertThat(verification.exit()).isZero();
        assertThat(verification
                        .body()
                        .path("data")
                        .path("last_seal")
                        .path("batch")
                        .asLong())
                .isPositive();
    }

    private static Result invoke(Map<String, String> environment, String... args) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        var commands = new Commands(
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(OutputStream.nullOutputStream()),
                RANDOM,
                environment::get);
        int exit = commands.run(List.of(args));
        String text = output.toString(StandardCharsets.UTF_8);
        assertThat(text.lines()).hasSize(1);
        assertThat(text).doesNotContain(ADMIN);
        return new Result(exit, JSON.readTree(text));
    }

    private record Result(int exit, JsonNode body) {}
}
