package io.github.jamalakhras.tollgate.core.policy;

import java.util.Objects;

/** A guard's answer: {@link #ALLOW}, or a denial made with {@link #deny}. */
public sealed interface Decision {

    Decision ALLOW = new Allow();

    /** A denial. The message is sent to the caller as the error message, so write it for them. */
    static Decision deny(Refusal refusal, String message) {
        return new Deny(refusal, message);
    }

    record Allow() implements Decision {}

    record Deny(Refusal refusal, String message) implements Decision {

        public Deny {
            Objects.requireNonNull(refusal, "refusal");
            Objects.requireNonNull(message, "message");
        }
    }
}
