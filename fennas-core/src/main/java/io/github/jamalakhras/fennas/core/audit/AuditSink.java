package io.github.jamalakhras.fennas.core.audit;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

public interface AuditSink extends AutoCloseable {

    Optional<Seal> lastSeal() throws IOException;

    /** Visits retained history before the writer opens a new segment. */
    default void replay(Consumer<AuditEntry> entry, Runnable endSegment) throws IOException {}

    void write(List<AuditEntry> entries) throws IOException;

    @Override
    void close() throws IOException;
}
