package io.github.jamalakhras.fennas.gateway.audit;

import io.github.jamalakhras.fennas.core.audit.Attempt;
import io.github.jamalakhras.fennas.core.audit.AttemptEvent;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AuditEntry;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.audit.Redactions;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.money.Usage;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.policy.GuardStep;
import io.github.jamalakhras.fennas.core.policy.Refusal;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

public final class AuditJson {

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
    private static final int VERSION = 1;
    private static final int REDACTED_VERSION = 2;
    private static final int MONITORED_VERSION = 3;
    private static final int USER_VERSION = 4;

    private AuditJson() {}

    public static String write(AuditEntry entry) {
        int version = VERSION;
        if (entry instanceof ChargeAdjustment) {
            version = ChargeAdjustment.VERSION;
        }
        if (entry instanceof AttemptEvent event) {
            ObjectNode line = receiptEvent(event);
            AttemptEvent.ReplayKey key = event.replayKey();
            if (key == null) {
                line.putNull("lookup");
            } else {
                line.putObject("lookup")
                        .put("digest", key.digest())
                        .put("fingerprint", key.fingerprint())
                        .put("hmacKeyId", key.hmacKeyId());
            }
            return JSON.writeValueAsString(line);
        } else if (entry instanceof Intent intent) {
            if (intent.user() != null) {
                version = USER_VERSION;
            } else if (intent.monitored()) {
                version = MONITORED_VERSION;
            } else if (intent.redactions() != null) {
                version = REDACTED_VERSION;
            }
        }
        ObjectNode line = JSON.createObjectNode().put("v", version);
        switch (entry) {
            case Intent intent -> writeIntent(line, intent);
            case Outcome outcome -> writeOutcome(line, outcome);
            case Seal seal -> writeSeal(line, seal);
            case AttemptEvent ignored -> throw new IllegalStateException("Attempt events are encoded separately");
            case ChargeAdjustment adjustment -> writeAdjustment(line, adjustment);
        }
        return JSON.writeValueAsString(line);
    }

    public static AuditEntry read(String line) {
        JsonNode root;
        try {
            root = JSON.readTree(line);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("Not valid JSON: " + e.getOriginalMessage(), e);
        }
        Fields fields = Fields.of("the line", root);
        long version = fields.whole("v");
        String type = fields.text("type");
        if (version == AttemptEvent.VERSION && type.equals("attempt")) {
            return readAttempt(fields);
        }
        if (version == ChargeAdjustment.VERSION && type.equals("charge_adjustment")) {
            return readAdjustment(fields);
        }
        if ((version == REDACTED_VERSION || version == MONITORED_VERSION || version == USER_VERSION)
                && type.equals("intent")) {
            return readIntent(fields, version);
        }
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported audit record version " + version);
        }
        return switch (type) {
            case "intent" -> readIntent(fields, VERSION);
            case "outcome" -> readOutcome(fields);
            case "seal" -> readSeal(fields);
            default -> throw new IllegalArgumentException("Unknown line type '" + type + "'");
        };
    }

    /** Safe, signed event fields; excludes the private replay lookup and fingerprint. */
    public static String writeReceiptEvent(AttemptEvent event) {
        return JSON.writeValueAsString(receiptEvent(event));
    }

    private static void writeAdjustment(ObjectNode line, ChargeAdjustment adjustment) {
        line.put("type", "charge_adjustment")
                .put("id", adjustment.id())
                .put("time", adjustment.timestamp().toString())
                .put("tenant", adjustment.tenant())
                .put("adjustmentId", adjustment.adjustmentId().toString())
                .put("settledAt", adjustment.settledAt().toString())
                .put("originalOutcomeHash", adjustment.originalOutcomeHash())
                .put("previousAdjustmentHash", adjustment.previousAdjustmentHash())
                .put("reason", adjustment.reason().name());
        line.set("expectedCurrent", money(adjustment.expectedCurrent()));
        line.set("correctedTotal", money(adjustment.correctedTotal()));
    }

    private static ChargeAdjustment readAdjustment(Fields fields) {
        fields.requireExactly(
                "v",
                "type",
                "id",
                "time",
                "tenant",
                "adjustmentId",
                "settledAt",
                "expectedCurrent",
                "correctedTotal",
                "originalOutcomeHash",
                "previousAdjustmentHash",
                "reason");
        return fields.build(() -> new ChargeAdjustment(
                fields.text("tenant"),
                fields.text("id"),
                UUID.fromString(fields.text("adjustmentId")),
                fields.instant("time"),
                fields.instant("settledAt"),
                readMoney(fields.child("expectedCurrent")),
                readMoney(fields.child("correctedTotal")),
                fields.text("originalOutcomeHash"),
                fields.optionalText("previousAdjustmentHash"),
                ChargeAdjustment.Reason.valueOf(fields.text("reason"))));
    }

    private static ObjectNode receiptEvent(AttemptEvent event) {
        Attempt attempt = event.attempt();
        AttemptEvidence evidence = event.evidence();
        ObjectNode line = JSON.createObjectNode()
                .put("v", AttemptEvent.VERSION)
                .put("type", "attempt")
                .put("id", event.id())
                .put("time", event.time().toString())
                .put("tenant", attempt.tenant())
                .put(
                        "requestId",
                        attempt.requestId() == null ? null : attempt.requestId().toString())
                .put("endpoint", attempt.endpoint())
                .put("dryRun", attempt.dryRun())
                .put("sequence", event.sequence())
                .put("requestCommitment", event.requestCommitment())
                .put("claimCommitment", event.claimCommitment())
                .put("intentHash", event.intentHash())
                .put("outcomeHash", event.outcomeHash());
        ObjectNode state = line.putObject("evidence")
                .put("admission", evidence.admission().name())
                .put("dispatch", evidence.dispatch().name())
                .put("result", evidence.result().name())
                .put("accounting", evidence.accounting().name())
                .put("failure", evidence.failure())
                .put(
                        "window",
                        evidence.window() == null ? null : evidence.window().toString())
                .put(
                        "period",
                        evidence.period() == null ? null : evidence.period().name());
        writeOptionalMoney(state, "estimate", evidence.estimate());
        writeOptionalMoney(state, "reserved", evidence.reserved());
        writeOptionalMoney(state, "released", evidence.released());
        writeOptionalMoney(state, "charge", evidence.charge());
        return line;
    }

    private static void writeOptionalMoney(ObjectNode fields, String name, @Nullable Money value) {
        fields.set(name, value == null ? fields.nullNode() : money(value));
    }

    private static AttemptEvent readAttempt(Fields fields) {
        fields.requireExactly(
                "v",
                "type",
                "id",
                "time",
                "tenant",
                "requestId",
                "endpoint",
                "dryRun",
                "sequence",
                "requestCommitment",
                "claimCommitment",
                "intentHash",
                "outcomeHash",
                "evidence",
                "lookup");
        String requestId = fields.optionalText("requestId");
        AttemptEvent event = fields.build(() -> new AttemptEvent(
                new Attempt(
                        fields.text("tenant"),
                        requestId == null ? null : UUID.fromString(requestId),
                        fields.text("endpoint"),
                        fields.bool("dryRun"),
                        fields.text("id")),
                fields.instant("time"),
                Math.toIntExact(fields.whole("sequence")),
                readEvidence(fields.child("evidence")),
                fields.optionalChild("lookup", AuditJson::readReplayKey),
                fields.optionalText("requestCommitment"),
                fields.optionalText("intentHash"),
                fields.optionalText("outcomeHash")));
        if (!Objects.equals(event.claimCommitment(), fields.optionalText("claimCommitment"))) {
            throw new IllegalArgumentException("Attempt claim metadata does not match its commitment");
        }
        return event;
    }

    private static AttemptEvent.ReplayKey readReplayKey(Fields fields) {
        fields.requireExactly("digest", "fingerprint", "hmacKeyId");
        return new AttemptEvent.ReplayKey(fields.text("digest"), fields.text("fingerprint"), fields.text("hmacKeyId"));
    }

    private static AttemptEvidence readEvidence(Fields fields) {
        fields.requireExactly(
                "admission",
                "dispatch",
                "result",
                "accounting",
                "failure",
                "estimate",
                "reserved",
                "released",
                "charge",
                "window",
                "period");
        String window = fields.optionalText("window");
        String period = fields.optionalText("period");
        return new AttemptEvidence(
                AttemptEvidence.Admission.valueOf(fields.text("admission")),
                AttemptEvidence.Dispatch.valueOf(fields.text("dispatch")),
                AttemptEvidence.Result.valueOf(fields.text("result")),
                AttemptEvidence.Accounting.valueOf(fields.text("accounting")),
                fields.optionalText("failure"),
                fields.optionalChild("estimate", AuditJson::readMoney),
                fields.optionalChild("reserved", AuditJson::readMoney),
                fields.optionalChild("released", AuditJson::readMoney),
                fields.optionalChild("charge", AuditJson::readMoney),
                window == null ? null : LocalDate.parse(window),
                period == null ? null : Period.valueOf(period));
    }

    private static void writeIntent(ObjectNode line, Intent intent) {
        line.put("type", "intent")
                .put("id", intent.id())
                .put("time", intent.time().toString())
                .put("tenant", intent.tenant())
                .put("key", intent.key())
                .put("endpoint", intent.endpoint().configName())
                .put("model", intent.model())
                .put("provider", intent.provider())
                .put("upstream", intent.upstream())
                .put("dataClass", intent.dataClass())
                .put("configVersion", intent.configVersion())
                .put("requestHmac", intent.requestHmac());
        ArrayNode steps = line.putArray("steps");
        for (GuardStep step : intent.steps()) {
            ObjectNode written = steps.addObject().put("guard", step.guard());
            written.set("decision", decision(step.decision()));
            written.put("nanos", step.duration().toNanos());
            if (step.monitored()) {
                written.put("mode", "monitor");
            }
        }
        line.set("decision", decision(intent.decision()));
        Money reservation = intent.reservation();
        line.set("reservation", reservation == null ? line.nullNode() : money(reservation));
        Redactions redactions = intent.redactions();
        if (redactions != null) {
            ObjectNode written = line.putObject("redactions");
            ObjectNode values = written.putObject("values");
            redactions.values().forEach(values::put);
            written.put("sentHmac", redactions.sentHmac());
        }
        String user = intent.user();
        if (user != null) {
            line.put("user", user);
        }
    }

    private static void writeOutcome(ObjectNode line, Outcome outcome) {
        line.put("type", "outcome")
                .put("id", outcome.id())
                .put("time", outcome.time().toString())
                .put("result", outcome.result().code())
                .put("status", outcome.status());
        Usage usage = outcome.usage();
        if (usage == null) {
            line.putNull("usage");
        } else {
            line.putObject("usage")
                    .put("input", usage.inputTokens())
                    .put("output", usage.outputTokens())
                    .put("cacheRead", usage.cacheReadTokens())
                    .put("cacheWrite", usage.cacheWriteTokens());
        }
        line.set("cost", money(outcome.cost()));
        line.put("nanos", outcome.duration().toNanos()).put("responseHmac", outcome.responseHmac());
    }

    private static void writeSeal(ObjectNode line, Seal seal) {
        line.put("type", "seal")
                .put("batch", seal.batch())
                .put("records", seal.records())
                .put("time", seal.time().toString())
                .put("previous", seal.previous())
                .put("root", seal.root())
                .put("key", seal.key())
                .put("hmacKey", seal.hmacKey())
                .put("signature", seal.signature());
    }

    private static ObjectNode decision(Decision decision) {
        ObjectNode written = JSON.createObjectNode();
        switch (decision) {
            case Decision.Allow allow -> written.put("verdict", "allow");
            case Decision.Deny deny ->
                written.put("verdict", "deny")
                        .put("refusal", deny.refusal().code())
                        .put("message", deny.message());
        }
        return written;
    }

    private static ObjectNode money(Money money) {
        return JSON.createObjectNode()
                .put("amount", money.toBigDecimal().toPlainString())
                .put("currency", money.currency().getCurrencyCode());
    }

    private static Intent readIntent(Fields fields, long version) {
        boolean modes = version == MONITORED_VERSION || version == USER_VERSION;
        boolean redacted =
                version == REDACTED_VERSION || (modes && fields.node().has("redactions"));
        List<String> names = new ArrayList<>(List.of(
                "v",
                "type",
                "id",
                "time",
                "tenant",
                "key",
                "endpoint",
                "model",
                "provider",
                "upstream",
                "dataClass",
                "configVersion",
                "requestHmac",
                "steps",
                "decision",
                "reservation"));
        if (redacted) {
            names.add("redactions");
        }
        if (version == USER_VERSION) {
            names.add("user");
        }
        fields.requireExactly(names.toArray(String[]::new));
        List<GuardStep> steps = new ArrayList<>();
        for (Fields step : fields.list("steps")) {
            boolean monitored = modes && step.node().has("mode");
            if (monitored) {
                step.requireExactly("guard", "decision", "nanos", "mode");
                if (!step.text("mode").equals("monitor")) {
                    throw new IllegalArgumentException("'mode' must be monitor, was " + step.text("mode"));
                }
            } else {
                step.requireExactly("guard", "decision", "nanos");
            }
            steps.add(new GuardStep(
                    step.text("guard"),
                    readDecision(step.child("decision")),
                    Duration.ofNanos(step.whole("nanos")),
                    monitored));
        }
        if (version == MONITORED_VERSION && steps.stream().noneMatch(GuardStep::monitored)) {
            throw new IllegalArgumentException("A version 3 intent must have a monitored step");
        }
        return fields.build(() -> new Intent(
                fields.text("id"),
                fields.instant("time"),
                fields.text("tenant"),
                fields.text("key"),
                endpoint(fields.text("endpoint")),
                fields.text("model"),
                fields.text("provider"),
                fields.text("upstream"),
                fields.optionalText("dataClass"),
                fields.text("configVersion"),
                fields.text("requestHmac"),
                steps,
                readDecision(fields.child("decision")),
                fields.optionalChild("reservation", AuditJson::readMoney),
                redacted ? readRedactions(fields.child("redactions")) : null,
                version == USER_VERSION ? fields.text("user") : null));
    }

    private static Redactions readRedactions(Fields fields) {
        fields.requireExactly("values", "sentHmac");
        Fields values = fields.child("values");
        Map<String, Integer> counts = new TreeMap<>();
        for (String name : values.node().propertyNames()) {
            counts.put(name, values.build(() -> Math.toIntExact(values.whole(name))));
        }
        return fields.build(() -> new Redactions(counts, fields.text("sentHmac")));
    }

    private static Outcome readOutcome(Fields fields) {
        fields.requireExactly("v", "type", "id", "time", "result", "status", "usage", "cost", "nanos", "responseHmac");
        Long status = fields.optionalWhole("status");
        return fields.build(() -> new Outcome(
                fields.text("id"),
                fields.instant("time"),
                Outcome.Result.fromCode(fields.text("result")),
                status == null ? null : Math.toIntExact(status),
                fields.optionalChild("usage", AuditJson::readUsage),
                readMoney(fields.child("cost")),
                Duration.ofNanos(fields.whole("nanos")),
                fields.optionalText("responseHmac")));
    }

    private static Seal readSeal(Fields fields) {
        fields.requireExactly(
                "v", "type", "batch", "records", "time", "previous", "root", "key", "hmacKey", "signature");
        long records = fields.whole("records");
        return fields.build(() -> new Seal(
                fields.whole("batch"),
                Math.toIntExact(records),
                fields.instant("time"),
                fields.text("previous"),
                fields.text("root"),
                fields.text("key"),
                fields.text("hmacKey"),
                fields.text("signature")));
    }

    private static Decision readDecision(Fields fields) {
        String verdict = fields.text("verdict");
        return switch (verdict) {
            case "allow" -> {
                fields.requireExactly("verdict");
                yield Decision.ALLOW;
            }
            case "deny" -> {
                fields.requireExactly("verdict", "refusal", "message");
                yield fields.build(
                        () -> Decision.deny(Refusal.fromCode(fields.text("refusal")), fields.text("message")));
            }
            default -> throw new IllegalArgumentException("Unknown verdict '" + verdict + "'");
        };
    }

    private static Usage readUsage(Fields fields) {
        fields.requireExactly("input", "output", "cacheRead", "cacheWrite");
        return fields.build(() -> new Usage(
                fields.whole("input"), fields.whole("output"), fields.whole("cacheRead"), fields.whole("cacheWrite")));
    }

    private static Money readMoney(Fields fields) {
        fields.requireExactly("amount", "currency");
        String amount = fields.text("amount");
        String code = fields.text("currency");
        Currency currency;
        try {
            currency = Currency.getInstance(code);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'currency' is not a currency code: " + code, e);
        }
        try {
            return Money.of(new BigDecimal(amount), currency);
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException("'amount' must be a number with at most 9 decimal places: " + amount, e);
        }
    }

    private static WireFormat endpoint(String name) {
        return Arrays.stream(WireFormat.values())
                .filter(format -> format.configName().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown endpoint '" + name + "'"));
    }

    private record Fields(String where, ObjectNode node) {

        static Fields of(String where, JsonNode node) {
            if (!(node instanceof ObjectNode object)) {
                throw new IllegalArgumentException(where + " must be a JSON object");
            }
            return new Fields(where, object);
        }

        void requireExactly(String... names) {
            Set<String> expected = Set.of(names);
            Set<String> present = new HashSet<>(node.propertyNames());
            for (String name : present) {
                if (!expected.contains(name)) {
                    throw new IllegalArgumentException("'" + name + "' is not part of " + where);
                }
            }
            for (String name : names) {
                if (!present.contains(name)) {
                    throw new IllegalArgumentException("'" + name + "' is missing from " + where);
                }
            }
        }

        String text(String name) {
            JsonNode value = node.path(name);
            if (!value.isString()) {
                throw new IllegalArgumentException("'" + name + "' must be a string");
            }
            return value.stringValue();
        }

        @Nullable
        String optionalText(String name) {
            return node.path(name).isNull() ? null : text(name);
        }

        long whole(String name) {
            JsonNode value = node.path(name);
            if (!value.isIntegralNumber() || !value.canConvertToLong()) {
                throw new IllegalArgumentException("'" + name + "' must be a whole number");
            }
            return value.longValue();
        }

        boolean bool(String name) {
            JsonNode value = node.path(name);
            if (!value.isBoolean()) {
                throw new IllegalArgumentException("'" + name + "' must be a boolean");
            }
            return value.booleanValue();
        }

        @Nullable
        Long optionalWhole(String name) {
            return node.path(name).isNull() ? null : whole(name);
        }

        Instant instant(String name) {
            String text = text(name);
            try {
                return Instant.parse(text);
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("'" + name + "' is not a time: " + text, e);
            }
        }

        Fields child(String name) {
            return Fields.of("'" + name + "'", node.path(name));
        }

        List<Fields> list(String name) {
            JsonNode value = node.path(name);
            if (!value.isArray()) {
                throw new IllegalArgumentException("'" + name + "' must be a list");
            }
            List<Fields> items = new ArrayList<>();
            for (JsonNode item : value) {
                items.add(Fields.of("an item of '" + name + "'", item));
            }
            return items;
        }

        <T> @Nullable T optionalChild(String name, Function<Fields, T> reader) {
            return node.path(name).isNull() ? null : reader.apply(child(name));
        }

        <T> T build(Supplier<T> constructor) {
            try {
                return constructor.get();
            } catch (IllegalArgumentException | ArithmeticException e) {
                throw new IllegalArgumentException(String.valueOf(e.getMessage()), e);
            }
        }
    }
}
