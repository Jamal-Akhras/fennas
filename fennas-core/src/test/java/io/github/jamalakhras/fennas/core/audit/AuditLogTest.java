package io.github.jamalakhras.fennas.core.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuditLogTest {

    private static final Clock CLOCK = Clock.fixed(Records.TIME, ZoneOffset.UTC);
    private static final AuditLog.Limits LIMITS =
            new AuditLog.Limits(3, Duration.ofHours(1), 100, Duration.ofSeconds(5));

    private final MemorySink sink = new MemorySink();

    private AuditLog start(boolean synchronous, AuditLog.Limits limits) throws IOException {
        return AuditLog.start(sink, TestKeys.KEYS, CLOCK, synchronous, limits);
    }

    @Test
    void fingerprintsWithTheTrailsKey() throws Exception {
        try (AuditLog log = start(true, LIMITS)) {
            Fingerprint fingerprint = log.fingerprint();
            fingerprint.add("reply".getBytes(StandardCharsets.UTF_8));

            assertThat(fingerprint.hex()).isEqualTo(log.hmac("reply".getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    void publishesClaimsOnlyAfterWritingAndSealsTenantScopedReceipts() throws Exception {
        UUID request = UUID.randomUUID();
        byte[] payload = "private".getBytes(StandardCharsets.UTF_8);
        try (AuditLog log = start(false, LIMITS)) {
            AttemptClaim first = log.claimAttempt("one", request, "key", payload, "chat", false, "first");
            assertThat(first.state()).isEqualTo(AttemptClaim.State.NEW);
            assertThat(sink.entries()).hasSize(1).first().isInstanceOf(AttemptEvent.class);
            assertThat(log.findAttempt("two", request)).isEmpty();
            assertThat(log.findAttemptByTrace("one", "first").orElseThrow().intentProof())
                    .isNull();

            AttemptClaim replay = log.claimAttempt("one", UUID.randomUUID(), "key", payload, "chat", false, "retry");
            assertThat(replay.state()).isEqualTo(AttemptClaim.State.REPLAY);
            assertThat(replay.attempt()).isEqualTo(first.attempt());
            assertThat(log.claimAttempt("one", request, null, payload, "chat", false, "another")
                            .state())
                    .isEqualTo(AttemptClaim.State.CONFLICT);

            log.recordAttempt(first.attempt(), first.evidence());
            log.claimAttempt("two", request, "key", payload, "chat", false, "second");
            AttemptReceipt receipt = log.findAttempt("one", request).orElseThrow();
            assertThat(receipt.recovered()).isFalse();
            assertThat(receipt.intentProof())
                    .isNotNull()
                    .satisfies(proof -> assertThat(proof.verifies()).isTrue());
            assertThat(receipt.latestProof())
                    .isNotNull()
                    .satisfies(proof -> assertThat(proof.verifies()).isTrue());
            assertThat(log.findAttemptByTrace("two", "first")).isEmpty();

            var expired = log.lookupAttempt(
                    "one", request, time -> time.equals(receipt.intent().time()));
            assertThat(expired.expired()).isTrue();
            assertThat(expired.receipt()).isNull();
            var retained = log.lookupAttemptByTrace("one", "first", time -> false);
            assertThat(retained.expired()).isFalse();
            assertThat(retained.receipt()).isEqualTo(receipt);
            var missing = log.lookupAttemptByTrace("two", "first", time -> {
                throw new AssertionError("a foreign receipt must not be checked for expiry");
            });
            assertThat(missing.expired()).isFalse();
            assertThat(missing.receipt()).isNull();

            UUID otherRequest = UUID.randomUUID();
            AttemptClaim other = log.claimAttempt("one", otherRequest, "another", payload, "chat", false, "other");
            AttemptClaim ambiguous = log.claimAttempt("one", otherRequest, "key", payload, "chat", false, "retry");
            assertThat(ambiguous.state()).isEqualTo(AttemptClaim.State.CONFLICT);
            assertThat(ambiguous.attempt()).isEqualTo(other.attempt());
        }
        assertThat(Trails.verify(sink.entries()).intact()).isTrue();
    }

    @Test
    void anInterruptedCallerDoesNotAbandonRequiredReceiptWritesOrPoisonAudit() throws Exception {
        sink.hold();
        try (AuditLog log = start(false, LIMITS);
                ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                UUID request = UUID.randomUUID();
                AtomicReference<Thread> caller = new AtomicReference<>();
                Future<Boolean> written = threads.submit(() -> {
                    caller.set(Thread.currentThread());
                    Thread.currentThread().interrupt();
                    AttemptClaim claim = log.claimAttempt("one", request, "key", new byte[0], "chat", false, "first");
                    boolean claimRestoredInterrupt = Thread.currentThread().isInterrupted();
                    log.recordAttempt(claim.attempt(), claim.evidence());
                    return claimRestoredInterrupt && Thread.currentThread().isInterrupted();
                });
                sink.awaitFirstWrite();
                awaitUntil(() -> written.isDone() || caller.get().getState() == Thread.State.TIMED_WAITING);
                assertThat(written.isDone()).isFalse();
                sink.release();
                assertThat(written.get(5, TimeUnit.SECONDS)).isTrue();
                assertThat(log.healthy()).isTrue();
                assertThat(log.findAttempt("one", request)
                                .orElseThrow()
                                .latest()
                                .sequence())
                        .isEqualTo(1);
            } finally {
                sink.release();
            }
        }
    }

    @Test
    void reachingTheReceiptLimitPreservesExistingClaimsAndRejectsNewClaimsBeforeWrite() throws Exception {
        try (AuditLog log = start(false, new AuditLog.Limits(3, Duration.ofHours(1), 10, Duration.ofSeconds(5), 1))) {
            UUID request = UUID.randomUUID();
            byte[] body = new byte[0];
            AttemptClaim claimed = log.claimAttempt("one", request, "key", body, "chat", false, "first");

            assertThatThrownBy(() -> log.claimAttempt("two", request, "key", body, "chat", false, "other"))
                    .isInstanceOf(AuditUnavailableException.class)
                    .hasMessage("The audit receipt index is full");
            assertThat(sink.entries()).hasSize(1);
            assertThat(log.healthy()).isTrue();
            assertThat(log.claimAttempt("one", request, "key", body, "chat", false, "retry")
                            .state())
                    .isEqualTo(AttemptClaim.State.REPLAY);
            log.recordAttempt(claimed.attempt(), claimed.evidence());
            assertThat(log.findAttempt("one", request).orElseThrow().latest().sequence())
                    .isEqualTo(1);
        }
    }

    @Test
    void writesRecordsInOrderAndSealsEveryFullBatch() throws Exception {
        List<AuditRecord> records = Trails.requests(3);
        try (AuditLog log = start(true, LIMITS)) {
            records.forEach(log::append);
            assertThat(sink.entries()).hasSize(7 + 2);
        }

        assertThat(sink.entries()).isEqualTo(Trails.sealed(records, 3));
        assertThat(Trails.verify(sink.entries()).intact()).isTrue();
        assertThat(sink.closed()).isTrue();
    }

    @Test
    void sealsAnOpenBatchOnceItIsOldEnough() throws Exception {
        try (AuditLog log =
                start(true, new AuditLog.Limits(1_000, Duration.ofMillis(20), 100, Duration.ofSeconds(5)))) {
            log.append(Records.refused("a"));

            awaitUntil(() -> sink.entries().size() >= 2);

            assertThat(sink.entries()).hasSize(2).last().isInstanceOf(Seal.class);
        }
    }

    @Test
    void continuesTheChainFromTheLastSealInTheSink() throws Exception {
        List<AuditEntry> earlier = Trails.sealed(Trails.requests(2), 3);
        MemorySink resumed = new MemorySink(Optional.of((Seal) earlier.getLast()));
        try (AuditLog log = AuditLog.start(resumed, TestKeys.KEYS, CLOCK, true, LIMITS)) {
            log.append(Records.refused("later"));
        }

        assertThat(((Seal) resumed.entries().getLast()).batch()).isEqualTo(3);
        assertThat(Trails.verify(earlier, resumed.entries()).intact()).isTrue();
    }

    @Test
    void refusesEveryRecordOnceAWriteHasFailed() throws Exception {
        IOException diskFull = new IOException("No space left on device");
        sink.failWith(diskFull);
        try (AuditLog log = start(true, LIMITS)) {
            assertThatThrownBy(() -> log.append(Records.refused("a")))
                    .isInstanceOf(AuditUnavailableException.class)
                    .hasMessage("The audit record could not be written")
                    .hasCause(diskFull);
            assertThat(log.healthy()).isFalse();
            assertThatThrownBy(() -> log.append(Records.refused("b")))
                    .hasMessage("The audit trail stopped after a write failed")
                    .hasCause(diskFull);
        }
    }

    @Test
    void asynchronousAppendsDoNotWaitForTheDisk() throws Exception {
        sink.hold();
        AuditLog log = start(false, LIMITS);
        log.append(Records.refused("a"));
        log.append(Records.refused("b"));

        assertThat(sink.entries()).isEmpty();

        sink.release();
        log.close();
        assertThat(sink.entries()).hasSize(3);
    }

    @Test
    void flushWaitsForAcceptedAsyncRecordsWithoutClosingTheTrail() throws Exception {
        sink.hold();
        try (AuditLog log = start(false, LIMITS);
                ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                log.append(Records.refused("first"));
                sink.awaitFirstWrite();
                log.append(Records.refused("second"));
                Future<?> flushed = threads.submit(log::flush);
                awaitUntil(() -> log.queued() == 2);
                assertThat(flushed.isDone()).isFalse();
                sink.release();
                flushed.get(5, TimeUnit.SECONDS);
                assertThat(sink.entries()).filteredOn(Intent.class::isInstance).hasSize(2);
                log.append(Records.refused("third"));
                log.flush();
                assertThat(sink.entries()).filteredOn(Intent.class::isInstance).hasSize(3);
                assertThat(log.healthy()).isTrue();
            } finally {
                sink.release();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void closingRejectsNewAppendsWhileDrainingAcceptedRecords(boolean synchronous) throws Exception {
        sink.hold();
        AuditLog log = start(synchronous, LIMITS);
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> accepted = threads.submit(() -> log.append(Records.refused("accepted")));
            sink.awaitFirstWrite();
            Future<?> closing = threads.submit(() -> {
                log.close();
                return null;
            });
            try {
                awaitUntil(() -> !log.healthy());
                assertThatThrownBy(() -> log.append(Records.refused("late"))).hasMessage("The audit trail is closed");
                assertThatThrownBy(log::flush).hasMessage("The audit trail is closed");
                assertThat(closing.isDone()).isFalse();
            } finally {
                sink.release();
            }
            accepted.get(5, TimeUnit.SECONDS);
            closing.get(5, TimeUnit.SECONDS);
            assertThat(sink.entries())
                    .filteredOn(Intent.class::isInstance)
                    .containsExactly(Records.refused("accepted"));
            assertThat(log.queued()).isZero();
        } finally {
            sink.release();
            log.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void failureReleasesAcceptedWaitersAndRefusesLaterWork(boolean synchronous) throws Exception {
        sink.hold();
        IOException failure = new IOException("disk failed");
        try (AuditLog log = start(synchronous, LIMITS);
                ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> first = threads.submit(() -> log.append(Records.refused("first")));
                sink.awaitFirstWrite();
                Future<?> second = threads.submit(() -> log.append(Records.refused("second")));
                Future<?> barrier = threads.submit(log::flush);
                awaitUntil(() -> log.queued() == 2);
                sink.failWith(failure);
                sink.release();
                assertThatThrownBy(() -> barrier.get(5, TimeUnit.SECONDS)).hasRootCause(failure);
                for (Future<?> append : List.of(first, second)) {
                    if (synchronous) {
                        assertThatThrownBy(() -> append.get(5, TimeUnit.SECONDS))
                                .hasRootCause(failure);
                    } else {
                        append.get(5, TimeUnit.SECONDS);
                    }
                }
                assertThat(log.queued()).isZero();
                assertThatThrownBy(() -> log.append(Records.refused("late"))).hasCause(failure);
                assertThatThrownBy(log::flush).hasCause(failure);
            } finally {
                sink.release();
            }
        }
    }

    @Test
    void refusesRecordsWhenTheQueueIsFull() throws Exception {
        sink.hold();
        try (AuditLog log = start(false, new AuditLog.Limits(3, Duration.ofHours(1), 2, Duration.ofSeconds(5)))) {
            log.append(Records.refused("first"));
            sink.awaitFirstWrite();
            log.append(Records.refused("second"));
            log.append(Records.refused("third"));

            assertThatThrownBy(() -> log.append(Records.refused("fourth")))
                    .isInstanceOf(AuditUnavailableException.class)
                    .hasMessage("The audit queue is full");
            sink.release();
        }
        assertThat(sink.entries()).hasSize(4);
    }

    @Test
    void givesUpWaitingAfterTheSyncTimeout() throws Exception {
        sink.hold();
        try (AuditLog log = start(true, new AuditLog.Limits(3, Duration.ofHours(1), 10, Duration.ofMillis(30)))) {
            assertThatThrownBy(() -> log.append(Records.refused("a")))
                    .isInstanceOf(AuditUnavailableException.class)
                    .hasMessage("The audit record was not written within 30ms");
            sink.release();
        }
    }

    @Test
    void settlesAnAllowedIntentAtZeroWhenApprovalArrivesAfterTheCallerTimedOut() throws Exception {
        sink.hold();
        try (AuditLog log = start(true, new AuditLog.Limits(3, Duration.ofHours(1), 10, Duration.ofMillis(500)));
                ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            try {
                Future<?> intent = threads.submit(() -> log.appendBeforeDispatch(Records.intent("late"), false));
                sink.awaitFirstWrite();
                assertThatThrownBy(() -> intent.get(5, TimeUnit.SECONDS))
                        .hasCauseInstanceOf(AuditUnavailableException.class);
            } finally {
                sink.release();
            }
            log.flush();
        }

        assertThat(sink.entries())
                .filteredOn(Outcome.class::isInstance)
                .singleElement()
                .satisfies(entry -> {
                    Outcome outcome = (Outcome) entry;
                    assertThat(outcome.id()).isEqualTo("late");
                    assertThat(outcome.result()).isEqualTo(Outcome.Result.INTERRUPTED);
                    assertThat(outcome.cost().nanos()).isZero();
                });
        assertThat(Trails.verify(sink.entries()).intact()).isTrue();
    }

    @Test
    void givesUpWaitingWhenTheCallerIsInterrupted() throws Exception {
        sink.hold();
        AtomicReference<Exception> thrown = new AtomicReference<>();
        AtomicBoolean stillInterrupted = new AtomicBoolean();
        try (AuditLog log = start(true, LIMITS)) {
            Thread caller = Thread.ofVirtual().start(() -> {
                try {
                    log.append(Records.refused("a"));
                } catch (AuditUnavailableException e) {
                    thrown.set(e);
                    stillInterrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            sink.awaitFirstWrite();
            caller.interrupt();
            caller.join();
            sink.release();
        }

        assertThat(thrown.get()).hasMessage("Interrupted while waiting for the audit record");
        assertThat(stillInterrupted).isTrue();
    }

    @Test
    void stopsWhenTheWriterDiesOfAnError() throws Exception {
        OutOfMemoryError outOfMemory = new OutOfMemoryError("Java heap space");
        sink.crashWith(outOfMemory);
        try (AuditLog log = start(false, LIMITS)) {
            log.writer().setUncaughtExceptionHandler((thread, e) -> {});
            log.append(Records.refused("a"));
            log.writer().join(5_000);

            assertThat(log.writer().isAlive()).isFalse();
            assertThat(log.healthy()).isFalse();
            assertThatThrownBy(() -> log.append(Records.refused("b")))
                    .hasMessage("The audit trail stopped after a write failed")
                    .hasCause(outOfMemory);
        }
    }

    @Test
    void stopsWhenTheWriterIsInterrupted() throws Exception {
        try (AuditLog log = start(true, LIMITS)) {
            log.writer().interrupt();
            log.writer().join(5_000);

            assertThat(log.healthy()).isFalse();
            assertThatThrownBy(() -> log.append(Records.refused("a")))
                    .hasMessage("The audit trail stopped after a write failed")
                    .hasCauseInstanceOf(InterruptedException.class);
        }
    }

    @Test
    void closesTheSinkEvenWhenClosingIsInterrupted() throws Exception {
        sink.hold();
        AuditLog log = start(false, LIMITS);
        log.append(Records.refused("a"));
        sink.awaitFirstWrite();
        AtomicBoolean stillInterrupted = new AtomicBoolean();

        Thread closer = Thread.ofVirtual().start(() -> {
            Thread.currentThread().interrupt();
            try {
                log.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            stillInterrupted.set(Thread.currentThread().isInterrupted());
        });
        closer.join();
        sink.release();

        assertThat(stillInterrupted).isTrue();
        assertThat(sink.closed()).isTrue();
    }

    @Test
    void refusesRecordsAfterClosingAndClosesOnlyOnce() throws Exception {
        AuditLog log = start(true, LIMITS);
        log.close();
        log.close();

        assertThat(log.healthy()).isFalse();
        assertThatThrownBy(() -> log.append(Records.refused("a"))).hasMessage("The audit trail is closed");
        assertThat(sink.writeCount()).isZero();
    }

    @Test
    void computesHmacsWithItsKey() throws Exception {
        try (AuditLog log = AuditLog.start(sink, TestKeys.KEYS, CLOCK, true)) {
            assertThat(log.hmac(new byte[] {1})).isEqualTo(TestKeys.KEYS.hmac(new byte[] {1}));
        }
    }

    @Test
    void writesRecordsThatQueuedTogetherInOneWrite() throws Exception {
        sink.hold();
        List<Future<?>> appends = new ArrayList<>();
        try (AuditLog log = start(true, new AuditLog.Limits(1_000, Duration.ofHours(1), 100, Duration.ofSeconds(5)));
                ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            appends.add(threads.submit(() -> log.append(Records.refused("first"))));
            sink.awaitFirstWrite();
            for (int i = 0; i < 50; i++) {
                String id = "request-" + i;
                appends.add(threads.submit(() -> log.append(Records.refused(id))));
            }
            awaitUntil(() -> log.queued() >= 50);
            sink.release();
            for (Future<?> append : appends) {
                append.get(5, TimeUnit.SECONDS);
            }
            assertThat(sink.writeCount()).isEqualTo(2);
        }

        assertThat(sink.entries()).filteredOn(Intent.class::isInstance).hasSize(51);
    }

    @Test
    void independentTrackedClaimsQueueTogetherButDuplicatesWaitForDurability() throws Exception {
        UUID request = UUID.randomUUID();
        byte[] body = {1};
        sink.hold();
        try (AuditLog log = start(false, new AuditLog.Limits(100, Duration.ofHours(1), 20, Duration.ofSeconds(5), 3));
                var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<AttemptClaim> first =
                    workers.submit(() -> log.claimAttempt("a", request, "key", body, "chat", false, "first"));
            Future<AttemptClaim> retry;
            Future<AttemptClaim> independent;
            Future<AttemptClaim> otherTenant;
            try {
                sink.awaitFirstWrite();
                retry = workers.submit(() -> log.claimAttempt("a", request, "key", body, "chat", false, "retry"));
                independent = workers.submit(
                        () -> log.claimAttempt("a", UUID.randomUUID(), "next", body, "chat", false, "second"));
                otherTenant = workers.submit(() -> log.claimAttempt("b", request, "key", body, "chat", false, "third"));
                awaitUntil(() -> log.queued() == 2);
                assertThat(log.findAttempt("a", request)).isEmpty();
                assertThat(retry.isDone()).isFalse();
                assertThatThrownBy(
                                () -> log.claimAttempt("c", UUID.randomUUID(), null, body, "chat", false, "overflow"))
                        .isInstanceOf(AuditUnavailableException.class)
                        .hasMessageContaining("index is full");
            } finally {
                sink.release();
            }
            assertThat(first.get(5, TimeUnit.SECONDS).state()).isEqualTo(AttemptClaim.State.NEW);
            assertThat(retry.get(5, TimeUnit.SECONDS).state()).isEqualTo(AttemptClaim.State.REPLAY);
            assertThat(independent.get(5, TimeUnit.SECONDS).state()).isEqualTo(AttemptClaim.State.NEW);
            assertThat(otherTenant.get(5, TimeUnit.SECONDS).state()).isEqualTo(AttemptClaim.State.NEW);
            assertThat(sink.writeCount()).isEqualTo(2);
        }
    }

    private static void awaitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertThat(condition.getAsBoolean()).as("condition within five seconds").isTrue();
    }
}
