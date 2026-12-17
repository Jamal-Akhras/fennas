package io.github.jamalakhras.fennas.gateway.audit;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.audit.AttemptClaim;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AttemptReceipt;
import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.AuditLog;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.money.Money;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AttemptLedgerTest {

    private static final Clock CLOCK = Clock.fixed(Samples.TIME, ZoneOffset.UTC);
    private static final UUID REQUEST = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final String SECRET_KEY = "customer-retry-key-for-this-step";
    private static final String BODY = "the private request body";

    @TempDir
    private Path directory;

    @Test
    void verifiesUnchangedBytesWrittenByTheTaggedV010AuditWriter() throws Exception {
        // Generated from tag v0.1.0 (cccde0d), using its AuditLog, AuditJson and sample records.
        try (InputStream trail = Objects.requireNonNull(getClass().getResourceAsStream("/audit/v0.1.0-signed.jsonl"));
                InputStream publicKey =
                        Objects.requireNonNull(getClass().getResourceAsStream("/audit/v0.1.0-public-key.txt"))) {
            Path file = directory.resolve("fennas-audit-00000001.jsonl");
            Files.copy(trail, file);
            byte[] original = Files.readAllBytes(file);
            var key = AuditKeys.publicKey(new String(publicKey.readAllBytes(), StandardCharsets.US_ASCII));

            var report = AuditDirectory.verify(directory, key);

            assertThat(report.intact()).isTrue();
            assertThat(report.warnings()).isEmpty();
            assertThat(report.records()).isEqualTo(8);
            assertThat(report.batches()).isPositive();
            assertThat(Files.readAllBytes(file)).isEqualTo(original);
        }
    }

    @Test
    void forcesAnAsyncClaimAndRestoresItsSignedEvidenceAndReplayIndex() throws Exception {
        Currency usd = Currency.getInstance("USD");
        AttemptEvidence measured = new AttemptEvidence(
                AttemptEvidence.Admission.ADMITTED,
                AttemptEvidence.Dispatch.DISPATCHED,
                AttemptEvidence.Result.SUCCESS,
                AttemptEvidence.Accounting.MEASURED,
                null,
                new Money(20, usd),
                new Money(20, usd),
                new Money(17, usd),
                new Money(3, usd),
                LocalDate.of(2026, 12, 15),
                Period.DAILY);

        try (AuditLog audit = open()) {
            AttemptClaim first = claim(audit, "one", REQUEST, SECRET_KEY, BODY, "trace-one");
            assertThat(first.state()).isEqualTo(AttemptClaim.State.NEW);
            assertThat(Files.readString(AuditDirectory.files(directory).getFirst()))
                    .contains("trace-one")
                    .doesNotContain(BODY, SECRET_KEY);
            AttemptReceipt receipt = audit.findAttempt("one", REQUEST).orElseThrow();
            assertThat(receipt.latest().sequence()).isZero();
            assertThat(receipt.evidence().dispatch()).isEqualTo(AttemptEvidence.Dispatch.UNKNOWN);
            audit.recordAttempt(first.attempt(), measured);
            assertThat(claim(audit, "two", REQUEST, SECRET_KEY, BODY, "trace-two")
                            .state())
                    .isEqualTo(AttemptClaim.State.NEW);
            assertThat(audit.findAttemptByTrace("two", "trace-one")).isEmpty();
        }

        try (AuditLog audit = open()) {
            AttemptClaim replay = claim(audit, "one", UUID.randomUUID(), SECRET_KEY, BODY, "unused");
            assertThat(replay.state()).isEqualTo(AttemptClaim.State.REPLAY);
            assertThat(replay.attempt().traceId()).isEqualTo("trace-one");
            assertThat(replay.evidence()).isEqualTo(measured);
            assertThat(claim(audit, "one", REQUEST, SECRET_KEY, "a changed body", "unused")
                            .state())
                    .isEqualTo(AttemptClaim.State.CONFLICT);
            assertThat(claim(audit, "one", REQUEST, null, BODY, "unused").state())
                    .isEqualTo(AttemptClaim.State.CONFLICT);
            AttemptReceipt receipt = audit.findAttempt("one", REQUEST).orElseThrow();
            assertThat(receipt.intentSeal()).isNotNull();
            assertThat(receipt.latestSeal()).isNotNull();
            assertThat(receipt.intentProof())
                    .isNotNull()
                    .satisfies(proof -> assertThat(proof.verifies()).isTrue());
            assertThat(receipt.latestProof())
                    .isNotNull()
                    .satisfies(proof -> assertThat(proof.verifies()).isTrue());
            var key = AuditKeys.publicKey(Samples.NEW_KEYS.publicKey());
            assertThat(receipt.latestSeal())
                    .satisfies(seal -> assertThat(seal.signedBy(key)).isTrue());
            String receiptJson = AuditJson.writeReceiptEvent(receipt.intent());
            assertThat(receiptJson)
                    .contains("claimCommitment")
                    .doesNotContain("lookup", "fingerprint", SECRET_KEY, BODY);
            assertThat(AuditJson.read(AuditJson.write(receipt.latest()))).isEqualTo(receipt.latest());
            assertThat(audit.findAttempt("two", REQUEST).orElseThrow().attempt().traceId())
                    .isEqualTo("trace-two");
            assertThat(AuditDirectory.verify(directory, key).intact()).isTrue();
        }
    }

    @Test
    void concurrentKeyClaimsAdmitOnlyOneExecution() throws Exception {
        try (AuditLog audit = open();
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> claim(audit, "one", REQUEST, SECRET_KEY, BODY, "first"));
            var second = executor.submit(() -> claim(audit, "one", UUID.randomUUID(), SECRET_KEY, BODY, "second"));
            AttemptClaim a = first.get(5, TimeUnit.SECONDS);
            AttemptClaim b = second.get(5, TimeUnit.SECONDS);
            assertThat(a.attempt()).isEqualTo(b.attempt());
            assertThat(new AttemptClaim.State[] {a.state(), b.state()})
                    .containsExactlyInAnyOrder(AttemptClaim.State.NEW, AttemptClaim.State.REPLAY);
        }
    }

    @Test
    void restartRefusesToDiscardClaimsAtALoweredCapacity() throws Exception {
        UUID next = UUID.randomUUID();
        try (AuditLog audit = open()) {
            claim(audit, "one", REQUEST, "first", BODY, "trace-one");
            claim(audit, "one", next, "second", BODY, "trace-two");
        }

        assertThatThrownBy(() -> open(1))
                .isInstanceOf(IOException.class)
                .hasRootCauseMessage("The audit trail exceeds its receipt index capacity of 1");

        try (AuditLog audit = open(2)) {
            assertThat(audit.findAttempt("one", REQUEST)).isPresent();
            assertThat(audit.findAttempt("one", next)).isPresent();
            assertThat(claim(audit, "one", next, "second", BODY, "retry").state())
                    .isEqualTo(AttemptClaim.State.REPLAY);
        }
    }

    @Test
    void uuidOnlyReceiptsBindTheOrdinaryAuditRecordsWithoutExposingTheirContent() throws Exception {
        Intent intent = Samples.intent("trace");
        try (AuditLog audit = open()) {
            var claim = audit.claimAttempt(
                    intent.tenant(), REQUEST, null, new byte[0], "anthropic", false, intent.id(), intent.requestHmac());
            audit.append(intent);
            audit.append(Samples.outcome(intent.id()));
            audit.recordAttempt(claim.attempt(), claim.evidence());
        }

        try (AuditLog audit = open()) {
            AttemptReceipt receipt = audit.findAttempt(intent.tenant(), REQUEST).orElseThrow();
            assertThat(receipt.intent().requestCommitment()).isNotNull();
            assertThat(receipt.intent().claimCommitment()).isNull();
            assertThat(receipt.intentReference()).isNotNull().satisfies(reference -> {
                assertThat(reference.leafHash()).isEqualTo(receipt.latest().intentHash());
                assertThat(reference.proof())
                        .isNotNull()
                        .satisfies(proof -> assertThat(proof.verifies()).isTrue());
            });
            assertThat(receipt.outcomeReference()).isNotNull().satisfies(reference -> {
                assertThat(reference.leafHash()).isEqualTo(receipt.latest().outcomeHash());
                assertThat(reference.proof())
                        .isNotNull()
                        .satisfies(proof -> assertThat(proof.verifies()).isTrue());
            });
        }
    }

    @Test
    void correctionPreservesTheOriginalAndReplaysExactlyAfterRotation() throws Exception {
        var intent = Samples.intent("trace-adjusted");
        var outcome = Samples.outcome(intent.id());
        Money original = outcome.cost();
        Money corrected = new Money(123, original.currency());
        Money finalTotal = new Money(456, original.currency());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        ChargeAdjustmentResult applied;
        try (AuditLog audit = open()) {
            var claim = audit.claimAttempt(
                    intent.tenant(), REQUEST, null, new byte[0], "anthropic", false, intent.id(), intent.requestHmac());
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
                            original,
                            null,
                            null));
            assertThat(audit.adjustCharge("wrong-tenant", intent.id(), first, original, corrected)
                            .state())
                    .isEqualTo(ChargeAdjustmentResult.State.NOT_FOUND);
            assertThat(audit.adjustCharge(intent.tenant(), intent.id(), first, original, corrected, ignored -> false)
                            .state())
                    .isEqualTo(ChargeAdjustmentResult.State.CAPACITY);
            applied = audit.adjustCharge(intent.tenant(), intent.id(), first, original, corrected);
            assertThat(applied.state()).isEqualTo(ChargeAdjustmentResult.State.APPLIED);
            var reference = requireNonNull(applied.reference());
            assertThat(requireNonNull(reference.proof()).verifies()).isTrue();
            assertThat(requireNonNull(reference.seal()).signedBy(AuditKeys.publicKey(Samples.NEW_KEYS.publicKey())))
                    .isTrue();
            var adjustment = requireNonNull(applied.adjustment());
            assertThat(AuditJson.read(AuditJson.write(adjustment))).isEqualTo(adjustment);
            assertThat(audit.adjustCharge(intent.tenant(), intent.id(), first, original, finalTotal)
                            .state())
                    .isEqualTo(ChargeAdjustmentResult.State.CONFLICT);
            assertThat(audit.adjustCharge(intent.tenant(), intent.id(), second, original, finalTotal)
                            .state())
                    .isEqualTo(ChargeAdjustmentResult.State.CONFLICT);
        }

        AuditKeys.NewKeys next = AuditKeys.generate(new SecureRandom());
        AuditKeys untrusted = AuditKeys.of(next.publicKey(), next.signingKey(), next.hmacKey());
        assertThatThrownBy(() -> AuditLog.start(JsonLinesAuditSink.open(directory), untrusted, CLOCK, false))
                .isInstanceOf(IOException.class);
        AuditKeys trusted = AuditKeys.of(
                next.publicKey(), next.signingKey(), next.hmacKey(), List.of(Samples.NEW_KEYS.publicKey()));
        try (AuditLog audit = AuditLog.start(JsonLinesAuditSink.open(directory), trusted, CLOCK, false)) {
            assertThat(audit.chargeAdjustments()).containsExactly(requireNonNull(applied.adjustment()));
            var latest = audit.adjustCharge(intent.tenant(), intent.id(), second, corrected, finalTotal);
            assertThat(latest.state()).isEqualTo(ChargeAdjustmentResult.State.APPLIED);
            var latestAdjustment = requireNonNull(latest.adjustment());
            assertThat(latestAdjustment.previousAdjustmentHash())
                    .isEqualTo(requireNonNull(applied.reference()).leafHash());
            var replay = audit.adjustCharge(intent.tenant(), intent.id(), first, original, corrected, ignored -> false);
            assertThat(replay.state()).isEqualTo(ChargeAdjustmentResult.State.REPLAY);
            assertThat(replay.reference()).isEqualTo(applied.reference());
            var receipt = audit.findAttempt(intent.tenant(), REQUEST).orElseThrow();
            assertThat(receipt.evidence().charge()).isEqualTo(original);
            assertThat(requireNonNull(receipt.outcomeReference()).leafHash())
                    .isEqualTo(latestAdjustment.originalOutcomeHash());
            assertThat(receipt.effectiveCharge()).isEqualTo(finalTotal);
            assertThat(receipt.latestAdjustment()).isEqualTo(latest.adjustment());
            assertThat(receipt.adjustmentReference()).isEqualTo(latest.reference());
        }
        List<ChargeAdjustment> snapshot;
        try (AuditLog audit = AuditLog.start(JsonLinesAuditSink.open(directory), trusted, CLOCK, false)) {
            snapshot = audit.chargeAdjustments();
            assertThat(snapshot).hasSize(2);
            assertThat(audit.findAttempt(intent.tenant(), REQUEST).orElseThrow().effectiveCharge())
                    .isEqualTo(finalTotal);
        }

        var originalKey = AuditKeys.publicKey(Samples.NEW_KEYS.publicKey());
        var rotatedKey = AuditKeys.publicKey(next.publicKey());
        var trustedKeys = List.of(originalKey, rotatedKey);
        assertThat(AuditDirectory.verify(directory, rotatedKey).intact()).isFalse();
        assertThat(AuditDirectory.verify(directory, trustedKeys).intact()).isTrue();
        var originalOnly =
                UsageReport.of(directory, intent.time(), intent.time().plusSeconds(1), UsageReport.Grouping.TENANT);
        assertThat(originalOnly.rows())
                .singleElement()
                .satisfies(row -> assertThat(row.cost())
                        .containsEntry(
                                original.currency().getCurrencyCode(),
                                original.toBigDecimal().stripTrailingZeros().toPlainString()));
        var report = UsageReport.withVerifiedAdjustments(directory, null, null, "tenant", CLOCK, trustedKeys);
        assertThat(report.rows()).singleElement().satisfies(row -> {
            assertThat(row.key()).isEqualTo(intent.tenant());
            assertThat(row.calls()).isEqualTo(1L);
            assertThat(row.cost())
                    .containsEntry(
                            finalTotal.currency().getCurrencyCode(),
                            finalTotal.toBigDecimal().stripTrailingZeros().toPlainString());
        });

        Path last = AuditDirectory.files(directory).getLast();
        var lines = Files.readAllLines(last);
        String sealed = lines.getLast();
        Seal seal = (Seal) AuditJson.read(sealed);
        String invalidSignature = java.util.Base64.getEncoder().encodeToString(new byte[64]);
        lines.set(lines.size() - 1, sealed.replace(seal.signature(), invalidSignature));
        Files.write(last, lines);
        assertThatThrownBy(
                        () -> UsageReport.withVerifiedAdjustments(directory, null, null, "tenant", CLOCK, trustedKeys))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("invalid signature");
        int correctionLine = lines.size() - 2;
        String recordedAmount = finalTotal.toBigDecimal().stripTrailingZeros().toPlainString();
        assertThat(lines.get(correctionLine)).contains(recordedAmount);
        lines.set(correctionLine, lines.get(correctionLine).replace(recordedAmount, "0.004"));
        Files.write(last, lines);
        assertThat(UsageReport.withAdjustments(directory, null, null, "tenant", CLOCK, snapshot))
                .isEqualTo(report);

        lines.removeLast();
        Files.write(last, lines);
        assertThatThrownBy(
                        () -> UsageReport.withVerifiedAdjustments(directory, null, null, "tenant", CLOCK, trustedKeys))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("are not sealed");
        assertThatThrownBy(() -> AuditLog.start(JsonLinesAuditSink.open(directory), trusted, CLOCK, false))
                .isInstanceOf(IOException.class)
                .hasRootCauseMessage("The audit trail contains an unsigned charge adjustment");
        assertThat(Files.readAllLines(last)).containsExactlyElementsOf(lines);
    }

    private AuditLog open() throws IOException {
        return open(AuditLog.DEFAULT_ATTEMPT_CAPACITY);
    }

    private AuditLog open(int capacity) throws IOException {
        return AuditLog.start(JsonLinesAuditSink.open(directory), Samples.KEYS, CLOCK, false, capacity);
    }

    private static AttemptClaim claim(
            AuditLog audit, String tenant, UUID request, @Nullable String key, String body, String trace) {
        return audit.claimAttempt(tenant, request, key, body.getBytes(StandardCharsets.UTF_8), "openai", false, trace);
    }
}
