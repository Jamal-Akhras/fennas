package io.github.jamalakhras.tollgate.core.policy;

import java.util.Objects;

/** A guard's answer: {@link #ALLOW}, or a denial made with {@link #deny}. */
public sealed interface Decision {

    Decision ALLOW = new Allow();

    /** A denial. The message is sent to the caller as the error message, so write it for them. */
    static Decision deny(Refusal refusal, String message) {
        return new Deny(refusal, message);
    }

    /** Makes a value taken from a request safe to show: cut to 100 characters and stripped of control characters. */
    static String quote(String value) {
        return shorten(value, 100);
    }

    private static String shorten(String text, int limit) {
        boolean cut = text.length() > limit && text.codePointCount(0, text.length()) > limit;
        int end = cut ? text.offsetByCodePoints(0, limit - 1) : text.length();
        StringBuilder safe = new StringBuilder(end + 1);
        for (int i = 0; i < end; i++) {
            char c = text.charAt(i);
            safe.append(Character.isISOControl(c) || c == 0x2028 || c == 0x2029 ? ' ' : c);
        }
        return cut ? safe.append('…').toString() : safe.toString();
    }

    record Allow() implements Decision {}

    record Deny(Refusal refusal, String message) implements Decision {

        public Deny {
            Objects.requireNonNull(refusal, "refusal");
            Objects.requireNonNull(message, "message");
            message = shorten(message, 1000);
        }
    }
}
