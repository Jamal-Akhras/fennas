package io.github.jamalakhras.fennas.core.redact;

public final class UnreadableAttachmentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public enum Reason {
        UNREADABLE,
        TOO_LARGE,
        OUT_OF_TIME
    }

    private final Reason reason;

    public UnreadableAttachmentException(Reason reason, String detail) {
        super(detail);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
