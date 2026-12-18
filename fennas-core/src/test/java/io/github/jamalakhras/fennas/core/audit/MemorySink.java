package io.github.jamalakhras.fennas.core.audit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

final class MemorySink implements AuditSink {

    private final List<List<AuditEntry>> writes = new ArrayList<>();
    private final Optional<Seal> lastSeal;
    private final List<AuditEntry> history;
    private final CountDownLatch writing = new CountDownLatch(1);
    private volatile CountDownLatch gate = new CountDownLatch(0);
    private volatile @Nullable IOException failure;
    private volatile @Nullable Error crash;
    private volatile boolean closed;

    MemorySink() {
        this(Optional.empty());
    }

    MemorySink(Optional<Seal> lastSeal) {
        this(lastSeal, List.of());
    }

    private MemorySink(Optional<Seal> lastSeal, List<AuditEntry> history) {
        this.lastSeal = lastSeal;
        this.history = List.copyOf(history);
    }

    static MemorySink replaying(List<AuditEntry> history) {
        Optional<Seal> last = history.reversed().stream()
                .filter(Seal.class::isInstance)
                .map(Seal.class::cast)
                .findFirst();
        return new MemorySink(last, history);
    }

    @Override
    public Optional<Seal> lastSeal() {
        return lastSeal;
    }

    @Override
    public void replay(Consumer<AuditEntry> each, Runnable endSegment) {
        history.forEach(each);
        endSegment.run();
    }

    @Override
    public void write(List<AuditEntry> entries) throws IOException {
        writing.countDown();
        try {
            gate.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        IOException failed = failure;
        if (failed != null) {
            throw failed;
        }
        Error crashed = crash;
        if (crashed != null) {
            throw crashed;
        }
        synchronized (writes) {
            writes.add(List.copyOf(entries));
        }
    }

    @Override
    public void close() {
        closed = true;
    }

    void hold() {
        gate = new CountDownLatch(1);
    }

    void release() {
        gate.countDown();
    }

    void awaitFirstWrite() throws InterruptedException {
        if (!writing.await(5, TimeUnit.SECONDS)) {
            throw new AssertionError("The writer never wrote");
        }
    }

    void failWith(IOException failure) {
        this.failure = failure;
    }

    void crashWith(Error crash) {
        this.crash = crash;
    }

    boolean closed() {
        return closed;
    }

    int writeCount() {
        synchronized (writes) {
            return writes.size();
        }
    }

    List<AuditEntry> entries() {
        synchronized (writes) {
            return writes.stream().flatMap(List::stream).toList();
        }
    }
}
