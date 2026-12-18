package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigEditTest {

    private static final ApiKey KEY = ApiKey.generate(new SecureRandom());

    private final HttpClient http = ProviderClient.newHttpClient();

    @TempDir
    private Path directory;

    private Path config;
    private byte[] handWritten;

    @AfterEach
    void stop() {
        http.close();
    }

    @BeforeEach
    void write() throws IOException {
        config = Files.writeString(directory.resolve("fennas.yaml"), """
                # written by hand
                providers:
                  ollama: { format: openai, baseUrl: "http://localhost:11434/v1" }
                models:
                  qwen3:
                    provider: ollama
                    upstream: "qwen3:8b"
                    price: free
                    maxOutputTokens: { default: 1024, cap: 4096 }
                tenants:
                  support-bot: { models: [qwen3] }
                keys:
                  - { id: %s, tenant: support-bot, sha256: %s }
                audit: { mode: off }
                """.formatted(KEY.id(), KEY.sha256()));
        handWritten = Files.readAllBytes(config);
    }

    private Gateway start() {
        return TestGateway.start(config, name -> null, http, Clock.systemUTC());
    }

    @SuppressWarnings("unchecked")
    private static ConfigOperation showCosts(boolean value) {
        return new ConfigOperation("show-costs", "tenants.support-bot.showCosts", document -> {
            Map<String, Object> tenants = (Map<String, Object>) Objects.requireNonNull(document.get("tenants"));
            Map<String, Object> tenant = (Map<String, Object>) Objects.requireNonNull(tenants.get("support-bot"));
            tenant.put("showCosts", value);
            return document;
        });
    }

    @SuppressWarnings("unchecked")
    private static ConfigOperation keyForGhost() {
        return new ConfigOperation("add-key", "keys", document -> {
            List<Object> keys = (List<Object>) Objects.requireNonNull(document.get("keys"));
            Map<String, Object> key = new LinkedHashMap<>();
            key.put("id", "ghost-key");
            key.put("tenant", "ghost");
            key.put("sha256", "b".repeat(64));
            keys.add(key);
            return document;
        });
    }

    private static ConfigOperation audited() {
        AuditKeys.NewKeys keys = AuditKeys.generate(new SecureRandom());
        return new ConfigOperation("audit", "audit", document -> {
            Map<String, Object> audit = new LinkedHashMap<>();
            audit.put("mode", "sync");
            audit.put("directory", "audit");
            audit.put("publicKey", keys.publicKey());
            audit.put("signingKey", "${env:FENNAS_AUDIT_SIGNING_KEY}");
            audit.put("hmacKey", "${env:FENNAS_AUDIT_HMAC_KEY}");
            document.put("audit", audit);
            return document;
        });
    }

    private static ConfigOperation currency() {
        return new ConfigOperation("currency", "currency", document -> {
            document.put("currency", "USD");
            return document;
        });
    }

    private static boolean showsCosts(Gateway gateway) {
        return Objects.requireNonNull(gateway.config().tenants().get("support-bot"))
                .showCosts();
    }

    private List<String> leftovers() throws IOException {
        try (var files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    private List<String> kept() throws IOException {
        try (var files = Files.list(directory.resolve("config-history"))) {
            return files.map(file -> file.getFileName().toString().replace(".yaml", ""))
                    .sorted()
                    .toList();
        }
    }

    private void assertUntouched(Gateway gateway, String version) throws IOException {
        assertThat(Files.readAllBytes(config)).isEqualTo(handWritten);
        assertThat(gateway.configVersion()).isEqualTo(version);
        assertThat(showsCosts(gateway)).isFalse();
    }

    private void assertNothingWritten(Gateway gateway, String version) throws IOException {
        assertUntouched(gateway, version);
        assertThat(leftovers()).containsExactly("fennas.yaml");
    }

    @Test
    void aChangeIsInTheFileAndInTheRunningConfig() throws Exception {
        try (Gateway gateway = start()) {
            String before = gateway.configVersion();

            Gateway.Reload reload = gateway.edit(before, List.of(showCosts(true)));

            assertThat(reload.changed()).isTrue();
            assertThat(reload.version()).isEqualTo(ConfigFile.read(config).version());
            assertThat(gateway.configVersion()).isEqualTo(reload.version()).isNotEqualTo(before);
            assertThat(showsCosts(gateway)).isTrue();
            assertThat(Files.readString(config)).startsWith(ConfigFile.NOTE).doesNotContain("written by hand");
        }
    }

    @Test
    void theFirstWriteKeepsTheHandWrittenFileAndASecondLeavesItAlone() throws Exception {
        try (Gateway gateway = start()) {
            gateway.edit(gateway.configVersion(), List.of(showCosts(true)));
            assertThat(Files.readAllBytes(ConfigFile.original(config))).isEqualTo(handWritten);

            gateway.edit(gateway.configVersion(), List.of(showCosts(false)));
            assertThat(Files.readAllBytes(ConfigFile.original(config))).isEqualTo(handWritten);
        }
    }

    @Test
    void historyHoldsEveryVersionThatRanWithTheBytesThatRan() throws Exception {
        try (Gateway gateway = start()) {
            String first = gateway.configVersion();
            gateway.edit(first, List.of(showCosts(true)));
            String second = gateway.configVersion();
            byte[] secondBytes = Files.readAllBytes(config);
            Path history = directory.resolve("config-history");

            assertThat(Files.readAllBytes(history.resolve(first + ".yaml"))).isEqualTo(handWritten);
            assertThat(Files.readAllBytes(history.resolve(second + ".yaml"))).isEqualTo(secondBytes);
            assertThat(history.toFile().list()).hasSize(2);

            gateway.edit(second, List.of(showCosts(false)));

            assertThat(history.toFile().list()).hasSize(3);
            assertThat(Files.readAllBytes(history.resolve(gateway.configVersion() + ".yaml")))
                    .isEqualTo(Files.readAllBytes(config));
        }
    }

    @Test
    void noTemporaryFileIsLeftBehind() throws Exception {
        try (Gateway gateway = start()) {
            gateway.edit(gateway.configVersion(), List.of(showCosts(true)));

            assertThat(leftovers())
                    .doesNotContain("fennas.yaml.tmp")
                    .noneMatch(name -> name.startsWith(".fennas-config-"));
        }
    }

    @Test
    void aWrongVersionIsRefusedAndNothingChanges() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            assertThatThrownBy(() -> gateway.edit("*", List.of(showCosts(true))))
                    .isInstanceOfSatisfying(EditRejected.class, e -> {
                        assertThat(e.code()).isEqualTo(EditRejected.CONFIG_CHANGED);
                        assertThat(e.getMessage())
                                .contains(version.substring(0, 12) + "…")
                                .contains("Read it again");
                    });

            assertNothingWritten(gateway, version);
        }
    }

    @Test
    void aFileChangedByHandAndNotReloadedIsRefusedAndNothingChanges() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();
            Files.writeString(config, Files.readString(config) + "# touched\n");
            byte[] touched = Files.readAllBytes(config);

            assertThatThrownBy(() -> gateway.edit(version, List.of(showCosts(true))))
                    .isInstanceOfSatisfying(EditRejected.class, e -> {
                        assertThat(e.code()).isEqualTo(EditRejected.CONFIG_CHANGED);
                        assertThat(e.getMessage()).contains("was changed and has not been reloaded");
                    });

            assertThat(Files.readAllBytes(config)).isEqualTo(touched);
            assertThat(gateway.configVersion()).isEqualTo(version);
            assertThat(leftovers()).containsExactly("fennas.yaml");
        }
    }

    @Test
    void aChangeThatMakesTheConfigInvalidWritesNothing() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            assertThatThrownBy(() -> gateway.edit(version, List.of(keyForGhost())))
                    .isInstanceOfSatisfying(
                            ReloadRejected.class, e -> assertThat(e.code()).isEqualTo(ReloadRejected.INVALID_CONFIG));

            assertNothingWritten(gateway, version);
        }
    }

    @Test
    void aChangeToTheAuditSettingsNeedsARestartAndWritesNothing() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            assertThatThrownBy(() -> gateway.edit(version, List.of(audited())))
                    .isInstanceOfSatisfying(
                            ReloadRejected.class, e -> assertThat(e.code()).isEqualTo(ReloadRejected.RESTART_REQUIRED));

            assertNothingWritten(gateway, version);
        }
    }

    @Test
    void aChangeThatChangesNothingWritesNothing() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            Gateway.Reload reload =
                    gateway.edit(version, List.of(new ConfigOperation("nothing", "tenants", document -> document)));

            assertThat(reload).isEqualTo(new Gateway.Reload(version, false));
            assertNothingWritten(gateway, version);
        }
    }

    @Test
    void anExceptionFromAnOperationReachesTheCallerAndWritesNothing() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();
            ConfigOperation failing = new ConfigOperation("fails", "tenants", document -> {
                throw new IllegalArgumentException("No such tenant");
            });

            assertThatThrownBy(() -> gateway.edit(version, List.of(showCosts(true), failing)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("No such tenant");

            assertNothingWritten(gateway, version);
        }
    }

    @Test
    void operationsRunInOrderAndAreWrittenOnce() throws Exception {
        try (Gateway gateway = start()) {
            gateway.edit(gateway.configVersion(), List.of(showCosts(false), showCosts(true)));

            assertThat(showsCosts(gateway)).isTrue();
            assertThat(directory.resolve("config-history").toFile().list()).hasSize(2);
        }
    }

    @Test
    void aHistoryFolderThatCannotBeMadeFailsTheWriteAndChangesNothing() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();
            Files.writeString(directory.resolve("config-history"), "in the way");

            assertThatThrownBy(() -> gateway.edit(version, List.of(showCosts(true))))
                    .isInstanceOfSatisfying(
                            EditRejected.class, e -> assertThat(e.code()).isEqualTo(EditRejected.WRITE_FAILED));

            assertUntouched(gateway, version);
            assertThat(leftovers()).doesNotContain("fennas.yaml.tmp");
        }
    }

    @Test
    void anUnwritableOriginalSnapshotFailsTheWriteAndChangesNothing() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();
            Path obstruction = Files.createDirectory(ConfigFile.original(config));
            Path held = Files.writeString(obstruction.resolve("held"), "x");

            assertThatThrownBy(() -> gateway.edit(version, List.of(showCosts(true))))
                    .isInstanceOfSatisfying(
                            EditRejected.class, e -> assertThat(e.code()).isEqualTo(EditRejected.WRITE_FAILED));

            assertUntouched(gateway, version);
            assertThat(Files.readString(held)).isEqualTo("x");
            assertThat(leftovers()).noneMatch(name -> name.startsWith(".fennas-config-"));
        }
    }

    @Test
    void twoEditsWithTheSameVersionLetOneThrough() throws Exception {
        try (Gateway gateway = start();
                ExecutorService threads = Executors.newFixedThreadPool(2)) {
            String version = gateway.configVersion();
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Gateway.Reload>> edits = new ArrayList<>();
            for (ConfigOperation operation : List.of(showCosts(true), currency())) {
                edits.add(threads.submit(() -> {
                    go.await();
                    return gateway.edit(version, List.of(operation));
                }));
            }
            go.countDown();

            int succeeded = 0;
            int refused = 0;
            for (Future<Gateway.Reload> edit : edits) {
                try {
                    edit.get();
                    succeeded++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(EditRejected.class);
                    assertThat(((EditRejected) Objects.requireNonNull(e.getCause())).code())
                            .isEqualTo(EditRejected.CONFIG_CHANGED);
                    refused++;
                }
            }

            assertThat(succeeded).isEqualTo(1);
            assertThat(refused).isEqualTo(1);
        }
    }

    @Test
    void keepVersionWritesTheRunningVersionOnceAndNothingAfterAHandEdit() throws Exception {
        try (Gateway gateway = start()) {
            gateway.keepVersion();
            gateway.keepVersion();
            assertThat(kept()).containsExactly(gateway.configVersion());

            Files.writeString(config, Files.readString(config) + "# touched\n");
            gateway.keepVersion();

            assertThat(kept()).containsExactly(gateway.configVersion());
        }
    }

    @SuppressWarnings("unchecked")
    private static ConfigOperation defaultTokens(Object value) {
        return new ConfigOperation("default-tokens", "models.qwen3.maxOutputTokens.default", document -> {
            Map<String, Object> models = (Map<String, Object>) Objects.requireNonNull(document.get("models"));
            Map<String, Object> model = (Map<String, Object>) Objects.requireNonNull(models.get("qwen3"));
            Map<String, Object> tokens = (Map<String, Object>) Objects.requireNonNull(model.get("maxOutputTokens"));
            tokens.put("default", value);
            return document;
        });
    }

    @Test
    void aPreviewShowsTheChangeAndTheVersionTheWriteWouldGive() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            Gateway.Preview preview = gateway.preview(version, List.of(showCosts(true)));

            assertThat(preview.changed()).isTrue();
            assertThat(preview.version()).isNotEqualTo(version);
            assertThat(preview.before()).doesNotContain("showCosts");
            assertThat(preview.after()).contains("showCosts: true");
        }
    }

    @Test
    void aPreviewWritesNothingAndTheEditThatFollowsGivesTheVersionItShowed() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            Gateway.Preview preview = gateway.preview(version, List.of(showCosts(true)));

            assertNothingWritten(gateway, version);
            assertThat(gateway.edit(version, List.of(showCosts(true))).version())
                    .isEqualTo(preview.version());
        }
    }

    @Test
    void aPreviewWithAWrongVersionIsRefused() throws Exception {
        try (Gateway gateway = start()) {
            assertThatThrownBy(() -> gateway.preview("*", List.of(showCosts(true))))
                    .isInstanceOfSatisfying(
                            EditRejected.class, e -> assertThat(e.code()).isEqualTo(EditRejected.CONFIG_CHANGED));
        }
    }

    @Test
    void aPreviewOverAFileChangedByHandIsRefused() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();
            Files.writeString(config, Files.readString(config) + "# touched\n");

            assertThatThrownBy(() -> gateway.preview(version, List.of(showCosts(true))))
                    .isInstanceOfSatisfying(
                            EditRejected.class, e -> assertThat(e.code()).isEqualTo(EditRejected.CONFIG_CHANGED));
        }
    }

    @Test
    void aPreviewThatMakesTheConfigInvalidIsRefused() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            assertThatThrownBy(() -> gateway.preview(version, List.of(keyForGhost())))
                    .isInstanceOfSatisfying(
                            ReloadRejected.class, e -> assertThat(e.code()).isEqualTo(ReloadRejected.INVALID_CONFIG));
        }
    }

    @Test
    void aPreviewThatChangesTheAuditSettingsNeedsARestart() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            assertThatThrownBy(() -> gateway.preview(version, List.of(audited())))
                    .isInstanceOfSatisfying(
                            ReloadRejected.class, e -> assertThat(e.code()).isEqualTo(ReloadRejected.RESTART_REQUIRED));
        }
    }

    @Test
    void aPreviewThatChangesNothingKeepsTheRunningVersion() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            Gateway.Preview preview =
                    gateway.preview(version, List.of(new ConfigOperation("nothing", "tenants", document -> document)));

            assertThat(preview.changed()).isFalse();
            assertThat(preview.version()).isEqualTo(version);
            assertThat(preview.before()).isEqualTo(preview.after());
        }
    }

    @Test
    void aNumberThatIsTheSameInTheFileChangesNothingEvenWhenItsTypeDiffers() throws Exception {
        try (Gateway gateway = start()) {
            String version = gateway.configVersion();

            Gateway.Reload reload = gateway.edit(version, List.of(defaultTokens(new BigDecimal("1024"))));

            assertThat(reload).isEqualTo(new Gateway.Reload(version, false));
            assertNothingWritten(gateway, version);
        }
    }

    @Test
    void theFileStoreWritesNothingWhenTheFileIsNotTheExpectedVersion() throws Exception {
        start().close();
        FileConfigStore store = new FileConfigStore(config);

        boolean replaced = store.replace("c".repeat(64), "d".repeat(64), new byte[] {1});

        assertThat(replaced).isFalse();
        assertThat(Files.readAllBytes(config)).isEqualTo(handWritten);
        assertThat(leftovers()).containsExactly("fennas.yaml");
    }
}
