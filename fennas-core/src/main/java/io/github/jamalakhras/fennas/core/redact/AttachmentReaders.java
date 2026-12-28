package io.github.jamalakhras.fennas.core.redact;

/** Opens an {@link AttachmentReader}; found with {@link java.util.ServiceLoader}. */
public interface AttachmentReaders {

    AttachmentReader open(AttachmentSettings settings);
}
