package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.gateway.audit.AuditDirectory;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.otel.bridge.OtelCurrentTraceContext;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import java.io.ByteArrayInputStream;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class DiagnosticPrivacyTest {

    private static final String SECRET = "sk-proj-" + "a1B2".repeat(12);
    private static final String EMAIL = "synthetic.patient@example.com";
    private static final ApiKey KEY = ApiKey.generate(new SecureRandom());
    private static final ApiKey MONITORED_KEY = ApiKey.generate(new SecureRandom());
    private static final AuditKeys.NewKeys AUDIT_KEYS = AuditKeys.generate(new SecureRandom());

    @TempDir
    private Path directory;

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final SdkTracerProvider tracerProvider = SdkTracerProvider.builder()
            .addSpanProcessor(SimpleSpanProcessor.create(spans))
            .build();

    @AfterEach
    void stopTracing() {
        tracerProvider.close();
    }

    private Gateway gateway(Path config, HttpClient http) {
        Map<String, String> environment = Map.of("SIGN", AUDIT_KEYS.signingKey(), "HMAC", AUDIT_KEYS.hmacKey());
        return FennasAutoConfiguration.start(
                ConfigFile.read(config),
                environment::get,
                new ProviderClient(http, 1_024 * 1_024),
                Clock.systemUTC(),
                1_000_000,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1),
                new OtelTracer(tracerProvider.get("privacy-test"), new OtelCurrentTraceContext(), event -> {}));
    }

    private record Rejected(WireFormat format, String fields, Map<String, String> headers, String code) {
        Rejected(WireFormat format, String fields) {
            this(format, fields, Map.of(), "policy_denied");
        }

        String body() {
            return "{\"model\":\"" + format.name().toLowerCase(java.util.Locale.ROOT) + "\",\"max_tokens\":8," + fields
                    + "}";
        }
    }

    private static List<Rejected> rejections() {
        var openai = WireFormat.OPENAI;
        var anthropic = WireFormat.ANTHROPIC;
        String tool = "\"tools\":[{\"type\":\"" + SECRET + "\"}]";
        String content = "\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"" + SECRET + "\"}]}]";
        return List.of(
                new Rejected(openai, "\"messages\":[],\"" + SECRET + "\":0"),
                new Rejected(anthropic, "\"messages\":[],\"" + EMAIL + "\":0"),
                new Rejected(openai, tool),
                new Rejected(anthropic, tool),
                new Rejected(openai, content),
                new Rejected(anthropic, content),
                new Rejected(anthropic, "\"system\":[{\"type\":\"" + SECRET + "\"}]"),
                new Rejected(
                        anthropic,
                        "\"messages\":[{\"content\":[{\"type\":\"tool_result\",\"content\":[{\"type\":\"" + SECRET
                                + "\"}]}]}]"),
                new Rejected(
                        anthropic,
                        "\"messages\":[{\"content\":[{\"type\":\"document\",\"source\":{\"type\":\"content\",\"content\":[{\"type\":\""
                                + SECRET + "\"}]}}]}]"),
                new Rejected(
                        anthropic,
                        "\"messages\":[{\"content\":[{\"type\":\"tool_addition\",\"tool\":{\"definition\":{\"type\":\""
                                + SECRET + "\"}}}]}]"),
                new Rejected(
                        anthropic,
                        "\"messages\":[{\"content\":[{\"type\":\"image\",\"source\":{\"type\":\"" + SECRET + "\"}}]}]"),
                new Rejected(
                        anthropic,
                        "\"messages\":[{\"content\":[{\"type\":\"document\",\"source\":{\"type\":\"" + SECRET
                                + "\"}}]}]"),
                new Rejected(anthropic, "\"messages\":[]", Map.of("anthropic-beta", SECRET), "policy_denied"),
                new Rejected(
                        anthropic,
                        "\"messages\":[]",
                        Map.of("anthropic-beta", "mcp-client-" + SECRET),
                        "policy_denied"),
                new Rejected(
                        openai, "\"messages\":[]", Map.of(Gateway.DATA_CLASS_HEADER, SECRET), "invalid_data_class"),
                new Rejected(openai, "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"" + SECRET + "\"}}]"),
                new Rejected(anthropic, "\"tools\":[{\"name\":\"" + SECRET + "\"}]"),
                new Rejected(
                        openai,
                        "\"messages\":[{\"content\":\"Hello\",\"" + SECRET + "\":{\"name\":\"" + EMAIL + "\"}}]"),
                new Rejected(openai, "\"messages\":[{\"content\":\"" + SECRET + "\"}]"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"sync", "async"})
    void keepsRejectedAndMonitoredDiagnosticsPrivateBeforeSigning(String mode, CapturedOutput output) throws Exception {
        SoftAssertions softly = new SoftAssertions();
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            Metrics.addRegistry(registry);
            try {
                Path config = config(provider, mode);
                try (Gateway gateway = gateway(config, http)) {
                    int index = 0;
                    for (Rejected rejected : rejections()) {
                        String id = "rejected-" + index++;
                        GatewayException error = catchThrowableOfType(
                                GatewayException.class,
                                () -> call(gateway, KEY, id, rejected.format(), rejected.body(), rejected.headers()));
                        softly.assertThat(error).as(id).isNotNull();
                        if (error != null) {
                            softly.assertThat(error.code()).as(id).isEqualTo(rejected.code());
                            softly.assertThat(error.getMessage()).as(id).doesNotContain(SECRET, EMAIL, "a1B2");
                        }
                    }
                    softly.assertThat(provider.received()).isEmpty();
                    provider.respond(200, "{\"choices\":[],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1}}");
                    call(
                            gateway,
                            MONITORED_KEY,
                            "monitored",
                            WireFormat.OPENAI,
                            "{\"model\":\"openai\",\"max_tokens\":8,\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\""
                                    + SECRET + "\"}}]}",
                            Map.of());
                    softly.assertThat(provider.received()).hasSize(1);
                }
                List<Intent> intents = new ArrayList<>();
                Path audit = directory.resolve("audit");
                AuditDirectory.records(audit, entry -> {
                    if (entry instanceof Intent intent) {
                        intents.add(intent);
                    }
                });
                softly.assertThat(intents).hasSize(rejections().size() + 1);
                for (Intent intent : intents) {
                    softly.assertThat(intent.toString()).as(intent.id()).doesNotContain(SECRET, EMAIL, "a1B2");
                    if (!intent.id().equals("monitored")) {
                        softly.assertThat(intent.decision()).isInstanceOf(Decision.Deny.class);
                        softly.assertThat(intent.reservation()).isNull();
                    } else {
                        softly.assertThat(intent.decision()).isEqualTo(Decision.ALLOW);
                        softly.assertThat(intent.steps())
                                .anyMatch(step -> step.monitored() && step.decision() instanceof Decision.Deny);
                    }
                }
                for (Path file : AuditDirectory.files(audit)) {
                    softly.assertThat(Files.readString(file)).doesNotContain(SECRET, EMAIL, "a1B2");
                }
                softly.assertThat(AuditDirectory.verify(audit, AuditKeys.publicKey(AUDIT_KEYS.publicKey()))
                                .intact())
                        .isTrue();
                softly.assertThat(output.getAll())
                        .contains("would have refused")
                        .doesNotContain(SECRET, EMAIL, "a1B2");
                softly.assertThat(spans.getFinishedSpanItems().toString()).doesNotContain(SECRET, EMAIL, "a1B2");
                softly.assertThat(registry.getMeters())
                        .allSatisfy(
                                meter -> assertThat(meter.getId().toString()).doesNotContain(SECRET, EMAIL, "a1B2"));
            } finally {
                Metrics.removeRegistry(registry);
                registry.close();
            }
        }
        softly.assertAll();
    }

    @Test
    void doesNotEchoMalformedJsonOrAnUnknownModel(CapturedOutput output) throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient();
                Gateway gateway = gateway(config(provider, "sync"), http)) {
            String duplicateKey = "{\"model\":\"openai\",\"" + SECRET + "\":0,\"" + SECRET + "\":1}";
            String unknownModel = "{\"model\":\"" + SECRET + "\",\"messages\":[]}";
            for (var entry : Map.of("invalid_request", duplicateKey, "model_not_found", unknownModel)
                    .entrySet()) {
                GatewayException error = catchThrowableOfType(
                        GatewayException.class,
                        () -> call(gateway, KEY, entry.getKey(), WireFormat.OPENAI, entry.getValue(), Map.of()));
                assertThat(error).isNotNull();
                assertThat(error.code()).isEqualTo(entry.getKey());
                assertThat(error.getMessage()).doesNotContain(SECRET, "a1B2");
                assertThat(error.getCause()).isNull();
            }
            assertThat(provider.received()).isEmpty();
            assertThat(output.getAll()).doesNotContain(SECRET, "a1B2");
            assertThat(spans.getFinishedSpanItems().toString()).doesNotContain(SECRET, "a1B2");
        }
    }

    @Test
    void keepsProviderErrorTextOutOfPersistentDiagnostics(CapturedOutput output) throws Exception {
        try (FakeProvider provider = new FakeProvider();
                HttpClient http = ProviderClient.newHttpClient()) {
            provider.respond(400, "{\"error\":{\"message\":\"invalid value " + SECRET + "\"}}");
            try (Gateway gateway = gateway(config(provider, "sync"), http)) {
                GatewayException error = catchThrowableOfType(
                        GatewayException.class,
                        () -> call(
                                gateway,
                                KEY,
                                "provider-error",
                                WireFormat.OPENAI,
                                "{\"model\":\"openai\",\"messages\":[]}",
                                Map.of()));
                assertThat(error).isNotNull();
                assertThat(error.code()).isEqualTo("provider_error");
                assertThat(error.getMessage()).contains(SECRET);
            }
            for (Path file : AuditDirectory.files(directory.resolve("audit"))) {
                assertThat(Files.readString(file)).doesNotContain(SECRET, "a1B2");
            }
            assertThat(output.getAll()).contains("answered with status 400").doesNotContain(SECRET, "a1B2");
            assertThat(spans.getFinishedSpanItems().toString()).doesNotContain(SECRET, "a1B2");
        }
    }

    @Test
    void verifiesHistoricalRecordsWithoutRewritingTheirDiagnostics() throws Exception {
        byte[] original;
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/audit/privacy-before-fix.jsonl"))) {
            original = input.readAllBytes();
        }
        Path file = Files.write(directory.resolve("fennas-audit-00000001.jsonl"), original);
        assertThat(new String(original, StandardCharsets.UTF_8)).contains(SECRET);
        assertThat(AuditDirectory.verify(
                                directory,
                                AuditKeys.publicKey("MCowBQYDK2VwAyEACS/a/1TCgEragAsHuAy22hGNGrUh9rciP47Qb1r/wOA="))
                        .intact())
                .isTrue();
        assertThat(Files.readAllBytes(file)).isEqualTo(original);
    }

    private static void call(
            Gateway gateway, ApiKey key, String id, WireFormat format, String body, Map<String, String> headers) {
        gateway.complete(
                id,
                format,
                Optional.of(key.value()),
                new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                headers::get,
                TestGateway.NOT_STREAMED);
    }

    private Path config(FakeProvider provider, String mode) throws Exception {
        return Files.writeString(directory.resolve("fennas.yaml"), """
                dataClasses: [internal]
                providers:
                  openai: {format: openai, baseUrl: "%1$s/v1", region: local}
                  anthropic: {format: anthropic, baseUrl: "%1$s", region: local}
                models:
                  openai: {provider: openai, upstream: real, price: free}
                  anthropic: {provider: anthropic, upstream: real, price: free}
                tenants:
                  private: {models: [openai, anthropic], dataClass: internal}
                  monitored: {models: [openai], dataClass: internal, policy: monitored}
                keys:
                  - {id: %2$s, tenant: private, sha256: %3$s}
                  - {id: %4$s, tenant: monitored, sha256: %5$s}
                policies:
                  default:
                    guards:
                      - {type: data-class, regions: {internal: [local]}}
                      - {type: tool-names, allow: [safe]}
                    redact: {email: [internal]}
                    refuse: {secret: [internal]}
                  monitored:
                    guards:
                      - {type: data-class, regions: {internal: [local]}}
                      - {type: tool-names, allow: [safe], mode: monitor}
                audit:
                  mode: %6$s
                  directory: audit
                  publicKey: %7$s
                  signingKey: ${env:SIGN}
                  hmacKey: ${env:HMAC}
                """.formatted(
                        provider.baseUrl(),
                        KEY.id(),
                        KEY.sha256(),
                        MONITORED_KEY.id(),
                        MONITORED_KEY.sha256(),
                        mode,
                        AUDIT_KEYS.publicKey()));
    }
}
