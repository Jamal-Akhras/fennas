package io.github.jamalakhras.fennas.providers;

import java.net.http.HttpResponse;
import org.jspecify.annotations.Nullable;

public final class ProviderUnavailableException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final boolean timedOut;
    private final boolean notDispatched;
    private final HttpResponse.@Nullable ResponseInfo response;

    ProviderUnavailableException(String message, boolean timedOut, Throwable cause) {
        this(message, timedOut, false, null, cause);
    }

    ProviderUnavailableException(
            String message,
            boolean timedOut,
            boolean notDispatched,
            HttpResponse.@Nullable ResponseInfo response,
            Throwable cause) {
        super(message, cause);
        this.timedOut = timedOut;
        this.notDispatched = notDispatched;
        this.response = response;
    }

    public boolean timedOut() {
        return timedOut;
    }

    public boolean notDispatched() {
        return notDispatched;
    }

    public @Nullable Integer status() {
        return response == null ? null : response.statusCode();
    }

    public @Nullable String retryAfter() {
        return response == null
                ? null
                : response.headers().firstValue("Retry-After").orElse(null);
    }
}
