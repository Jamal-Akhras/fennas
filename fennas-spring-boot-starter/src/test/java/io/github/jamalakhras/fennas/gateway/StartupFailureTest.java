package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.gateway.audit.JsonLinesAuditSink;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class StartupFailureTest {

    @TempDir
    Path directory;

    @Test
    void explainsAMissingConfigWithoutAStackTrace(CapturedOutput output) {
        Path missing = directory.resolve("missing.yaml");

        assertThatThrownBy(() -> start("fennas.config=" + missing))
                .hasStackTraceContaining(StartupException.class.getName());

        assertThat(output)
                .contains("APPLICATION FAILED TO START")
                .contains("No Fennas configuration at " + missing)
                .doesNotContain("Application run failed");
    }

    @Test
    void saysWhyTheAuditTrailCannotBeOpened(CapturedOutput output) throws Exception {
        AuditKeys.NewKeys keys = AuditKeys.generate(new SecureRandom());
        Path config = Files.writeString(directory.resolve("fennas.yaml"), """
                tenants: {}
                audit:
                  mode: sync
                  directory: audit
                  publicKey: %s
                  signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
                  hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
                """.formatted(keys.publicKey()));
        Path audit = directory.resolve("audit");

        JsonLinesAuditSink held = JsonLinesAuditSink.open(audit);
        try {
            assertThatThrownBy(() -> start(
                            "fennas.config=" + config,
                            "FENNAS_AUDIT_SIGNING_KEY=" + keys.signingKey(),
                            "FENNAS_AUDIT_HMAC_KEY=" + keys.hmacKey()))
                    .hasStackTraceContaining(StartupException.class.getName());
        } finally {
            held.close();
        }

        assertThat(output)
                .contains("APPLICATION FAILED TO START")
                .contains("Could not open the audit trail in " + audit
                        + ": Another Fennas is already writing to the audit directory " + audit);
    }

    private static void start(String... properties) {
        String[] args = Stream.of(properties).map(property -> "--" + property).toArray(String[]::new);
        new SpringApplicationBuilder(TestApplication.class)
                .properties("server.port=0", "management.server.port=0", "management.metrics.use-global-registry=false")
                .run(args)
                .close();
    }
}
