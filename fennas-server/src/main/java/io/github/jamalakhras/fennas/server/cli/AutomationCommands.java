package io.github.jamalakhras.fennas.server.cli;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.audit.TrailVerifier;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.config.Names;
import io.github.jamalakhras.fennas.core.config.TenantKey;
import io.github.jamalakhras.fennas.gateway.audit.AuditDirectory;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class AutomationCommands {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> ONLINE = Set.of("readiness", "reconcile", "stop");
    private static final int MAX_RESPONSE_BYTES = 1 << 20;
    private static final int DEFAULT_DRAIN_SECONDS = 60;
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "[::1]", "::1");

    private final PrintStream out;
    private final SecureRandom random;
    private final Function<String, @Nullable String> environment;

    AutomationCommands(PrintStream out, SecureRandom random, Function<String, @Nullable String> environment) {
        this.out = out;
        this.random = random;
        this.environment = environment;
    }

    static boolean handles(List<String> args) {
        return !args.isEmpty()
                && (ONLINE.contains(args.getFirst())
                        || startsWith(args, "init", "--json")
                        || startsWith(args, "keys", "create", "--json")
                        || startsWith(args, "audit", "keys", "create", "--json")
                        || startsWith(args, "audit", "verify", "--json"));
    }

    int run(List<String> raw) {
        List<String> args =
                raw.stream().filter(value -> !value.equals("--json")).toList();
        String command = command(args);
        try {
            if (raw.size() - args.size() > 1) {
                throw new IllegalArgumentException();
            }
            return switch (command) {
                case "init" -> init(command, args.subList(1, args.size()));
                case "keys.create" ->
                    createKey(command, options(args.subList(2, args.size()), "--tenant", "--scope", "--out"));
                case "audit.keys.create" -> createAuditKeys(command, options(args.subList(3, args.size()), "--out"));
                case "audit.verify" -> verify(command, args);
                case "readiness", "reconcile", "stop" -> online(command, args.subList(1, args.size()));
                default -> error(command, "invalid_arguments", Commands.USAGE_ERROR);
            };
        } catch (IllegalArgumentException e) {
            return error(command, "invalid_arguments", Commands.USAGE_ERROR);
        } catch (FileAlreadyExistsException e) {
            return error(command, "file_exists", Commands.FAILED);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return error(command, "interrupted", Commands.FAILED);
        } catch (IOException | JacksonException e) {
            return error(
                    command, ONLINE.contains(command) ? "service_unavailable" : "file_unavailable", Commands.FAILED);
        }
    }

    private static String command(List<String> args) {
        if (args.isEmpty()) {
            return "unknown";
        }
        return switch (args.getFirst()) {
            case "init", "readiness", "reconcile", "stop" -> args.getFirst();
            case "keys" -> startsWith(args, "keys", "create") ? "keys.create" : "unknown";
            case "audit" ->
                startsWith(args, "audit", "keys", "create")
                        ? "audit.keys.create"
                        : startsWith(args, "audit", "verify") ? "audit.verify" : "unknown";
            default -> "unknown";
        };
    }

    private static boolean startsWith(List<String> args, String... prefix) {
        return args.size() >= prefix.length && args.subList(0, prefix.length).equals(List.of(prefix));
    }

    private int init(String command, List<String> args) throws IOException {
        if (args.size() > 1 || (!args.isEmpty() && args.getFirst().startsWith("--"))) {
            throw new IllegalArgumentException();
        }
        Path directory =
                Path.of(args.isEmpty() ? "" : args.getFirst()).toAbsolutePath().normalize();
        Init.Created created = Init.create(directory, random, true);
        return success(
                command,
                JSON.createObjectNode()
                        .put("config_file", created.config().toString())
                        .put("secrets_file", created.secrets().toString())
                        .put(
                                "tenant_key_file",
                                directory.resolve(Init.TENANT_KEY).toString())
                        .put("tenant", Init.TENANT)
                        .put("key_id", created.key().id()));
    }

    private int createKey(String command, Map<String, String> options) throws IOException {
        String tenant = required(options, "--tenant");
        Names.check("tenant", tenant);
        TenantKey.Scope scope = TenantKey.Scope.fromConfigName(options.getOrDefault("--scope", "inference"));
        Path output = file(options);
        ApiKey key = ApiKey.generate(random);
        Init.writePrivately(output, key.value() + "\n");
        return success(
                command,
                JSON.createObjectNode()
                        .put("key_file", output.toString())
                        .put("id", key.id())
                        .put("tenant", tenant)
                        .put("scope", scope.configName())
                        .put("sha256", key.sha256()));
    }

    private int createAuditKeys(String command, Map<String, String> options) throws IOException {
        Path output = file(options);
        AuditKeys.NewKeys keys = AuditKeys.generate(random);
        Init.writePrivately(
                output,
                "FENNAS_AUDIT_SIGNING_KEY=" + keys.signingKey() + "\nFENNAS_AUDIT_HMAC_KEY=" + keys.hmacKey() + "\n");
        return success(
                command,
                JSON.createObjectNode()
                        .put("secrets_file", output.toString())
                        .put("public_key", keys.publicKey())
                        .put("key_id", AuditKeys.keyId(AuditKeys.publicKey(keys.publicKey()))));
    }

    private int verify(String command, List<String> args) throws IOException {
        if (args.size() != 5 || !args.get(2).equals("--public-key")) {
            throw new IllegalArgumentException();
        }
        var key = AuditKeys.publicKey(args.get(3));
        Path directory = Path.of(args.get(4));
        if (!Files.isDirectory(directory)) {
            return error(command, "trail_not_found", Commands.FAILED);
        }
        TrailVerifier.Report report = AuditDirectory.verify(directory, key);
        ObjectNode data = JSON.createObjectNode()
                .put("intact", report.intact())
                .put("records", report.records())
                .put("batches", report.batches())
                .put("failure_count", report.failures().size())
                .put("warning_count", report.warnings().size())
                .put("key_id", AuditKeys.keyId(key));
        Seal last = report.lastSeal();
        if (last != null) {
            data.putObject("last_seal")
                    .put("batch", last.batch())
                    .put("time", last.time().toString())
                    .put("root", last.root())
                    .put("key_id", last.key());
        }
        return report.intact()
                ? success(command, data)
                : result(command, "failed", "trail_invalid", data, Commands.FAILED);
    }

    private int online(String command, List<String> arguments) throws IOException, InterruptedException {
        Map<String, String> options = switch (command) {
            case "readiness" -> options(arguments, "--url");
            case "stop" -> options(arguments, "--url", "--timeout-seconds");
            default -> options(arguments, "--url", "--request-id", "--trace-id", "--key-file");
        };
        URI origin = origin(required(options, "--url"));
        String path;
        String method = "GET";
        int requestTimeout = 15;
        String name = "FENNAS_ADMIN_TOKEN";
        if (command.equals("stop")) {
            int seconds = Integer.parseInt(
                    options.getOrDefault("--timeout-seconds", Integer.toString(DEFAULT_DRAIN_SECONDS)));
            if (seconds < 1 || seconds > 300) {
                throw new IllegalArgumentException();
            }
            method = "POST";
            path = "/admin/v1/operations/stop?timeoutSeconds=" + seconds;
            requestTimeout = seconds + 15;
        } else if (command.equals("reconcile")) {
            path = receiptPath(options);
            name = "FENNAS_RECEIPT_KEY";
        } else {
            path = "/admin/v1/operations/readiness";
        }
        String keyFile = options.get("--key-file");
        @Nullable String credential;
        try {
            credential = keyFile == null
                    ? environment.apply(name)
                    : Files.readString(Path.of(keyFile)).strip();
        } catch (IOException e) {
            return error(command, "credential_unavailable", Commands.USAGE_ERROR);
        }
        if (credential == null || credential.isBlank()) {
            return error(command, "credential_missing", Commands.USAGE_ERROR);
        }
        return send(command, origin.resolve(path), method, requestTimeout, credential);
    }

    private int send(String command, URI uri, String method, int timeout, String credential)
            throws IOException, InterruptedException {
        Duration wait = Duration.ofSeconds(timeout);
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(wait)
                .header("Authorization", "Bearer " + credential)
                .header("Accept", "application/json")
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .proxy(ProxySelector.of(null))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()) {
            long deadline = System.nanoTime() + wait.toNanos();
            var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            byte[] bytes = readBounded(response.body(), deadline);
            if (bytes.length > MAX_RESPONSE_BYTES) {
                return error(command, "response_too_large", Commands.FAILED);
            }
            return onlineResult(command, response.statusCode(), bytes);
        } catch (TimeoutException | HttpTimeoutException e) {
            return error(command, "service_timeout", Commands.FAILED);
        }
    }

    private static byte[] readBounded(InputStream stream, long deadline)
            throws IOException, TimeoutException, InterruptedException {
        try (var reader = Executors.newVirtualThreadPerTaskExecutor();
                InputStream body = stream) {
            var read = reader.submit(() -> body.readNBytes(MAX_RESPONSE_BYTES + 1));
            try {
                return read.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (ExecutionException e) {
                throw new IOException("Could not read the gateway response", e.getCause());
            } finally {
                read.cancel(true);
            }
        }
    }

    private int onlineResult(String command, int httpStatus, byte[] bytes) {
        boolean ok = httpStatus >= 200 && httpStatus < 300;
        @Nullable JsonNode data;
        try {
            data = bytes.length == 0 ? null : JSON.readTree(bytes);
        } catch (JacksonException e) {
            data = null;
        }
        if (!ok) {
            ObjectNode detail = JSON.createObjectNode().put("http_status", httpStatus);
            return result(command, "failed", httpCode(data), detail, Commands.FAILED);
        }
        if (data == null || !expectedResponse(command, data)) {
            return error(command, "invalid_response", Commands.FAILED);
        }
        return success(command, data);
    }

    private static boolean expectedResponse(String command, JsonNode data) {
        if (data.path("schema_version").asInt() != 1) {
            return false;
        }
        return switch (command) {
            case "readiness" -> data.path("ready").asBoolean();
            case "stop" ->
                data.path("drained").asBoolean()
                        && data.path("state").asString("").equals("stopping");
            default -> data.path("intent").path("record").isObject();
        };
    }

    private static String httpCode(@Nullable JsonNode data) {
        if (data == null) {
            return "http_error";
        }
        String code = data.path("error").path("code").asString(data.path("code").asString(""));
        return code.matches("[a-z0-9_]{1,64}") ? code : "http_error";
    }

    private static URI origin(String value) {
        URI uri = URI.create(value);
        String host = uri.getHost();
        String path = uri.getRawPath();
        String scheme = uri.getScheme();
        if (host == null
                || scheme == null
                || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null
                || uri.getRawQuery() != null
                || (!path.isEmpty() && !path.equals("/"))) {
            throw new IllegalArgumentException();
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(scheme.equals("http") && LOOPBACK.contains(host))) {
            throw new IllegalArgumentException();
        }
        return uri;
    }

    private static String receiptPath(Map<String, String> options) {
        String request = options.get("--request-id");
        String trace = options.get("--trace-id");
        if ((request == null) == (trace == null)) {
            throw new IllegalArgumentException();
        }
        String value = request == null ? required(options, "--trace-id") : request;
        UUID id = UUID.fromString(value);
        if (!id.toString().equalsIgnoreCase(value)) {
            throw new IllegalArgumentException();
        }
        return "/v1/receipts/" + (request == null ? "by-trace/" : "by-request/") + id;
    }

    private static Map<String, String> options(List<String> args, String... allowed) {
        Set<String> names = Set.of(allowed);
        Map<String, String> chosen = new LinkedHashMap<>();
        if (args.size() % 2 != 0) {
            throw new IllegalArgumentException();
        }
        for (int i = 0; i < args.size(); i += 2) {
            String flag = args.get(i);
            if (!names.contains(flag) || chosen.putIfAbsent(flag, args.get(i + 1)) != null) {
                throw new IllegalArgumentException();
            }
        }
        return chosen;
    }

    private static String required(Map<String, String> options, String name) {
        String value = options.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    private static Path file(Map<String, String> options) {
        return Path.of(required(options, "--out")).toAbsolutePath().normalize();
    }

    private int success(String command, JsonNode data) {
        return result(command, "ok", null, data, 0);
    }

    private int error(String command, String code, int exitCode) {
        return result(command, "failed", code, null, exitCode);
    }

    private int result(String command, String status, @Nullable String code, @Nullable JsonNode data, int exitCode) {
        ObjectNode result = JSON.createObjectNode()
                .put("schema_version", 1)
                .put("command", command)
                .put("status", status)
                .put("code", code);
        result.set("data", data == null ? result.nullNode() : data);
        out.println(JSON.writeValueAsString(result));
        return exitCode;
    }
}
