package io.github.jamalakhras.fennas.core.audit;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/** Coordinates overlapping identities, not tenants or disk writes. Only active operations occupy slots. */
final class AttemptOperations {
    private enum Kind {
        TRACE,
        REQUEST,
        REPLAY,
        CORRECTION
    }

    private record Key(String tenant, Kind kind, Object id) {}

    private final Map<Key, Lease> active = new HashMap<>();
    private final long waitNanos;

    AttemptOperations(Duration timeout) {
        waitNanos = timeout.toNanos();
    }

    Lease claim(Attempt attempt, AttemptEvent.@Nullable ReplayKey replay) {
        List<Key> keys = new ArrayList<>(3);
        keys.add(new Key(attempt.tenant(), Kind.TRACE, attempt.traceId()));
        if (attempt.requestId() != null) {
            keys.add(new Key(attempt.tenant(), Kind.REQUEST, attempt.requestId()));
        }
        if (replay != null) {
            keys.add(new Key(attempt.tenant(), Kind.REPLAY, replay.digest()));
        }
        return acquire(keys);
    }

    Lease checkpoint(Attempt attempt) {
        return acquire(List.of(new Key(attempt.tenant(), Kind.TRACE, attempt.traceId())));
    }

    Lease adjustment(String tenant, String trace, UUID id) {
        return acquire(List.of(new Key(tenant, Kind.TRACE, trace), new Key(tenant, Kind.CORRECTION, id)));
    }

    private Lease acquire(List<Key> keys) {
        long deadline = System.nanoTime() + waitNanos;
        boolean interrupted = false;
        try {
            while (true) {
                Lease owner;
                synchronized (active) {
                    owner = conflicting(keys);
                    if (owner == null) {
                        Lease lease = new Lease(keys);
                        keys.forEach(key -> active.put(key, lease));
                        return lease;
                    }
                }
                try {
                    if (!owner.finished.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                        throw new AuditUnavailableException("An overlapping receipt operation is still pending", null);
                    }
                } catch (InterruptedException e) {
                    interrupted = true;
                    if (System.nanoTime() - deadline >= 0) {
                        throw new AuditUnavailableException("An overlapping receipt operation is still pending", e);
                    }
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private @Nullable Lease conflicting(List<Key> keys) {
        for (Key key : keys) {
            Lease owner = active.get(key);
            if (owner != null) {
                return owner;
            }
        }
        return null;
    }

    final class Lease implements AutoCloseable {
        private final List<Key> keys;
        private final CountDownLatch finished = new CountDownLatch(1);

        private Lease(List<Key> keys) {
            this.keys = keys;
        }

        @Override
        public void close() {
            synchronized (active) {
                keys.forEach(key -> active.remove(key, this));
            }
            finished.countDown();
        }
    }
}
