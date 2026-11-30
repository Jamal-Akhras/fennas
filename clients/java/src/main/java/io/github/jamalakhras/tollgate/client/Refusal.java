package io.github.jamalakhras.tollgate.client;

import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Why Tollgate refused or failed a call, read from the error response.
 *
 * <p>Get one with {@link TollgateOpenAI#refusal} or {@link TollgateAnthropic#refusal}.
 *
 * @param code Tollgate's error code, such as {@code policy_denied} or {@code budget_exceeded}
 * @param message the vendor SDK exception's message; empty if it has none
 * @param status the HTTP status
 * @param traceId the ID that identifies this call in the audit trail
 * @param retryAfter the {@code Retry-After} header in seconds; {@code null} if absent or not a whole number of seconds
 */
public record Refusal(
        String code,
        String message,
        int status,
        @Nullable String traceId,
        @Nullable Long retryAfter) {

    static Optional<Refusal> of(Function<String, List<String>> headers, int status, @Nullable String message) {
        String code = Tollgate.first(headers, Tollgate.ERROR);
        if (code == null) {
            return Optional.empty();
        }
        return Optional.of(new Refusal(
                code,
                message == null ? "" : message,
                status,
                Tollgate.first(headers, Tollgate.TRACE_ID),
                Tollgate.number(Tollgate.first(headers, Tollgate.RETRY_AFTER))));
    }
}
