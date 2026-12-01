package io.github.jamalakhras.fennas.client;

import java.util.List;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Names of the headers Fennas reads from a request. Set them on a single call, for example with
 * {@code putAdditionalHeader}.
 *
 * <p>Build the client with {@link FennasOpenAI} or {@link FennasAnthropic}.
 */
public final class Fennas {

    /** The data class this call belongs to. It may not be less strict than the tenant's own. */
    public static final String DATA_CLASS = "X-Fennas-Data-Class";
    /** The end user the call is for. Fennas records it only when the tenant's {@code userHeader} names this header. */
    public static final String USER = "X-Fennas-User";
    /**
     * Set to {@code true} to get the estimated cost without calling the model or spending anything. Only tenants with
     * {@code showCosts: true} may use it.
     */
    public static final String DRY_RUN = "X-Fennas-Dry-Run";

    static final String TRACE_ID = "X-Fennas-Trace-Id";
    static final String COST = "X-Fennas-Cost";
    static final String COST_MAX = "X-Fennas-Cost-Max";
    static final String OUTPUT_LIMITED = "X-Fennas-Output-Limited";
    static final String ERROR = "X-Fennas-Error";
    static final String RETRY_AFTER = "Retry-After";

    private static final String DEFAULT_BASE_URL = "http://localhost:8080";

    private Fennas() {}

    static String baseUrl(@Nullable String given) {
        String url = given == null || given.isEmpty() ? DEFAULT_BASE_URL : given;
        return url.replaceAll("/+$", "");
    }

    static String apiKey(@Nullable String given) {
        if (given == null || given.isEmpty()) {
            throw new IllegalStateException("Set FENNAS_API_KEY or pass an API key");
        }
        return given;
    }

    static @Nullable String first(Function<String, List<String>> headers, String name) {
        List<String> values = headers.apply(name);
        return values.isEmpty() ? null : values.get(0);
    }

    static @Nullable Long number(@Nullable String text) {
        return text != null && text.matches("[0-9]{1,18}") ? Long.valueOf(text) : null;
    }
}
