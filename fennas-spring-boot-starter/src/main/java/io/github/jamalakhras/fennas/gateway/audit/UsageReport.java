package io.github.jamalakhras.fennas.gateway.audit;

import io.github.jamalakhras.fennas.core.audit.AttemptEvent;
import io.github.jamalakhras.fennas.core.audit.AuditEntry;
import io.github.jamalakhras.fennas.core.audit.AuditLog;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.InclusionProof;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.money.Usage;
import io.github.jamalakhras.fennas.core.policy.Decision;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Collection;
import java.util.Currency;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

public record UsageReport(Instant from, Instant to, String by, List<Row> rows) {

    public enum Grouping {
        TENANT,
        MODEL,
        KEY,
        USER,
        DAY;

        String keyOf(Intent intent) {
            return switch (this) {
                case TENANT -> intent.tenant();
                case MODEL -> intent.model();
                case KEY -> intent.key();
                case USER -> intent.user() == null ? "unattributed" : intent.user();
                case DAY -> intent.time().atZone(ZoneOffset.UTC).toLocalDate().toString();
            };
        }

        public String configName() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Grouping fromConfigName(String name) {
            return Arrays.stream(values())
                    .filter(grouping -> grouping.configName().equals(name))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("by must be one of "
                            + Arrays.stream(values()).map(Grouping::configName).collect(Collectors.joining(", "))
                            + ", was " + name));
        }
    }

    public record Row(
            String key,
            long calls,
            long unfinished,
            Map<String, Long> refused,
            Tokens tokens,
            Map<String, String> cost) {}

    public record Tokens(long input, long output, long cacheRead, long cacheWrite) {}

    public static UsageReport of(Path directory, @Nullable String from, @Nullable String to, String by, Clock clock)
            throws IOException {
        return withAdjustments(directory, from, to, by, clock, List.of());
    }

    /** Projects supplied authenticated corrections over a stable directory, not raw adjustment lines. */
    public static UsageReport withAdjustments(
            Path directory,
            @Nullable String from,
            @Nullable String to,
            String by,
            Clock clock,
            List<ChargeAdjustment> authenticated)
            throws IOException {
        Range range = range(from, to, by, clock);
        return withAdjustments(directory, range.from(), range.to(), range.by(), authenticated, Long.MAX_VALUE);
    }

    /** Includes ordinary records and authenticated corrections from the same published audit prefix. */
    public static UsageReport atSnapshot(
            Path directory,
            @Nullable String from,
            @Nullable String to,
            String by,
            Clock clock,
            AuditLog.UsageSnapshot snapshot)
            throws IOException {
        Range range = range(from, to, by, clock);
        return withAdjustments(
                directory, range.from(), range.to(), range.by(), snapshot.adjustments(), snapshot.entryCount());
    }

    /** Verifies the records and seals from the very same read that produces the report. */
    public static UsageReport withVerifiedAdjustments(
            Path directory,
            @Nullable String from,
            @Nullable String to,
            String by,
            Clock clock,
            Collection<PublicKey> trustedKeys)
            throws IOException {
        Range range = range(from, to, by, clock);
        return report(
                range.from(),
                range.to(),
                range.by(),
                true,
                each -> AuditDirectory.verifiedUsageEntries(directory, trustedKeys, each));
    }

    private static Range range(@Nullable String from, @Nullable String to, String by, Clock clock) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
        LocalDate first = from == null ? today.withDayOfMonth(1) : date("from", from);
        LocalDate last = to == null ? today.plusDays(1) : date("to", to);
        if (!first.isBefore(last)) {
            throw new IllegalArgumentException("from must be before to, which is the first day not included");
        }
        return new Range(
                first.atStartOfDay(ZoneOffset.UTC).toInstant(),
                last.atStartOfDay(ZoneOffset.UTC).toInstant(),
                Grouping.fromConfigName(by));
    }

    private static LocalDate date(String name, String text) {
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(name + " must be a date such as 2026-11-01, was " + text, e);
        }
    }

    public static UsageReport of(Path directory, Instant from, Instant to, Grouping by) throws IOException {
        return withAdjustments(directory, from, to, by, List.of(), Long.MAX_VALUE);
    }

    private static UsageReport withAdjustments(
            Path directory,
            Instant from,
            Instant to,
            Grouping by,
            List<ChargeAdjustment> authenticated,
            long entryLimit)
            throws IOException {
        return report(from, to, by, !authenticated.isEmpty(), each -> {
            AuditDirectory.records(directory, entryLimit, record -> {
                if (!(record instanceof ChargeAdjustment)) {
                    each.accept(record);
                }
            });
            authenticated.forEach(each);
        });
    }

    private static UsageReport report(Instant from, Instant to, Grouping by, boolean trackAdjustments, Reader read)
            throws IOException {
        Map<String, Tally> tallies = new TreeMap<>();
        Map<String, OpenCall> open = new HashMap<>();
        var claims = new HashSet<String>();
        var settled = new HashMap<Settlement, Tally>();
        read.entries(record -> {
            switch (record) {
                case AttemptEvent attempt -> {
                    if (trackAdjustments && attempt.sequence() == 0) {
                        claims.add(attempt.id());
                    }
                }
                case ChargeAdjustment adjustment -> {
                    Tally tally = settled.get(new Settlement(adjustment.tenant(), adjustment.originalOutcomeHash()));
                    if (tally != null) {
                        tally.correct(adjustment);
                    }
                }
                case Seal ignored -> {}
                case Intent intent -> {
                    if (intent.time().isBefore(from) || !intent.time().isBefore(to)) {
                        claims.remove(intent.id());
                        return;
                    }
                    Tally tally = tallies.computeIfAbsent(by.keyOf(intent), key -> new Tally());
                    if (intent.decision() instanceof Decision.Deny denial) {
                        claims.remove(intent.id());
                        tally.refused.merge(denial.refusal().code(), 1L, Long::sum);
                    } else {
                        open.put(intent.id(), new OpenCall(intent.tenant(), tally));
                    }
                }
                case Outcome outcome -> {
                    OpenCall call = open.remove(outcome.id());
                    boolean tracked = claims.remove(outcome.id());
                    if (call != null) {
                        call.tally().finish(outcome);
                        if (tracked && outcome.result() != Outcome.Result.DRY_RUN) {
                            String hash =
                                    InclusionProof.leafHashes(List.of(outcome)).getFirst();
                            settled.put(new Settlement(call.tenant(), hash), call.tally());
                        }
                    }
                }
            }
        });
        open.values().forEach(call -> call.tally().unfinished++);
        List<Row> rows = tallies.entrySet().stream()
                .map(entry -> entry.getValue().row(entry.getKey()))
                .toList();
        return new UsageReport(from, to, by.configName(), rows);
    }

    private record Range(Instant from, Instant to, Grouping by) {}

    private record OpenCall(String tenant, Tally tally) {}

    private record Settlement(String tenant, String outcomeHash) {}

    @FunctionalInterface
    private interface Reader {
        void entries(Consumer<AuditEntry> each) throws IOException;
    }

    private static final class Tally {

        private long calls;
        private long unfinished;
        private final Map<String, Long> refused = new TreeMap<>();
        private long input;
        private long output;
        private long cacheRead;
        private long cacheWrite;
        private final Map<Currency, BigDecimal> cost =
                new TreeMap<>((a, b) -> a.getCurrencyCode().compareTo(b.getCurrencyCode()));

        void finish(Outcome outcome) {
            if (outcome.result() == Outcome.Result.DRY_RUN) {
                return;
            }
            calls++;
            Usage usage = outcome.usage();
            if (usage != null) {
                input += usage.inputTokens();
                output += usage.outputTokens();
                cacheRead += usage.cacheReadTokens();
                cacheWrite += usage.cacheWriteTokens();
            }
            cost.merge(outcome.cost().currency(), outcome.cost().toBigDecimal(), BigDecimal::add);
        }

        void correct(ChargeAdjustment adjustment) {
            Money corrected = adjustment.correctedTotal();
            BigDecimal delta = corrected
                    .toBigDecimal()
                    .subtract(adjustment.expectedCurrent().toBigDecimal());
            cost.merge(corrected.currency(), delta, BigDecimal::add);
        }

        Row row(String key) {
            Map<String, String> amounts = new TreeMap<>();
            cost.forEach((currency, amount) -> amounts.put(
                    currency.getCurrencyCode(), amount.stripTrailingZeros().toPlainString()));
            return new Row(
                    key,
                    calls,
                    unfinished,
                    new TreeMap<>(refused),
                    new Tokens(input, output, cacheRead, cacheWrite),
                    amounts);
        }
    }
}
