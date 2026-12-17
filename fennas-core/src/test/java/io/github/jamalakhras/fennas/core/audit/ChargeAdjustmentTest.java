package io.github.jamalakhras.fennas.core.audit;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.money.Prices;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChargeAdjustmentTest {

    private static final Clock CLOCK = Clock.fixed(Records.TIME, ZoneOffset.UTC);
    private static final String TRACE = "trace";
    private static final String TENANT = Records.intent(TRACE).tenant();
    private static final Money ORIGINAL = Records.outcome(TRACE).cost();
    private static final Money CORRECTED = Prices.usd("0.004");
    private static final Money FINAL = Prices.usd("0.007");
    private static final AuditLog.Limits LIMITS =
            new AuditLog.Limits(100, Duration.ofHours(1), 100, Duration.ofSeconds(5));

    @Test
    void forcesTheOriginalAndCorrectionProofsThenReplaysTheExactSupersededWrite() throws IOException {
        MemorySink sink = new MemorySink();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        try (AuditLog log = open(sink)) {
            settle(log, TRACE, AttemptEvidence.Dispatch.DISPATCHED, AttemptEvidence.Accounting.MEASURED);
            assertThat(log.findAttemptByTrace(TENANT, TRACE).orElseThrow().effectiveCharge())
                    .isEqualTo(ORIGINAL);
            assertState(
                    log.adjustCharge("another", TRACE, first, ORIGINAL, CORRECTED),
                    ChargeAdjustmentResult.State.NOT_FOUND);
            assertState(
                    log.adjustCharge(TENANT, TRACE, first, ORIGINAL, CORRECTED, ignored -> false),
                    ChargeAdjustmentResult.State.CAPACITY);
            ChargeAdjustmentResult applied = log.adjustCharge(TENANT, TRACE, first, ORIGINAL, CORRECTED);
            assertThat(applied.state()).isEqualTo(ChargeAdjustmentResult.State.APPLIED);
            var appliedReference = requireNonNull(applied.reference());
            var adjustment = requireNonNull(applied.adjustment());
            assertThat(requireNonNull(appliedReference.seal()).signedBy(TestKeys.PUBLIC_KEY))
                    .isTrue();
            assertThat(requireNonNull(appliedReference.proof()).verifies()).isTrue();
            assertThat(adjustment.previousAdjustmentHash()).isNull();
            assertState(
                    log.adjustCharge(TENANT, "different", first, ORIGINAL, CORRECTED),
                    ChargeAdjustmentResult.State.CONFLICT);
            assertState(log.adjustCharge(TENANT, TRACE, first, ORIGINAL, FINAL), ChargeAdjustmentResult.State.CONFLICT);
            assertState(
                    log.adjustCharge(TENANT, TRACE, first, FINAL, CORRECTED), ChargeAdjustmentResult.State.CONFLICT);
            assertState(
                    log.adjustCharge(TENANT, TRACE, second, ORIGINAL, FINAL), ChargeAdjustmentResult.State.CONFLICT);
            ChargeAdjustmentResult later = log.adjustCharge(TENANT, TRACE, second, CORRECTED, FINAL);
            assertThat(later.state()).isEqualTo(ChargeAdjustmentResult.State.APPLIED);
            assertThat(requireNonNull(later.adjustment()).previousAdjustmentHash())
                    .isEqualTo(appliedReference.leafHash());
            assertThatThrownBy(() -> log.append(adjustment)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(Trails.verify(sink.entries()).intact()).isTrue();
        try (AuditLog recovered = open(MemorySink.replaying(sink.entries()))) {
            assertThat(recovered.chargeAdjustments()).hasSize(2);
            ChargeAdjustmentResult replay =
                    recovered.adjustCharge(TENANT, TRACE, first, ORIGINAL, CORRECTED, ignored -> {
                        throw new AssertionError("replay must not preflight the budget again");
                    });
            assertThat(replay.state()).isEqualTo(ChargeAdjustmentResult.State.REPLAY);
            assertThat(requireNonNull(replay.adjustment()).correctedTotal()).isEqualTo(CORRECTED);
            AttemptReceipt receipt = recovered.findAttemptByTrace(TENANT, TRACE).orElseThrow();
            assertThat(receipt.evidence().charge()).isEqualTo(ORIGINAL);
            assertThat(receipt.effectiveCharge()).isEqualTo(FINAL);
            assertThat(requireNonNull(receipt.latestAdjustment()).originalOutcomeHash())
                    .isEqualTo(requireNonNull(receipt.outcomeReference()).leafHash());
            var adjustmentReference = requireNonNull(receipt.adjustmentReference());
            assertThat(requireNonNull(adjustmentReference.proof()).verifies()).isTrue();
        }
    }

    @Test
    void correctsAKnownConservativeTimeoutChargeWithoutAttestingDispatch() throws IOException {
        try (AuditLog log = open(new MemorySink())) {
            Outcome timeout = new Outcome(
                    TRACE, Records.TIME, Outcome.Result.TIMED_OUT, null, null, ORIGINAL, Duration.ofSeconds(1), null);
            settle(log, timeout, AttemptEvidence.Dispatch.UNKNOWN, AttemptEvidence.Accounting.CONSERVATIVE);
            assertThat(log.adjustCharge(TENANT, TRACE, UUID.randomUUID(), ORIGINAL, CORRECTED)
                            .state())
                    .isEqualTo(ChargeAdjustmentResult.State.APPLIED);
            AttemptReceipt receipt = log.findAttemptByTrace(TENANT, TRACE).orElseThrow();
            assertThat(receipt.evidence().dispatch()).isEqualTo(AttemptEvidence.Dispatch.UNKNOWN);
            assertThat(receipt.evidence().result()).isEqualTo(AttemptEvidence.Result.FAILURE);
            assertThat(receipt.evidence().charge()).isEqualTo(ORIGINAL);
            assertThat(receipt.effectiveCharge()).isEqualTo(CORRECTED);
        }
    }

    @Test
    void refusesInvalidAmountsAndIneligibleAttemptsWithoutWritingACorrection() throws IOException {
        try (AuditLog log = open(new MemorySink())) {
            settle(log, TRACE, AttemptEvidence.Dispatch.DISPATCHED, AttemptEvidence.Accounting.CONSERVATIVE);
            assertIneligible(log, TRACE, ORIGINAL, ORIGINAL);
            assertIneligible(log, TRACE, ORIGINAL, new Money(-1, ORIGINAL.currency()));
            assertIneligible(log, TRACE, ORIGINAL, new Money(1, Currency.getInstance("EUR")));

            settle(log, "unknown", AttemptEvidence.Dispatch.UNKNOWN, AttemptEvidence.Accounting.CONSERVATIVE);
            assertIneligible(log, "unknown", ORIGINAL, CORRECTED);
            Outcome inconsistent = new Outcome(
                    "unmeasured",
                    Records.TIME,
                    Outcome.Result.TIMED_OUT,
                    null,
                    null,
                    ORIGINAL,
                    Duration.ofSeconds(1),
                    null);
            settle(log, inconsistent, AttemptEvidence.Dispatch.UNKNOWN, AttemptEvidence.Accounting.MEASURED);
            assertIneligible(log, inconsistent.id(), ORIGINAL, CORRECTED);
            settle(log, "zero", AttemptEvidence.Dispatch.DISPATCHED, AttemptEvidence.Accounting.ZERO);
            assertIneligible(log, "zero", ORIGINAL, CORRECTED);
            settle(log, "fallback", AttemptEvidence.Dispatch.DISPATCHED, AttemptEvidence.Accounting.MEASURED);
            log.append(Records.intent("fallback.1"));
            assertIneligible(log, "fallback", ORIGINAL, CORRECTED);
            assertThat(log.chargeAdjustments()).isEmpty();
        }
    }

    @Test
    void keepsTheBoundedIndexAndDisallowsCorrectionsToUnsealedOriginalsAfterRestart() throws IOException {
        MemorySink sink = new MemorySink();
        AuditLog.Limits capacity = LIMITS.withAttemptCapacity(1);
        UUID id = UUID.randomUUID();
        try (AuditLog log = AuditLog.start(sink, TestKeys.KEYS, CLOCK, true, capacity)) {
            settle(log, TRACE, AttemptEvidence.Dispatch.DISPATCHED, AttemptEvidence.Accounting.MEASURED);
            assertThat(log.adjustCharge(TENANT, TRACE, id, ORIGINAL, CORRECTED).state())
                    .isEqualTo(ChargeAdjustmentResult.State.APPLIED);
            assertState(
                    log.adjustCharge(TENANT, TRACE, UUID.randomUUID(), CORRECTED, FINAL),
                    ChargeAdjustmentResult.State.CAPACITY);
            assertThat(log.adjustCharge(TENANT, TRACE, id, ORIGINAL, CORRECTED).state())
                    .isEqualTo(ChargeAdjustmentResult.State.REPLAY);
        }
        List<AuditEntry> unsigned =
                sink.entries().stream().takeWhile(AuditRecord.class::isInstance).toList();
        try (AuditLog recovered = open(MemorySink.replaying(unsigned))) {
            assertIneligible(recovered, TRACE, ORIGINAL, CORRECTED);
        }
    }

    @Test
    void refusesAnUnsignedOrForgedCorrectionAndPinsTheHistoricalSigningKey() throws IOException {
        MemorySink sink = new MemorySink();
        try (AuditLog log = open(sink)) {
            settle(log, TRACE, AttemptEvidence.Dispatch.DISPATCHED, AttemptEvidence.Accounting.MEASURED);
            assertThat(log.adjustCharge(TENANT, TRACE, UUID.randomUUID(), ORIGINAL, CORRECTED)
                            .state())
                    .isEqualTo(ChargeAdjustmentResult.State.APPLIED);
        }
        var history = new ArrayList<>(sink.entries());
        Seal seal = (Seal) history.removeLast();
        assertThat(Trails.verify(history).intact()).isFalse();
        assertThatThrownBy(() -> open(MemorySink.replaying(history)))
                .isInstanceOf(IOException.class)
                .hasRootCauseMessage("The audit trail contains an unsigned charge adjustment");
        history.add(seal.withSignature(Base64.getEncoder().encodeToString(new byte[64])));
        assertThatThrownBy(() -> open(MemorySink.replaying(history)))
                .isInstanceOf(IOException.class)
                .hasRootCauseMessage("A charge adjustment's signed batch does not follow the audit trail");

        AuditKeys.NewKeys rotated = AuditKeys.generate(new SecureRandom());
        AuditKeys missingPin = AuditKeys.of(rotated.publicKey(), rotated.signingKey(), rotated.hmacKey());
        assertThatThrownBy(() -> AuditLog.start(MemorySink.replaying(sink.entries()), missingPin, CLOCK, true, LIMITS))
                .isInstanceOf(IOException.class)
                .hasRootCauseMessage("Missing trusted audit public key " + TestKeys.KEYS.keyId()
                        + " for a charge adjustment; configure its prior public key");
        AuditKeys withPin = AuditKeys.of(
                rotated.publicKey(), rotated.signingKey(), rotated.hmacKey(), List.of(TestKeys.NEW.publicKey()));
        try (AuditLog recovered = AuditLog.start(MemorySink.replaying(sink.entries()), withPin, CLOCK, true, LIMITS)) {
            var applied = recovered.adjustCharge(TENANT, TRACE, UUID.randomUUID(), CORRECTED, FINAL);
            assertThat(applied.state()).isEqualTo(ChargeAdjustmentResult.State.APPLIED);
            var rotatedReference = requireNonNull(applied.reference());
            assertThat(requireNonNull(rotatedReference.seal()).signedBy(AuditKeys.publicKey(rotated.publicKey())))
                    .isTrue();
        }
    }

    private static AuditLog open(MemorySink sink) throws IOException {
        return AuditLog.start(sink, TestKeys.KEYS, CLOCK, true, LIMITS);
    }

    private static void settle(
            AuditLog log, String trace, AttemptEvidence.Dispatch dispatch, AttemptEvidence.Accounting accounting) {
        settle(log, Records.outcome(trace), dispatch, accounting);
    }

    private static void settle(
            AuditLog log, Outcome outcome, AttemptEvidence.Dispatch dispatch, AttemptEvidence.Accounting accounting) {
        Intent intent = Records.intent(outcome.id());
        var claim = log.claimAttempt(
                TENANT, UUID.randomUUID(), null, new byte[0], "anthropic", false, outcome.id(), intent.requestHmac());
        log.append(intent);
        log.append(outcome);
        var result = outcome.result() == Outcome.Result.RESPONDED
                ? AttemptEvidence.Result.SUCCESS
                : AttemptEvidence.Result.FAILURE;
        log.recordAttempt(
                claim.attempt(),
                new AttemptEvidence(
                        AttemptEvidence.Admission.ADMITTED,
                        dispatch,
                        result,
                        accounting,
                        null,
                        null,
                        null,
                        null,
                        outcome.cost(),
                        null,
                        null));
    }

    private static void assertIneligible(AuditLog log, String trace, Money current, Money corrected) {
        assertState(
                log.adjustCharge(TENANT, trace, UUID.randomUUID(), current, corrected),
                ChargeAdjustmentResult.State.INELIGIBLE);
    }

    private static void assertState(ChargeAdjustmentResult result, ChargeAdjustmentResult.State state) {
        assertThat(result.state()).isEqualTo(state);
        assertThat(result.adjustment()).isNull();
        assertThat(result.reference()).isNull();
    }
}
