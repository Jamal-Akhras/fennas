package io.github.jamalakhras.tollgate.client;

import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * What Tollgate said about one call, read from its response headers. A value is {@code null} when Tollgate did not send
 * that header.
 *
 * <p>Get one with {@link TollgateOpenAI#receipt} or {@link TollgateAnthropic#receipt}.
 *
 * @param traceId the ID that identifies this call in the audit trail
 * @param cost what the call was charged, such as {@code 0.0412 USD}; sent only to tenants with {@code showCosts: true}
 * @param costMax the most the call could have cost, in the same form; sent only to tenants with {@code showCosts: true}
 * @param outputLimited the output token cap, when the budget lowered it to fit
 */
public record Receipt(
        @Nullable String traceId,
        @Nullable String cost,
        @Nullable String costMax,
        @Nullable Long outputLimited) {

    static Receipt of(Function<String, List<String>> headers) {
        return new Receipt(
                Tollgate.first(headers, Tollgate.TRACE_ID),
                Tollgate.first(headers, Tollgate.COST),
                Tollgate.first(headers, Tollgate.COST_MAX),
                Tollgate.number(Tollgate.first(headers, Tollgate.OUTPUT_LIMITED)));
    }
}
