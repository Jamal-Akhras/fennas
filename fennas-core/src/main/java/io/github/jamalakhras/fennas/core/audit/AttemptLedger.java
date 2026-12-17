package io.github.jamalakhras.fennas.core.audit;

import io.github.jamalakhras.fennas.core.money.Money;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/** Rebuilt from the audit trail; only records acknowledged by the sink become visible. */
final class AttemptLedger {

    private static final byte[] REQUEST_DOMAIN = utf8("fennas attempt fingerprint v1\0");
    private static final byte[] KEY_DOMAIN = utf8("fennas idempotency lookup v1\0");
    private static final byte[] SEPARATOR = {0};

    private final Map<Scope<UUID>, Tracked> requests = new HashMap<>();
    private final Map<Scope<String>, Tracked> traces = new HashMap<>();
    private final Map<Scope<String>, Tracked> replayKeys = new HashMap<>();
    private final Map<String, Tracked> ordinaryIntents = new HashMap<>();
    private final Map<Scope<UUID>, Ordinary> adjustments = new HashMap<>();
    private final Set<Scope<String>> pendingClaims = new HashSet<>();
    private final Set<Scope<UUID>> pendingAdjustments = new HashSet<>();
    private long publishedEntries;
    private final List<AuditRecord> unsealed = new ArrayList<>();
    private final int capacity;
    private final AuditKeys keys;
    private @Nullable Seal precedingSeal;

    AttemptLedger(int capacity, AuditKeys keys) {
        this.capacity = capacity;
        this.keys = keys;
    }

    synchronized boolean atCapacity() {
        return traces.size() >= capacity;
    }

    // Remove reservations atomically with publication; another caller need not wait for the owner to wake up.
    synchronized void reserveClaim(Attempt attempt) {
        if (pendingClaims.size() >= capacity - traces.size()) {
            throw new AuditUnavailableException("The audit receipt index is full", null);
        }
        pendingClaims.add(new Scope<>(attempt.tenant(), attempt.traceId()));
    }

    synchronized void releaseClaim(Attempt attempt) {
        pendingClaims.remove(new Scope<>(attempt.tenant(), attempt.traceId()));
    }

    synchronized boolean reserveAdjustment(ChargeAdjustment adjustment) {
        return pendingAdjustments.size() < capacity - adjustments.size()
                && pendingAdjustments.add(new Scope<>(adjustment.tenant(), adjustment.adjustmentId()));
    }

    synchronized void releaseAdjustment(ChargeAdjustment adjustment) {
        pendingAdjustments.remove(new Scope<>(adjustment.tenant(), adjustment.adjustmentId()));
    }

    synchronized AuditLog.UsageSnapshot usageSnapshot() {
        return new AuditLog.UsageSnapshot(publishedEntries, chargeAdjustments());
    }

    static AttemptEvent.ReplayKey replayKey(AuditKeys keys, Attempt attempt, String key, byte[] input) {
        byte[] tenant = utf8(attempt.tenant());
        String digest = Digests.HEX.formatHex(Digests.sha256(KEY_DOMAIN, tenant, SEPARATOR, utf8(key)));
        Fingerprint fingerprint = keys.fingerprint();
        fingerprint.add(REQUEST_DOMAIN);
        fingerprint.add(tenant);
        fingerprint.add(SEPARATOR);
        fingerprint.add(utf8(attempt.endpoint()));
        fingerprint.add(SEPARATOR);
        fingerprint.add(new byte[] {(byte) (attempt.dryRun() ? 1 : 0)});
        fingerprint.add(input);
        return new AttemptEvent.ReplayKey(digest, fingerprint.hex(), keys.hmacKeyId());
    }

    synchronized @Nullable AttemptClaim existing(Attempt attempt, AttemptEvent.@Nullable ReplayKey key) {
        UUID requestId = attempt.requestId();
        Tracked trace = traces.get(new Scope<>(attempt.tenant(), attempt.traceId()));
        Tracked previous = requestId == null ? trace : requests.get(new Scope<>(attempt.tenant(), requestId));
        if (previous == null) {
            previous = trace;
        }
        if (key != null) {
            Tracked keyed = replayKeys.get(new Scope<>(attempt.tenant(), key.digest()));
            if (keyed != null && (previous == null || previous == keyed)) {
                AttemptClaim.State state =
                        key.equals(keyed.intent.replayKey()) ? AttemptClaim.State.REPLAY : AttemptClaim.State.CONFLICT;
                return new AttemptClaim(state, keyed.intent.attempt(), keyed.latest.evidence());
            }
        }
        return previous == null
                ? null
                : new AttemptClaim(AttemptClaim.State.CONFLICT, previous.intent.attempt(), previous.latest.evidence());
    }

    synchronized AttemptEvent checkpoint(Attempt attempt, AttemptEvidence evidence, Instant now) {
        Tracked tracked = traces.get(new Scope<>(attempt.tenant(), attempt.traceId()));
        if (tracked == null || !tracked.intent.attempt().equals(attempt)) {
            throw new IllegalArgumentException("The attempt has not been claimed");
        }
        return new AttemptEvent(
                attempt,
                now,
                tracked.latest.sequence() + 1,
                evidence,
                null,
                null,
                hashOf(tracked.ordinaryIntent),
                hashOf(tracked.ordinaryOutcome));
    }

    synchronized ChargeAdjustmentResult prepareAdjustment(
            String tenant, String traceId, UUID id, Money expected, Money corrected, Instant now) {
        Scope<UUID> key = new Scope<>(tenant, id);
        Ordinary existing = adjustments.get(key);
        if (existing != null && existing.record() instanceof ChargeAdjustment adjustment) {
            if (!traceId.equals(adjustment.id())
                    || !expected.equals(adjustment.expectedCurrent())
                    || !corrected.equals(adjustment.correctedTotal())) {
                return rejected(ChargeAdjustmentResult.State.CONFLICT);
            }
            return new ChargeAdjustmentResult(
                    ChargeAdjustmentResult.State.REPLAY, adjustment, Ordinary.reference(existing, existing.leafHash()));
        }
        Tracked tracked = traces.get(new Scope<>(tenant, traceId));
        if (tracked == null) {
            return rejected(ChargeAdjustmentResult.State.NOT_FOUND);
        }
        Outcome outcome = tracked.adjustableOutcome();
        if (outcome == null
                || corrected.nanos() < 0
                || !outcome.cost().currency().equals(corrected.currency())
                || expected.equals(corrected)) {
            return rejected(ChargeAdjustmentResult.State.INELIGIBLE);
        }
        if (!expected.equals(tracked.effectiveCharge(outcome))) {
            return rejected(ChargeAdjustmentResult.State.CONFLICT);
        }
        if (adjustments.size() >= capacity) {
            return rejected(ChargeAdjustmentResult.State.CAPACITY);
        }
        ChargeAdjustment adjustment = new ChargeAdjustment(
                tenant,
                traceId,
                id,
                now,
                outcome.time(),
                expected,
                corrected,
                Objects.requireNonNull(tracked.latest.outcomeHash()),
                hashOf(tracked.adjustment),
                ChargeAdjustment.Reason.RECONCILIATION);
        return new ChargeAdjustmentResult(ChargeAdjustmentResult.State.APPLIED, adjustment, null);
    }

    synchronized boolean hasSignedSettlement(ChargeAdjustment adjustment) {
        return hasSignedSettlement(adjustment, false);
    }

    private boolean hasSignedSettlement(ChargeAdjustment adjustment, boolean replaying) {
        Tracked tracked = traces.get(new Scope<>(adjustment.tenant(), adjustment.id()));
        if (tracked == null
                || tracked.latestProof == null
                || tracked.ordinaryOutcome == null
                || tracked.ordinaryIntent == null) {
            return false;
        }
        ProofLocation outcome = tracked.ordinaryOutcome.proof();
        ProofLocation intent = tracked.ordinaryIntent.proof();
        return outcome != null
                && intent != null
                && verifySettlementSeal(outcome.batch().seal(), replaying)
                && verifySettlementSeal(intent.batch().seal(), replaying)
                && verifySettlementSeal(tracked.latestProof.batch().seal(), replaying);
    }

    private boolean verifySettlementSeal(Seal seal, boolean replaying) {
        return (replaying || keys.trusts(seal)) && keys.verifies(seal);
    }

    synchronized ChargeAdjustmentResult appliedAdjustment(ChargeAdjustment adjustment) {
        Ordinary record = adjustments.get(new Scope<>(adjustment.tenant(), adjustment.adjustmentId()));
        if (record == null || record.proof() == null) {
            throw new IllegalStateException("A durable adjustment must have a signed proof");
        }
        return new ChargeAdjustmentResult(
                ChargeAdjustmentResult.State.APPLIED, adjustment, Ordinary.reference(record, record.leafHash()));
    }

    synchronized List<ChargeAdjustment> chargeAdjustments() {
        return adjustments.values().stream()
                .filter(record -> record.proof() != null)
                .map(Ordinary::record)
                .map(ChargeAdjustment.class::cast)
                .toList();
    }

    private static ChargeAdjustmentResult rejected(ChargeAdjustmentResult.State state) {
        return new ChargeAdjustmentResult(state, null, null);
    }

    AuditLog.ReceiptLookup byRequest(String tenant, UUID requestId, boolean healthy, Predicate<Instant> expired) {
        return receipt(requests, new Scope<>(tenant, requestId), healthy, expired);
    }

    AuditLog.ReceiptLookup byTrace(String tenant, String traceId, boolean healthy, Predicate<Instant> expired) {
        return receipt(traces, new Scope<>(tenant, traceId), healthy, expired);
    }

    private <T> AuditLog.ReceiptLookup receipt(
            Map<Scope<T>, Tracked> index, Scope<T> scope, boolean healthy, Predicate<Instant> expired) {
        Snapshot snapshot;
        synchronized (this) {
            Tracked tracked = index.get(scope);
            if (tracked == null) {
                return new AuditLog.ReceiptLookup(null, false);
            }
            snapshot = tracked.snapshot();
        }
        if (expired.test(snapshot.intent().time())) {
            return new AuditLog.ReceiptLookup(null, true);
        }
        return new AuditLog.ReceiptLookup(snapshot.receipt(healthy), false);
    }

    synchronized void publish(List<AuditEntry> entries) {
        entries.forEach(entry -> accept(entry, false));
    }

    synchronized void read(AuditEntry entry) {
        accept(entry, true);
    }

    private void accept(AuditEntry entry, boolean recovered) {
        if (entry instanceof AuditRecord record) {
            unsealed.add(record);
            if (record instanceof AttemptEvent event) {
                store(event, recovered);
            } else if (record instanceof ChargeAdjustment adjustment) {
                storeAdjustment(adjustment);
            } else {
                storeOrdinary(record);
            }
        } else if (entry instanceof Seal seal) {
            seal(seal);
        }
        publishedEntries++;
    }

    synchronized void endSegment() {
        if (unsealed.stream().anyMatch(ChargeAdjustment.class::isInstance)) {
            throw new IllegalStateException("The audit trail contains an unsigned charge adjustment");
        }
        unsealed.clear();
    }

    private void storeAdjustment(ChargeAdjustment adjustment) {
        ChargeAdjustmentResult proposed = prepareAdjustment(
                adjustment.tenant(),
                adjustment.id(),
                adjustment.adjustmentId(),
                adjustment.expectedCurrent(),
                adjustment.correctedTotal(),
                adjustment.timestamp());
        if (proposed.state() != ChargeAdjustmentResult.State.APPLIED
                || !adjustment.equals(proposed.adjustment())
                || !hasSignedSettlement(adjustment, true)) {
            throw new IllegalStateException(
                    "A charge adjustment does not follow its original outcome and prior charge");
        }
        Ordinary ordinary = Ordinary.unsealed(adjustment);
        releaseAdjustment(adjustment);
        adjustments.put(new Scope<>(adjustment.tenant(), adjustment.adjustmentId()), ordinary);
        Objects.requireNonNull(traces.get(new Scope<>(adjustment.tenant(), adjustment.id()))).adjustment = ordinary;
    }

    private void store(AttemptEvent event, boolean recovered) {
        Attempt attempt = event.attempt();
        Scope<String> trace = new Scope<>(attempt.tenant(), attempt.traceId());
        if (event.sequence() == 0) {
            if (existing(attempt, event.replayKey()) != null) {
                throw new IllegalStateException("The audit trail contains a duplicate attempt claim");
            }
            if (atCapacity()) {
                throw new IllegalStateException("The audit trail exceeds its receipt index capacity of " + capacity);
            }
            Tracked tracked = new Tracked(event, recovered);
            releaseClaim(attempt);
            traces.put(trace, tracked);
            UUID requestId = attempt.requestId();
            if (requestId != null) {
                requests.put(new Scope<>(attempt.tenant(), requestId), tracked);
            }
            AttemptEvent.ReplayKey key = event.replayKey();
            if (key != null) {
                replayKeys.put(new Scope<>(attempt.tenant(), key.digest()), tracked);
            }
        } else {
            Tracked tracked = traces.get(trace);
            if (tracked == null
                    || !tracked.intent.attempt().equals(attempt)
                    || tracked.latest.sequence() + 1 != event.sequence()) {
                throw new IllegalStateException("An audit attempt checkpoint does not follow its claim");
            }
            if (!Objects.equals(event.intentHash(), hashOf(tracked.ordinaryIntent))
                    || !Objects.equals(event.outcomeHash(), hashOf(tracked.ordinaryOutcome))) {
                throw new IllegalStateException("An audit checkpoint does not match its ordinary records");
            }
            tracked.latest = event;
            tracked.latestProof = null;
        }
    }

    private void storeOrdinary(AuditRecord record) {
        if (record instanceof Intent intent) {
            Tracked tracked = traces.get(new Scope<>(intent.tenant(), intent.id()));
            if (tracked != null) {
                if (!AttemptEvent.bodyCommitment(intent.requestHmac()).equals(tracked.intent.requestCommitment())) {
                    throw new IllegalStateException("An audit intent does not match its attempt request commitment");
                }
                Tracked previous = ordinaryIntents.putIfAbsent(intent.id(), tracked);
                if (previous != null && previous != tracked) {
                    throw new IllegalStateException("An audit trace cannot refer to different tenants");
                }
                tracked.ordinaryIntent = Ordinary.unsealed(intent);
            } else {
                noteFallback(intent);
            }
        } else if (record instanceof Outcome outcome) {
            Tracked tracked = ordinaryIntents.get(outcome.id());
            if (tracked != null) {
                tracked.ordinaryOutcome = Ordinary.unsealed(outcome);
                tracked.outcomeCount++;
            }
        }
    }

    private void noteFallback(Intent intent) {
        String id = intent.id();
        int separator = id.lastIndexOf('.');
        if (separator <= 0
                || separator == id.length() - 1
                || !id.substring(separator + 1).chars().allMatch(c -> c >= '0' && c <= '9')) {
            return;
        }
        Tracked parent = traces.get(new Scope<>(intent.tenant(), id.substring(0, separator)));
        if (parent != null) {
            parent.hasFallback = true;
        }
    }

    private boolean tracked(AuditRecord record) {
        return record instanceof AttemptEvent
                || record instanceof ChargeAdjustment
                || ordinaryIntents.containsKey(record.id());
    }

    private void seal(Seal seal) {
        if (unsealed.stream().anyMatch(ChargeAdjustment.class::isInstance)) {
            Seal previous = precedingSeal;
            long batch = previous == null ? 1 : previous.batch() + 1;
            String root = previous == null ? TrailVerifier.GENESIS : previous.root();
            if (!keys.verifies(seal)
                    || seal.batch() != batch
                    || !seal.previous().equals(root)) {
                throw new IllegalStateException("A charge adjustment's signed batch does not follow the audit trail");
            }
        }
        if (unsealed.stream().anyMatch(this::tracked)) {
            MerkleTree tree = new MerkleTree(InclusionProof.hashes(unsealed));
            if (tree.size() != seal.records() || !tree.root().equals(seal.root())) {
                throw new IllegalStateException("An audit seal does not match its attempt records");
            }
            Batch batch = new Batch(seal, tree);
            for (int index = 0; index < unsealed.size(); index++) {
                attach(unsealed.get(index), new ProofLocation(batch, index));
            }
        }
        precedingSeal = seal;
        unsealed.clear();
    }

    private void attach(AuditRecord record, ProofLocation proof) {
        if (record instanceof AttemptEvent event) {
            Tracked tracked = traces.get(new Scope<>(event.attempt().tenant(), event.id()));
            if (tracked == null) {
                return;
            }
            if (event.sequence() == 0) {
                tracked.intentProof = proof;
            }
            if (event.equals(tracked.latest)) {
                tracked.latestProof = proof;
            }
        } else if (record instanceof ChargeAdjustment adjustment) {
            Scope<UUID> key = new Scope<>(adjustment.tenant(), adjustment.adjustmentId());
            Ordinary located = Objects.requireNonNull(Ordinary.attach(adjustments.get(key), record, proof));
            adjustments.put(key, located);
            Tracked tracked = Objects.requireNonNull(traces.get(new Scope<>(adjustment.tenant(), adjustment.id())));
            tracked.adjustment = Ordinary.attach(tracked.adjustment, record, proof);
        } else {
            Tracked tracked = ordinaryIntents.get(record.id());
            if (tracked != null && record instanceof Intent) {
                tracked.ordinaryIntent = Ordinary.attach(tracked.ordinaryIntent, record, proof);
            } else if (tracked != null && record instanceof Outcome) {
                tracked.ordinaryOutcome = Ordinary.attach(tracked.ordinaryOutcome, record, proof);
            }
        }
    }

    private static @Nullable String hashOf(@Nullable Ordinary ordinary) {
        return ordinary == null ? null : ordinary.leafHash();
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private record Scope<T>(String tenant, T value) {}

    private record Batch(Seal seal, MerkleTree tree) {}

    private record ProofLocation(Batch batch, int index) {

        InclusionProof proof(AuditRecord event) {
            return InclusionProof.at(event, index, batch.tree(), batch.seal().root());
        }
    }

    private record Ordinary(
            AuditRecord record, String leafHash, @Nullable ProofLocation proof) {

        static Ordinary unsealed(AuditRecord record) {
            return new Ordinary(record, Digests.HEX.formatHex(MerkleTree.leafHash(Encoding.of(record))), null);
        }

        static @Nullable Ordinary attach(@Nullable Ordinary ordinary, AuditRecord record, ProofLocation location) {
            return ordinary != null && ordinary.record().equals(record)
                    ? new Ordinary(record, ordinary.leafHash(), location)
                    : ordinary;
        }

        static AttemptReceipt.@Nullable RecordReference reference(
                @Nullable Ordinary ordinary, @Nullable String expected) {
            if (ordinary == null || !ordinary.leafHash().equals(expected)) {
                return null;
            }
            ProofLocation location = ordinary.proof();
            return new AttemptReceipt.RecordReference(
                    ordinary.leafHash(),
                    location == null ? null : location.batch().seal(),
                    location == null ? null : location.proof(ordinary.record()));
        }
    }

    private static final class Tracked {

        private final AttemptEvent intent;
        private final boolean recovered;
        private AttemptEvent latest;
        private @Nullable ProofLocation intentProof;
        private @Nullable ProofLocation latestProof;
        private @Nullable Ordinary ordinaryIntent;
        private @Nullable Ordinary ordinaryOutcome;
        private @Nullable Ordinary adjustment;
        private int outcomeCount;
        private boolean hasFallback;

        Tracked(AttemptEvent intent, boolean recovered) {
            this.intent = intent;
            this.latest = intent;
            this.recovered = recovered;
        }

        Snapshot snapshot() {
            return new Snapshot(
                    intent, latest, intentProof, latestProof, ordinaryIntent, ordinaryOutcome, adjustment, recovered);
        }

        @Nullable
        Outcome adjustableOutcome() {
            AttemptEvidence evidence = latest.evidence();
            if (intent.attempt().dryRun()
                    || evidence.admission() != AttemptEvidence.Admission.ADMITTED
                    || (evidence.result() != AttemptEvidence.Result.SUCCESS
                            && evidence.result() != AttemptEvidence.Result.FAILURE)
                    || (evidence.accounting() != AttemptEvidence.Accounting.MEASURED
                            && evidence.accounting() != AttemptEvidence.Accounting.CONSERVATIVE)
                    || outcomeCount != 1
                    || hasFallback
                    || ordinaryIntent == null
                    || !(ordinaryIntent.record() instanceof Intent ordinary)
                    || !ordinary.allowed()
                    || !ordinaryIntent.leafHash().equals(latest.intentHash())
                    || ordinaryOutcome == null
                    || !(ordinaryOutcome.record() instanceof Outcome outcome)
                    || !eligibleDispatch(evidence, outcome)
                    || !ordinaryOutcome.leafHash().equals(latest.outcomeHash())
                    || !outcome.cost().equals(evidence.charge())) {
                return null;
            }
            return outcome;
        }

        private static boolean eligibleDispatch(AttemptEvidence evidence, Outcome outcome) {
            return evidence.dispatch() == AttemptEvidence.Dispatch.DISPATCHED
                    || (evidence.dispatch() == AttemptEvidence.Dispatch.UNKNOWN
                            && evidence.accounting() == AttemptEvidence.Accounting.CONSERVATIVE
                            && (outcome.result() == Outcome.Result.TIMED_OUT
                                    || outcome.result() == Outcome.Result.TRANSPORT_LOST));
        }

        Money effectiveCharge(Outcome outcome) {
            return adjustment != null && adjustment.record() instanceof ChargeAdjustment correction
                    ? correction.correctedTotal()
                    : outcome.cost();
        }
    }

    private record Snapshot(
            AttemptEvent intent,
            AttemptEvent latest,
            @Nullable ProofLocation first,
            @Nullable ProofLocation last,
            @Nullable Ordinary ordinaryIntent,
            @Nullable Ordinary ordinaryOutcome,
            @Nullable Ordinary adjustment,
            boolean recovered) {

        AttemptReceipt receipt(boolean healthy) {
            InclusionProof firstInclusion = first == null ? null : first.proof(intent);
            return new AttemptReceipt(
                    intent.attempt(),
                    latest.evidence(),
                    intent,
                    latest,
                    first == null ? null : first.batch().seal(),
                    last == null ? null : last.batch().seal(),
                    firstInclusion,
                    last == null ? null : last.equals(first) ? firstInclusion : last.proof(latest),
                    healthy,
                    recovered,
                    Ordinary.reference(ordinaryIntent, latest.intentHash()),
                    Ordinary.reference(ordinaryOutcome, latest.outcomeHash()),
                    adjustment != null && adjustment.record() instanceof ChargeAdjustment correction
                            ? correction
                            : null,
                    Ordinary.reference(adjustment, hashOf(adjustment)));
        }
    }
}
