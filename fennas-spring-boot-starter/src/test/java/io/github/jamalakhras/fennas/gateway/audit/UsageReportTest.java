package io.github.jamalakhras.fennas.gateway.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AuditLog;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.gateway.audit.UsageReport.Grouping;
import io.github.jamalakhras.fennas.gateway.audit.UsageReport.Row;
import io.github.jamalakhras.fennas.gateway.audit.UsageReport.Tokens;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UsageReportTest {

    private static final Instant NOVEMBER = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant DECEMBER = Instant.parse("2026-12-01T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(Samples.TIME, ZoneOffset.UTC);

    @TempDir
    private Path directory;

    @BeforeEach
    void writeTrail() throws Exception {
        try (AuditLog log = AuditLog.start(JsonLinesAuditSink.open(directory), Samples.KEYS, CLOCK, true)) {
            log.append(Samples.intent("answered"));
            log.append(Samples.outcome("answered"));
            log.append(Samples.refused("refused"));
            log.append(Samples.intent("cut-off"));
            log.append(Samples.intent("estimated"));
            log.append(new Outcome(
                    "estimated",
                    Samples.TIME,
                    Outcome.Result.DRY_RUN,
                    null,
                    null,
                    Samples.outcome("x").cost(),
                    Duration.ZERO,
                    null));
        }
    }

    @Test
    void sumsCallsRefusalsTokensAndCostForEachTenant() throws Exception {
        UsageReport report = UsageReport.of(directory, NOVEMBER, DECEMBER, Grouping.TENANT);

        assertThat(report.by()).isEqualTo("tenant");
        assertThat(report.rows())
                .containsExactly(new Row(
                        "support-bot",
                        1,
                        1,
                        Map.of("policy_denied", 1L),
                        new Tokens(812, 304, 0, 0),
                        Map.of("USD", "0.006996")));
    }

    @Test
    void reportsOnlyRecordsAndCorrectionsAtTheSamePublishedPosition(@TempDir Path trail) throws Exception {
        var intent = Samples.intent("tracked");
        var outcome = Samples.outcome(intent.id());
        Money corrected = new Money(42, outcome.cost().currency());
        AuditLog.UsageSnapshot before;
        try (AuditLog audit = AuditLog.start(JsonLinesAuditSink.open(trail), Samples.KEYS, CLOCK, true)) {
            var claim = audit.claimAttempt(
                    intent.tenant(),
                    UUID.randomUUID(),
                    null,
                    new byte[0],
                    "anthropic",
                    false,
                    intent.id(),
                    intent.requestHmac());
            audit.append(intent);
            audit.append(outcome);
            audit.recordAttempt(
                    claim.attempt(),
                    new AttemptEvidence(
                            AttemptEvidence.Admission.ADMITTED,
                            AttemptEvidence.Dispatch.DISPATCHED,
                            AttemptEvidence.Result.SUCCESS,
                            AttemptEvidence.Accounting.MEASURED,
                            null,
                            null,
                            null,
                            null,
                            outcome.cost(),
                            null,
                            null));
            before = audit.usageSnapshot();
            assertThat(audit.adjustCharge(intent.tenant(), intent.id(), UUID.randomUUID(), outcome.cost(), corrected)
                            .state())
                    .isEqualTo(ChargeAdjustmentResult.State.APPLIED);
        }
        // A restarted writer appends to a new segment before the old report finishes reading.
        try (AuditLog restarted = AuditLog.start(JsonLinesAuditSink.open(trail), Samples.KEYS, CLOCK, true)) {
            var afterCorrection = restarted.usageSnapshot();
            restarted.append(Samples.intent("next"));
            restarted.append(Samples.outcome("next"));
            var afterBoth = restarted.usageSnapshot();
            assertSnapshot(trail, before, 1, "0.006996");
            assertSnapshot(trail, afterCorrection, 1, "0.000000042");
            assertSnapshot(trail, afterBoth, 2, "0.006996042");
            assertThatThrownBy(() -> UsageReport.atSnapshot(
                            trail,
                            null,
                            null,
                            "tenant",
                            CLOCK,
                            new AuditLog.UsageSnapshot(afterBoth.entryCount() + 100, afterBoth.adjustments())))
                    .isInstanceOf(java.io.IOException.class)
                    .hasMessageContaining("before the published usage position");
        }
    }

    private static void assertSnapshot(Path trail, AuditLog.UsageSnapshot snapshot, long calls, String cost)
            throws Exception {
        var row = UsageReport.atSnapshot(trail, null, null, "tenant", CLOCK, snapshot)
                .rows()
                .getFirst();
        assertThat(row.calls()).isEqualTo(calls);
        assertThat(row.cost()).containsEntry("USD", cost);
    }

    @Test
    void tornTailOfAnOlderSegmentDoesNotConsumeTheSnapshotCutoff() throws Exception {
        Files.writeString(AuditDirectory.files(directory).getLast(), "{", StandardOpenOption.APPEND);
        try (AuditLog writer = AuditLog.start(JsonLinesAuditSink.open(directory), Samples.KEYS, CLOCK, true)) {
            writer.append(Samples.intent("after-crash"));
            writer.append(Samples.outcome("after-crash"));
            var cutoff = writer.usageSnapshot();
            writer.append(Samples.intent("later"));
            writer.append(Samples.outcome("later"));
            assertSnapshot(directory, cutoff, 2, "0.013992");
        }
    }

    @Test
    void groupsByModelKeyOrDay() throws Exception {
        assertThat(UsageReport.of(directory, NOVEMBER, DECEMBER, Grouping.MODEL).rows())
                .extracting(Row::key, Row::calls)
                .containsExactly(tuple("claude-sonnet", 1L), tuple("gpt", 0L));
        assertThat(UsageReport.of(directory, NOVEMBER, DECEMBER, Grouping.KEY).rows())
                .extracting(Row::key)
                .containsExactly("k7Qm2xPa4bZr");
        assertThat(UsageReport.of(directory, NOVEMBER, DECEMBER, Grouping.DAY).rows())
                .extracting(Row::key)
                .containsExactly("2026-11-02");
    }

    @Test
    void groupsByUserAndSumsTheRestAsUnattributed(@TempDir Path trail) throws Exception {
        try (AuditLog log = AuditLog.start(JsonLinesAuditSink.open(trail), Samples.KEYS, CLOCK, true)) {
            log.append(Samples.attributed("first"));
            log.append(Samples.outcome("first"));
            log.append(Samples.attributed("second"));
            log.append(Samples.outcome("second"));
            log.append(Samples.intent("anonymous"));
            log.append(Samples.outcome("anonymous"));
        }

        assertThat(UsageReport.of(trail, NOVEMBER, DECEMBER, Grouping.USER).rows())
                .containsExactly(
                        new Row(Samples.USER, 2, 0, Map.of(), new Tokens(1_624, 608, 0, 0), Map.of("USD", "0.013992")),
                        new Row("unattributed", 1, 0, Map.of(), new Tokens(812, 304, 0, 0), Map.of("USD", "0.006996")));
    }

    @Test
    void leavesOutRequestsOutsideThePeriod() throws Exception {
        assertThat(UsageReport.of(directory, DECEMBER, DECEMBER.plusSeconds(86_400), Grouping.TENANT)
                        .rows())
                .isEmpty();
        assertThat(UsageReport.of(directory, NOVEMBER, Samples.TIME, Grouping.TENANT)
                        .rows())
                .isEmpty();
    }

    @Test
    void readsDatesAndDefaultsToThisMonth() throws Exception {
        UsageReport report = UsageReport.of(directory, null, null, "day", CLOCK);

        assertThat(report.from()).isEqualTo(NOVEMBER);
        assertThat(report.to()).isEqualTo(Instant.parse("2026-11-03T00:00:00Z"));
        assertThat(UsageReport.of(directory, "2026-11-02", "2026-11-03", "tenant", CLOCK)
                        .rows())
                .hasSize(1);
    }

    @Test
    void explainsABadQuery() {
        assertThatThrownBy(() -> UsageReport.of(directory, "November", null, "tenant", CLOCK))
                .hasMessage("from must be a date such as 2026-11-01, was November");
        assertThatThrownBy(() -> UsageReport.of(directory, "2026-11-02", "2026-11-02", "tenant", CLOCK))
                .hasMessage("from must be before to, which is the first day not included");
        assertThatThrownBy(() -> UsageReport.of(directory, null, null, "week", CLOCK))
                .hasMessage("by must be one of tenant, model, key, user, day, was week");
    }

    @Test
    void skipsALineStillBeingWritten() throws Exception {
        Path file = AuditDirectory.files(directory).getLast();
        Files.writeString(file, "{\"v\":1,\"type\":\"intent\",\"id\":\"half", StandardOpenOption.APPEND);

        assertThat(UsageReport.of(directory, NOVEMBER, DECEMBER, Grouping.TENANT)
                        .rows())
                .singleElement()
                .extracting(Row::calls)
                .isEqualTo(1L);
    }
}
