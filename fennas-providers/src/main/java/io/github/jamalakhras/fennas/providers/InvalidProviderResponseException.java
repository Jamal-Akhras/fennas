package io.github.jamalakhras.fennas.providers;

import org.jspecify.annotations.Nullable;

public final class InvalidProviderResponseException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final @Nullable Integer status;

    InvalidProviderResponseException(String message) {
        super(message);
        status = null;
    }

    InvalidProviderResponseException(InvalidProviderResponseException cause, @Nullable Integer status) {
        super(cause.getMessage(), cause);
        this.status = status;
    }

    public @Nullable Integer status() {
        return status;
    }
}
