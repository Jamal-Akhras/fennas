package io.github.jamalakhras.fennas.server.cli;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.audit.TrailVerifier;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.config.AuditSettings;
import io.github.jamalakhras.fennas.core.config.Model;
import io.github.jamalakhras.fennas.core.config.Names;
import io.github.jamalakhras.fennas.core.money.ContextTier;
import io.github.jamalakhras.fennas.core.money.ModelPrice;
import io.github.jamalakhras.fennas.core.money.PriceCatalog;
import io.github.jamalakhras.fennas.core.money.TokenPrice;
import io.github.jamalakhras.fennas.core.money.TokenRates;
import io.github.jamalakhras.fennas.gateway.ConfigFile;
import io.github.jamalakhras.fennas.gateway.LoadedConfig;
import io.github.jamalakhras.fennas.gateway.audit.AuditDirectory;
import io.github.jamalakhras.fennas.gateway.audit.UsageReport;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

public final class Commands {

    static final int FAILED = 1;
    static final int USAGE_ERROR = 2;

    private static final String USAGE = """
            Usage:
              java -jar fennas.jar                                            Start the gateway
              java -jar fennas.jar init [directory]                           Create a working config and its secrets
              java -jar fennas.jar keys create --tenant <name>                Create an API key for a tenant
              java -jar fennas.jar audit keys create                          Create the audit signing and HMAC keys
              java -jar fennas.jar audit verify --public-key <key> <directory> Verify an audit trail
              java -jar fennas.jar prices show <provider> <model>             Show a model's price in the catalog
              java -jar fennas.jar prices pin <fennas.yaml>                 Print the catalog prices a config uses
              java -jar fennas.jar usage <fennas.yaml> [--from <day>] [--to <day>] [--by tenant|model|key|user|day]
                                                                                Sum the audit trail
              java -jar fennas.jar audit user <fennas.yaml> <id>             Print the HMAC a user ID is recorded under
              java -jar fennas.jar init --json [directory]                   Initialize with private credential files
              java -jar fennas.jar keys create --json --tenant <name> --out <file> [--scope inference|receipts]
              java -jar fennas.jar audit keys create --json --out <file>
              java -jar fennas.jar audit verify --json --public-key <key> <directory>
              java -jar fennas.jar readiness --url <admin-origin>            Check readiness as JSON
              java -jar fennas.jar reconcile --url <gateway-origin> --request-id <uuid> [--key-file <file>]
              java -jar fennas.jar stop --url <admin-origin> [--timeout-seconds <seconds>]
            """;

    private final PrintStream out;
    private final PrintStream err;
    private final SecureRandom random;
    private final Function<String, @Nullable String> environment;

    public Commands(
            PrintStream out, PrintStream err, SecureRandom random, Function<String, @Nullable String> environment) {
        this.out = out;
        this.err = err;
        this.random = random;
        this.environment = environment;
    }

    public static boolean isCommand(String[] args) {
        return args.length > 0 && !args[0].startsWith("-");
    }

    public int run(List<String> args) {
        if (AutomationCommands.handles(args)) {
            return new AutomationCommands(out, random, environment).run(args);
        }
        if (!args.isEmpty() && args.getFirst().equals("init") && args.size() <= 2) {
            return init(Path.of(args.size() == 2 ? args.get(1) : "").toAbsolutePath());
        }
        if (args.size() == 4 && args.subList(0, 3).equals(List.of("keys", "create", "--tenant"))) {
            return createKey(args.get(3));
        }
        if (args.equals(List.of("audit", "keys", "create"))) {
            return createAuditKeys();
        }
        if (args.size() == 5 && args.subList(0, 3).equals(List.of("audit", "verify", "--public-key"))) {
            return verify(args.get(3), Path.of(args.get(4)));
        }
        if (args.size() == 4 && args.subList(0, 2).equals(List.of("audit", "user"))) {
            return auditUser(Path.of(args.get(2)), args.get(3));
        }
        if (args.size() == 4 && args.subList(0, 2).equals(List.of("prices", "show"))) {
            return showPrice(args.get(2), args.get(3));
        }
        if (args.size() == 3 && args.subList(0, 2).equals(List.of("prices", "pin"))) {
            return pinPrices(Path.of(args.get(2)));
        }
        if (args.size() >= 2 && args.size() % 2 == 0 && args.getFirst().equals("usage")) {
            return usage(Path.of(args.get(1)), args.subList(2, args.size()));
        }
        err.print(USAGE);
        return USAGE_ERROR;
    }

    private @Nullable LoadedConfig read(Path config) {
        try {
            return ConfigFile.read(config);
        } catch (IllegalStateException | UncheckedIOException e) {
            err.println(e.getMessage());
            return null;
        }
    }

    private int fail(@Nullable String message) {
        err.println(message);
        return FAILED;
    }

    private int usageError(@Nullable String message) {
        err.println(message);
        return USAGE_ERROR;
    }

    private int init(Path directory) {
        Init.Created created;
        try {
            created = Init.create(directory, random);
        } catch (FileAlreadyExistsException e) {
            return fail(e.getFile() + " already exists. Fennas init never overwrites a config or its secrets.");
        } catch (IOException e) {
            return fail("Could not create the config in " + directory + ": " + e.getMessage());
        }
        out.printf(
                """
                Created %s and %s.

                %s holds the audit keys and the admin token, and only you can read it.
                Keep it out of version control, and back it up: without the keys, new audit
                records cannot be signed.

                The console may change %s, because %s sets FENNAS_ADMIN_EDITS=file.
                Remove that line to keep the file read-only.

                The API key for tenant %s. It is shown only once:

                    %s

                The config sends requests to Ollama at localhost:11434 with qwen3:8b. Change
                providers and models to match yours, then start Fennas with the secrets in
                its environment:

                    set -a; . %s; set +a
                    java -jar fennas.jar

                With systemd, set EnvironmentFile= to %s. With Docker, use --env-file.
                """,
                created.config(),
                created.secrets(),
                Init.SECRETS,
                created.config(),
                Init.SECRETS,
                Init.TENANT,
                created.key().value(),
                created.secrets(),
                created.secrets());
        return 0;
    }

    private int createKey(String tenant) {
        try {
            Names.check("tenant", tenant);
        } catch (IllegalArgumentException e) {
            return usageError(e.getMessage());
        }
        ApiKey key = ApiKey.generate(random);
        out.printf("""
                New key for tenant %s. It is shown only once:

                    %s

                Add this entry under keys: in fennas.yaml:

                    - { id: %s, tenant: %s, sha256: %s }

                Then reload the configuration from the admin port:

                    curl -X POST -H "Authorization: Bearer $FENNAS_ADMIN_TOKEN" \\
                        http://127.0.0.1:8081/admin/v1/config/reload
                """, tenant, key.value(), key.id(), tenant, key.sha256());
        return 0;
    }

    private int createAuditKeys() {
        AuditKeys.NewKeys keys = AuditKeys.generate(random);
        out.printf("""
                New audit keys. The two secrets are shown only once.

                Give Fennas the secrets as environment variables, from your secret store:

                    FENNAS_AUDIT_SIGNING_KEY=%s
                    FENNAS_AUDIT_HMAC_KEY=%s

                Add this section to fennas.yaml. Give the public key to anyone who verifies the trail:

                    audit:
                      mode: sync
                      directory: audit
                      publicKey: %s
                      signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
                      hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
                """, keys.signingKey(), keys.hmacKey(), keys.publicKey());
        return 0;
    }

    private int verify(String publicKeyText, Path directory) {
        PublicKey publicKey;
        try {
            publicKey = AuditKeys.publicKey(publicKeyText);
        } catch (IllegalArgumentException e) {
            return usageError(e.getMessage());
        }
        if (!Files.isDirectory(directory)) {
            return fail("No audit trail at " + directory.toAbsolutePath());
        }
        TrailVerifier.Report report;
        try {
            report = AuditDirectory.verify(directory, publicKey);
        } catch (IOException e) {
            return fail("Could not read the audit trail in " + directory + ": " + e.getMessage());
        }
        report.warnings().forEach(warning -> out.println("Warning: " + warning));
        report.failures().forEach(failure -> out.println("Failed: " + failure));
        out.printf(
                "Checked %s in %s.%n",
                count(report.records(), "record", "records"),
                count(report.batches(), "sealed batch", "sealed batches"));
        Seal last = report.lastSeal();
        if (last != null) {
            out.printf("The last batch is %d, sealed at %s with root %s.%n", last.batch(), last.time(), last.root());
        }
        if (!report.intact()) {
            out.printf(
                    "The audit trail FAILED verification with %s.%n",
                    count(report.failures().size(), "problem", "problems"));
            return FAILED;
        }
        out.println("The audit trail is intact.");
        return 0;
    }

    private int auditUser(Path config, String id) {
        LoadedConfig loaded = read(config);
        if (loaded == null) {
            return FAILED;
        }
        if (!(loaded.config().audit() instanceof AuditSettings.Enabled audit)) {
            return fail("Users are recorded in the audit trail, and audit.mode is off in " + config);
        }
        AuditKeys keys;
        try {
            keys = AuditKeys.of(
                    audit.publicKey(),
                    audit.signingKey().resolve(environment),
                    audit.hmacKey().resolve(environment),
                    audit.trustedPreviousPublicKeys());
        } catch (IllegalArgumentException | IllegalStateException e) {
            return fail(e.getMessage());
        }
        out.println(keys.hmac(id.strip().getBytes(StandardCharsets.UTF_8)));
        return 0;
    }

    private int usage(Path config, List<String> options) {
        Map<String, String> chosen = new HashMap<>();
        for (int i = 0; i < options.size(); i += 2) {
            String name = options.get(i);
            if (!List.of("--from", "--to", "--by").contains(name) || chosen.put(name, options.get(i + 1)) != null) {
                err.print(USAGE);
                return USAGE_ERROR;
            }
        }
        LoadedConfig loaded = read(config);
        if (loaded == null) {
            return FAILED;
        }
        if (!(loaded.config().audit() instanceof AuditSettings.Enabled audit)) {
            return fail("The usage report sums the audit trail, and audit.mode is off in " + config);
        }
        Path directory = loaded.resolve(audit.directory());
        UsageReport report;
        try {
            List<PublicKey> trustedKeys = new ArrayList<>();
            trustedKeys.add(AuditKeys.publicKey(audit.publicKey()));
            audit.trustedPreviousPublicKeys().forEach(key -> trustedKeys.add(AuditKeys.publicKey(key)));
            report = UsageReport.withVerifiedAdjustments(
                    directory,
                    chosen.get("--from"),
                    chosen.get("--to"),
                    chosen.getOrDefault("--by", "tenant"),
                    Clock.systemUTC(),
                    trustedKeys);
        } catch (IllegalArgumentException e) {
            return usageError(e.getMessage());
        } catch (IOException | IllegalStateException e) {
            return fail("Could not read the audit trail in " + directory + ": " + e.getMessage());
        }
        out.printf(
                "Usage from %s up to %s, by %s:%n%n",
                report.from().atZone(ZoneOffset.UTC).toLocalDate(),
                report.to().atZone(ZoneOffset.UTC).toLocalDate(),
                report.by());
        int width = report.rows().stream()
                .mapToInt(row -> row.key().length())
                .reduce(report.by().length(), Math::max);
        String line = "%-" + width + "s %8s %8s %10s %14s %14s %12s %12s  %s%n";
        out.printf(
                line,
                report.by(),
                "calls",
                "refused",
                "unfinished",
                "input tokens",
                "output tokens",
                "cache read",
                "cache write",
                "cost");
        for (UsageReport.Row row : report.rows()) {
            UsageReport.Tokens tokens = row.tokens();
            String cost = row.cost().entrySet().stream()
                    .map(amount -> amount.getValue() + " " + amount.getKey())
                    .collect(Collectors.joining(", "));
            out.printf(
                    line,
                    row.key(),
                    row.calls(),
                    row.refused().values().stream().mapToLong(Long::longValue).sum(),
                    row.unfinished(),
                    tokens.input(),
                    tokens.output(),
                    tokens.cacheRead(),
                    tokens.cacheWrite(),
                    cost.isEmpty() ? "-" : cost);
        }
        return 0;
    }

    private int showPrice(String provider, String model) {
        PriceCatalog catalog = PriceCatalog.bundled();
        if (!catalog.covers(provider)) {
            return fail("The price catalog has no provider " + provider);
        }
        Optional<ModelPrice> price = catalog.price(provider, model);
        if (price.isEmpty()) {
            return fail("The " + provider + " price catalog has no model " + model);
        }
        out.printf("%s on %s, in USD per million tokens, from %s:%n%n", model, provider, catalog.version());
        price(price.get(), "    ").forEach(out::println);
        return 0;
    }

    private int pinPrices(Path config) {
        LoadedConfig loaded = read(config);
        if (loaded == null) {
            return FAILED;
        }
        List<Map.Entry<String, Model>> fromCatalog = loaded.config().models().entrySet().stream()
                .filter(model -> model.getValue().priceCatalog() != null)
                .sorted(Map.Entry.comparingByKey())
                .toList();
        if (fromCatalog.isEmpty()) {
            out.println("No model in " + config + " takes its price from the catalog.");
            return 0;
        }
        out.printf(
                "These models take their price from %s. To pin a price, put its lines under the model in %s:%n%n",
                PriceCatalog.bundled().version(), config);
        out.println("    models:");
        for (Map.Entry<String, Model> model : fromCatalog) {
            out.println("      " + model.getKey() + ":");
            price(model.getValue().price(), "        ").forEach(out::println);
        }
        return 0;
    }

    private static List<String> price(ModelPrice price, String indent) {
        List<String> lines = new ArrayList<>();
        lines.add(indent + "price:");
        rates(price.rates()).forEach(rate -> lines.add(indent + "  " + rate));
        if (!price.longContext().isEmpty()) {
            lines.add(indent + "  longContext:");
            for (ContextTier tier : price.longContext()) {
                lines.add(indent + "    - { fromTokens: " + tier.fromTokens() + ", "
                        + String.join(", ", rates(tier.rates())) + " }");
            }
        }
        return lines;
    }

    private static List<String> rates(TokenRates rates) {
        List<String> written = new ArrayList<>();
        written.add("input: " + amount(rates.input()));
        written.add("output: " + amount(rates.output()));
        if (!rates.reasoning().equals(rates.output())) {
            written.add("reasoning: " + amount(rates.reasoning()));
        }
        written.add("cacheRead: " + amount(rates.cacheRead()));
        written.add("cacheWrite: " + amount(rates.cacheWrite()));
        return written;
    }

    private static String amount(TokenPrice price) {
        return price.perMillionTokens().toBigDecimal().stripTrailingZeros().toPlainString();
    }

    private static String count(long count, String one, String many) {
        return count + " " + (count == 1 ? one : many);
    }
}
