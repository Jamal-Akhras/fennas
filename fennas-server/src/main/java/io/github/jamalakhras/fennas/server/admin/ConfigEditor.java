package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.gateway.ConfigFile;
import io.github.jamalakhras.fennas.gateway.ConfigOperation;
import io.github.jamalakhras.fennas.gateway.Gateway;
import io.github.jamalakhras.fennas.gateway.GatewayProperties;
import io.github.jamalakhras.fennas.gateway.StartupException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class ConfigEditor {

    private static final Logger log = LoggerFactory.getLogger(ConfigEditor.class);
    private static final Pattern CONTROLS = Pattern.compile("\\r\\n|[\\p{Cc}\\p{Zl}\\p{Zp}]");

    private final Gateway gateway;
    private final Path config;
    private final boolean on;

    ConfigEditor(Gateway gateway, GatewayProperties properties, AdminProperties admin) {
        this.gateway = gateway;
        this.config = properties.config();
        this.on = admin.edits().equals("file");
        if (on) {
            requireWritable(config);
            gateway.keepVersion();
            log.info(
                    "The admin API may rewrite {}. Versions are kept in {}",
                    config,
                    config.toAbsolutePath().resolveSibling("config-history"));
        }
    }

    static void requireWritable(Path config) {
        if (!Files.isWritable(config)) {
            throw notWritable(config, "the file");
        }
        try {
            Files.delete(Files.createTempFile(config.toAbsolutePath().getParent(), "fennas-", ".tmp"));
        } catch (IOException | RuntimeException e) {
            throw notWritable(config, "the folder");
        }
    }

    private static StartupException notWritable(Path config, String what) {
        return new StartupException("FENNAS_ADMIN_EDITS=file lets the admin API rewrite " + config + ", and " + what
                + " is not writable. Make the config's folder writable, or remove FENNAS_ADMIN_EDITS");
    }

    boolean on() {
        return on;
    }

    boolean rewritten() {
        return Files.exists(ConfigFile.original(config));
    }

    Gateway.Reload reload() {
        synchronized (gateway) {
            Gateway.Reload reload = gateway.reload();
            if (on && reload.changed()) {
                gateway.keepVersion();
            }
            return reload;
        }
    }

    ConfigChange apply(AdminCaller caller, @Nullable String ifMatch, List<ConfigOperation> operations, boolean dryRun) {
        if (!on && !dryRun) {
            throw new EditsOff();
        }
        if (ifMatch == null || ifMatch.isBlank()) {
            throw new NoVersion();
        }
        String version = unquoted(ifMatch);
        synchronized (gateway) {
            Gateway.Preview preview = gateway.preview(version, operations);
            String diff = ConfigDiff.of(preview.before(), preview.after());
            if (dryRun || !preview.changed()) {
                return new ConfigChange(preview.version(), version, preview.changed(), diff);
            }
            Gateway.Reload reload = gateway.edit(version, operations);
            log.info(line(UUID.randomUUID().toString(), caller, version, reload.version(), operations));
            return new ConfigChange(reload.version(), version, true, diff);
        }
    }

    static String unquoted(String ifMatch) {
        String version = ifMatch.strip();
        if (version.length() >= 2 && version.startsWith("\"") && version.endsWith("\"")) {
            return version.substring(1, version.length() - 1);
        }
        return version;
    }

    static String line(String id, AdminCaller caller, String before, String after, List<ConfigOperation> operations) {
        String message = "Config change " + id + " by " + caller + ": version " + after + " replaces " + before + "; "
                + operations.stream()
                        .map(operation -> operation.name() + " " + operation.path())
                        .collect(Collectors.joining(", "));
        return CONTROLS.matcher(message).replaceAll(" ");
    }

    static final class EditsOff extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }

    static final class NoVersion extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }
}
