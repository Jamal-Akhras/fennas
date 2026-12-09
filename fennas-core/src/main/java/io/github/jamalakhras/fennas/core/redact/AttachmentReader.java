package io.github.jamalakhras.fennas.core.redact;

import java.time.Instant;

/** Reads the text of an inline image or PDF, with the position of each word. */
public interface AttachmentReader extends AutoCloseable {

    AttachmentText read(Attachment attachment, Instant deadline);

    @Override
    void close();
}
