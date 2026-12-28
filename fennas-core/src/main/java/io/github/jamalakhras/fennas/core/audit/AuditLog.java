package io.github.jamalakhras.fennas.core.audit;

import io.github.jamalakhras.fennas.core.money.Money;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

public final class AuditLog implements AutoCloseable {

    public static final int DEFAULT_ATTEMPT_CAPACITY = 10_000;

    private static final Pending STOP = new Pending(null);

    private final AuditSink sink;
    private final AuditKeys keys;
    private final Sealer sealer;
    private final Clock clock;
    private final boolean synchronous;
    private final Limits limits;
    private final BlockingQueue<Pending> queue;
    private final Thread writer;
    private final Object acceptance = new Object();
    private final AttemptOperations attemptOperations;
    private final AttemptLedger attempts;
    private volatile @Nullable Throwable failure;
    private volatile boolean closed;
    private long batchOpened;

    private AuditLog(AuditSink sink, AuditKeys keys, Sealer sealer, Clock clock, boolean synchronous, Limits limits) {
        this.sink = sink;
        this.keys = keys;
        this.sealer = sealer;
        this.clock = clock;
        this.synchronous = synchronous;
        this.limits = limits;
        this.attemptOperations = new AttemptOperations(limits.syncTimeout());
        this.attempts = new AttemptLedger(limits.attemptCapacity(), keys);
        this.queue = new LinkedBlockingQueue<>(limits.capacity());
        this.writer = Thread.ofPlatform().name("fennas-audit").daemon().unstarted(this::write);
    }

    public static AuditLog start(AuditSink sink, AuditKeys keys, Clock clock, boolean synchronous) throws IOException {
        return start(sink, keys, clock, synchronous, Limits.DEFAULT);
    }

    public static AuditLog start(AuditSink sink, AuditKeys keys, Clock clock, boolean synchronous, int attemptCapacity)
            throws IOException {
        return start(sink, keys, clock, synchronous, Limits.DEFAULT.withAttemptCapacity(attemptCapacity));
    }

    static AuditLog start(AuditSink sink, AuditKeys keys, Clock clock, boolean synchronous, Limits limits)
            throws IOException {
        try {
            AuditLog log = new AuditLog(sink, keys, new Sealer(keys, sink.lastSeal()), clock, synchronous, limits);
            try {
                sink.replay(log.attempts::read, log.attempts::endSegment);
            } catch (IllegalStateException e) {
                throw new IOException("The audit trail cannot restore attempt history", e);
            }
            log.writer.start();
            return log;
        } catch (IOException | RuntimeException e) {
            try {
                sink.close();
            } catch (IOException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    public String hmac(byte[] content) {
        return keys.hmac(content);
    }

    public Fingerprint fingerprint() {
        return keys.fingerprint();
    }

    /** Records and forces the private idempotency claim before admitting the caller to execution. */
    public AttemptClaim claimAttempt(
            String tenant,
            @Nullable UUID requestId,
            @Nullable String idempotencyKey,
            byte[] fingerprintInput,
            String endpoint,
            boolean dryRun,
            String traceId) {
        return claimAttempt(
                tenant,
                requestId,
                idempotencyKey,
                fingerprintInput,
                endpoint,
                dryRun,
                traceId,
                keys.hmac(fingerprintInput));
    }

    public AttemptClaim claimAttempt(
            String tenant,
            @Nullable UUID requestId,
            @Nullable String idempotencyKey,
            byte[] fingerprintInput,
            String endpoint,
            boolean dryRun,
            String traceId,
            String requestHmac) {
        Attempt attempt = new Attempt(tenant, requestId, endpoint, dryRun, traceId);
        AttemptEvent.@Nullable ReplayKey key = idempotencyKey == null
                ? null
                : AttemptLedger.replayKey(keys, attempt, idempotencyKey, fingerprintInput);
        var operation = attemptOperations.claim(attempt, key);
        try (operation) {
            checkWritable();
            AttemptClaim previous = attempts.existing(attempt, key);
            if (previous != null) {
                return previous;
            }
            String commitment = AttemptEvent.bodyCommitment(requestHmac);
            AttemptEvent claim =
                    new AttemptEvent(attempt, clock.instant(), 0, AttemptEvidence.CLAIMED, key, commitment, null, null);
            attempts.reserveClaim(attempt);
            try {
                forceWrite(new Pending(claim));
            } finally {
                attempts.releaseClaim(attempt);
            }
            return new AttemptClaim(AttemptClaim.State.NEW, attempt, claim.evidence());
        }
    }

    public void recordAttempt(Attempt attempt, AttemptEvidence evidence) {
        var operation = attemptOperations.checkpoint(attempt);
        try (operation) {
            checkWritable();
            if (!synchronous) {
                // Ordinary intents/outcomes queued earlier must be durable before a checkpoint refers to them.
                forceWrite(new Pending(null));
            }
            forceWrite(new Pending(attempts.checkpoint(attempt, evidence, clock.instant())));
        }
    }

    public Optional<AttemptReceipt> findAttempt(String tenant, UUID requestId) {
        return Optional.ofNullable(
                lookupAttempt(tenant, requestId, claimedAt -> false).receipt());
    }

    public Optional<AttemptReceipt> findAttemptByTrace(String tenant, String traceId) {
        return Optional.ofNullable(
                lookupAttemptByTrace(tenant, traceId, claimedAt -> false).receipt());
    }

    /** Checks expiry on the matched attempt before materializing its receipt and proofs. */
    public ReceiptLookup lookupAttempt(String tenant, UUID requestId, Predicate<Instant> expired) {
        return attempts.byRequest(tenant, requestId, healthy(), expired);
    }

    /** Checks expiry on the matched attempt before materializing its receipt and proofs. */
    public ReceiptLookup lookupAttemptByTrace(String tenant, String traceId, Predicate<Instant> expired) {
        return attempts.byTrace(tenant, traceId, healthy(), expired);
    }

    /** An absent receipt with no expiry indicates that no matching attempt was found. */
    public record ReceiptLookup(@Nullable AttemptReceipt receipt, boolean expired) {}

    /** Returns only durably sealed, validated adjustments for financial replay. */
    public List<ChargeAdjustment> chargeAdjustments() {
        return attempts.chargeAdjustments();
    }

    /** The published audit prefix and the authenticated corrections visible at exactly that position. */
    public record UsageSnapshot(long entryCount, List<ChargeAdjustment> adjustments) {
        public UsageSnapshot {
            if (entryCount < 0) {
                throw new IllegalArgumentException("The audit position must be nonnegative");
            }
            adjustments = List.copyOf(adjustments);
        }
    }

    public UsageSnapshot usageSnapshot() {
        return attempts.usageSnapshot();
    }

    public ChargeAdjustmentResult adjustCharge(
            String tenant, String traceId, UUID adjustmentId, Money expectedCurrent, Money correctedTotal) {
        return adjustCharge(tenant, traceId, adjustmentId, expectedCurrent, correctedTotal, adjustment -> true);
    }

    /** Checks the expected charge and force-writes a separately signed correction before acknowledging it. */
    public ChargeAdjustmentResult adjustCharge(
            String tenant,
            String traceId,
            UUID adjustmentId,
            Money expectedCurrent,
            Money correctedTotal,
            Predicate<ChargeAdjustment> canApply) {
        var operation = attemptOperations.adjustment(tenant, traceId, adjustmentId);
        try (operation) {
            checkWritable();
            ChargeAdjustmentResult result = attempts.prepareAdjustment(
                    tenant, traceId, adjustmentId, expectedCurrent, correctedTotal, clock.instant());
            ChargeAdjustment adjustment = result.adjustment();
            if (result.state() != ChargeAdjustmentResult.State.APPLIED || adjustment == null) {
                return result;
            }
            if (!attempts.hasSignedSettlement(adjustment)) {
                forceWrite(new Pending(null, false, true));
                if (!attempts.hasSignedSettlement(adjustment)) {
                    return new ChargeAdjustmentResult(ChargeAdjustmentResult.State.INELIGIBLE, null, null);
                }
            }
            if (!canApply.test(adjustment)) {
                return new ChargeAdjustmentResult(ChargeAdjustmentResult.State.CAPACITY, null, null);
            }
            if (!attempts.reserveAdjustment(adjustment)) {
                return new ChargeAdjustmentResult(ChargeAdjustmentResult.State.CAPACITY, null, null);
            }
            try {
                forceWrite(new Pending(adjustment));
            } finally {
                attempts.releaseAdjustment(adjustment);
            }
            return attempts.appliedAdjustment(adjustment);
        }
    }

    private void forceWrite(Pending pending) {
        enqueue(pending);
        try {
            awaitWrite(pending, true);
        } catch (AuditUnavailableException e) {
            fenceAttempts(e);
            throw e;
        }
    }

    private void fenceAttempts(AuditUnavailableException cause) {
        // A timed-out write may still land. Fence new admissions until a restart rebuilds the index.
        synchronized (acceptance) {
            if (failure == null) {
                failure = cause;
            }
        }
    }

    public void append(AuditRecord record) {
        if (record instanceof ChargeAdjustment) {
            throw new IllegalArgumentException("Charge adjustments must use the settlement correction API");
        }
        Pending pending = new Pending(record);
        enqueue(pending);
        if (synchronous) {
            awaitWrite(pending);
        }
    }

    /**
     * Records a real-send intent using the configured acknowledgement mode, or forces it for tracked attempts. A caller
     * whose wait fails cannot send. If the writer has started, it closes the intent with zero cost.
     */
    public void appendBeforeDispatch(Intent intent, boolean requireDurable) {
        if (!intent.allowed()) {
            throw new IllegalArgumentException("Only allowed intents precede dispatch");
        }
        if (!synchronous && !requireDurable) {
            append(intent);
            return;
        }
        Pending pending = new Pending(intent, true);
        enqueue(pending);
        try {
            awaitWrite(pending);
        } catch (AuditUnavailableException e) {
            if (pending.abandon()) {
                throw e;
            }
        }
    }

    /** Waits for all records accepted before this call to be written, including in asynchronous mode. */
    public void flush() {
        Pending barrier = new Pending(null);
        enqueue(barrier);
        awaitWrite(barrier);
    }

    private void enqueue(Pending pending) {
        synchronized (acceptance) {
            checkWritable();
            if (!queue.offer(pending)) {
                throw new AuditUnavailableException("The audit queue is full", null);
            }
        }
    }

    private void checkWritable() {
        Throwable failed = failure;
        if (failed != null) {
            throw new AuditUnavailableException("The audit trail stopped after a write failed", failed);
        }
        if (closed) {
            throw new AuditUnavailableException("The audit trail is closed", null);
        }
    }

    public boolean healthy() {
        return failure == null && !closed;
    }

    int queued() {
        return queue.size();
    }

    Thread writer() {
        return writer;
    }

    @Override
    public void close() throws IOException {
        synchronized (acceptance) {
            if (closed) {
                return;
            }
            closed = true;
        }
        try {
            boolean stopQueued = false;
            while (!stopQueued && writer.isAlive()) {
                stopQueued = queue.offer(STOP, 100, TimeUnit.MILLISECONDS);
            }
            writer.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            sink.close();
        }
    }

    private void awaitWrite(Pending pending) {
        awaitWrite(pending, false);
    }

    private void awaitWrite(Pending pending, boolean required) {
        long remaining = limits.syncTimeout().toNanos();
        long deadline = System.nanoTime() + remaining;
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    pending.written.get(remaining, TimeUnit.NANOSECONDS);
                    return;
                } catch (InterruptedException e) {
                    interrupted = true;
                    if (!required) {
                        throw new AuditUnavailableException("Interrupted while waiting for the audit record", e);
                    }
                    // A disconnected caller does not cancel an already accepted durable receipt write.
                    remaining = deadline - System.nanoTime();
                    if (remaining <= 0) {
                        throw new TimeoutException();
                    }
                }
            }
        } catch (ExecutionException e) {
            throw new AuditUnavailableException("The audit record could not be written", e.getCause());
        } catch (TimeoutException e) {
            throw new AuditUnavailableException(
                    "The audit record was not written within "
                            + limits.syncTimeout().toMillis() + "ms",
                    e);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void write() {
        List<Pending> taken = new ArrayList<>();
        try {
            boolean stopping = false;
            while (!stopping) {
                taken.clear();
                Pending first =
                        sealer.unsealed() == 0 ? queue.take() : queue.poll(nanosUntilSeal(), TimeUnit.NANOSECONDS);
                if (first != null) {
                    taken.add(first);
                    queue.drainTo(taken);
                }
                List<AuditEntry> entries = new ArrayList<>(taken.size() + 1);
                for (Pending pending : taken) {
                    AuditRecord record = pending.record;
                    if (record == null) {
                        stopping |= pending == STOP;
                        if (pending.forceSeal && sealer.unsealed() > 0) {
                            entries.add(sealer.seal(clock.instant()));
                        }
                    } else if (!pending.beforeDispatch || pending.startDispatchWrite()) {
                        entries.add(record);
                        addToBatch(record, entries);
                    }
                }
                if (sealer.unsealed() > 0 && (stopping || nanosUntilSeal() <= 0)) {
                    entries.add(sealer.seal(clock.instant()));
                }
                persist(entries);
                completeWrites(taken, stopping);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(taken, e);
        } catch (IOException | RuntimeException e) {
            fail(taken, e);
        } catch (Error e) {
            fail(taken, e);
            throw e;
        }
    }

    private void persist(List<AuditEntry> entries) throws IOException {
        if (!entries.isEmpty()) {
            sink.write(entries);
            attempts.publish(entries);
        }
    }

    private void completeWrites(List<Pending> taken, boolean stopping) throws IOException {
        List<AuditEntry> corrections = new ArrayList<>();
        for (Pending pending : taken) {
            if (pending.beforeDispatch) {
                Intent cancelled = pending.completeDispatchWrite();
                if (cancelled != null) {
                    Money reservation = cancelled.reservation();
                    Currency currency = reservation == null ? Currency.getInstance("USD") : reservation.currency();
                    Outcome zero = new Outcome(
                            cancelled.id(),
                            clock.instant(),
                            Outcome.Result.INTERRUPTED,
                            null,
                            null,
                            new Money(0, currency),
                            Duration.ZERO,
                            null);
                    corrections.add(zero);
                    addToBatch(zero, corrections);
                }
            }
        }
        if (!corrections.isEmpty() && stopping && sealer.unsealed() > 0) {
            corrections.add(sealer.seal(clock.instant()));
        }
        persist(corrections);
        taken.forEach(pending -> pending.written.complete(null));
    }

    private void addToBatch(AuditRecord record, List<AuditEntry> entries) {
        sealer.add(record);
        if (sealer.unsealed() == 1) {
            batchOpened = System.nanoTime();
        }
        if (sealer.unsealed() == limits.batchRecords() || record instanceof ChargeAdjustment) {
            entries.add(sealer.seal(clock.instant()));
        }
    }

    private long nanosUntilSeal() {
        return limits.batchAge().toNanos() - (System.nanoTime() - batchOpened);
    }

    private void fail(List<Pending> taken, Throwable cause) {
        List<Pending> waiting = new ArrayList<>(taken);
        synchronized (acceptance) {
            failure = cause;
            queue.drainTo(waiting);
        }
        waiting.forEach(pending -> pending.written.completeExceptionally(cause));
    }

    record Limits(int batchRecords, Duration batchAge, int capacity, Duration syncTimeout, int attemptCapacity) {

        static final Limits DEFAULT = new Limits(1_000, Duration.ofSeconds(1), 10_000, Duration.ofSeconds(5));

        Limits {
            if (attemptCapacity < 1) {
                throw new IllegalArgumentException("The audit receipt capacity must be positive");
            }
        }

        Limits(int batchRecords, Duration batchAge, int capacity, Duration syncTimeout) {
            this(batchRecords, batchAge, capacity, syncTimeout, DEFAULT_ATTEMPT_CAPACITY);
        }

        Limits withAttemptCapacity(int limit) {
            return new Limits(batchRecords, batchAge, capacity, syncTimeout, limit);
        }
    }

    private static final class Pending {

        private final @Nullable AuditRecord record;
        private final boolean beforeDispatch;
        private final boolean forceSeal;
        private final CompletableFuture<@Nullable Void> written = new CompletableFuture<>();
        private boolean started;
        private boolean abandoned;
        private boolean acknowledged;

        Pending(@Nullable AuditRecord record) {
            this(record, false);
        }

        Pending(@Nullable AuditRecord record, boolean beforeDispatch) {
            this(record, beforeDispatch, false);
        }

        Pending(@Nullable AuditRecord record, boolean beforeDispatch, boolean forceSeal) {
            this.record = record;
            this.beforeDispatch = beforeDispatch;
            this.forceSeal = forceSeal;
        }

        synchronized boolean startDispatchWrite() {
            started = !abandoned;
            return started;
        }

        synchronized boolean abandon() {
            abandoned = !acknowledged;
            return abandoned;
        }

        synchronized @Nullable Intent completeDispatchWrite() {
            if (abandoned) {
                return started && record instanceof Intent intent ? intent : null;
            }
            acknowledged = true;
            written.complete(null);
            return null;
        }
    }
}
