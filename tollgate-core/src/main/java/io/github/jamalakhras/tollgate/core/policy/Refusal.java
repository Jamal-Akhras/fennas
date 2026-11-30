package io.github.jamalakhras.tollgate.core.policy;

import java.util.Arrays;
import java.util.Locale;

/**
 * Why a guard, the budget or the redaction scan refused a request. A refusal reaches the caller as an HTTP status:
 * {@code INVALID_DATA_CLASS} is 400, {@code POLICY_DENIED} 403, {@code TOO_LARGE} 413, {@code BUDGET_EXCEEDED} 429 and
 * {@code REDACTION_TIMEOUT} 500.
 */
public enum Refusal {
    INVALID_DATA_CLASS,
    POLICY_DENIED,
    TOO_LARGE,
    BUDGET_EXCEEDED,
    REDACTION_TIMEOUT;

    /** The name in lower case, such as {@code policy_denied}. */
    public String code() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * The refusal whose {@link #code()} this is.
     *
     * @throws IllegalArgumentException if there is none
     */
    public static Refusal fromCode(String code) {
        return Arrays.stream(values())
                .filter(refusal -> refusal.code().equals(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown refusal: " + code));
    }
}
