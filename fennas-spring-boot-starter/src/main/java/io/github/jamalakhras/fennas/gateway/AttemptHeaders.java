package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** Client-only identity. Neither header is part of the provider's header allowlist. */
record AttemptHeaders(@Nullable UUID requestId, @Nullable String idempotencyKey) {
    static final String REQUEST_ID = "X-Fennas-Request-Id";
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static @Nullable UUID uuid(@Nullable String value) {
        if (value == null || value.length() != 36) {
            return null;
        }
        try {
            UUID id = UUID.fromString(value);
            return id.toString().equalsIgnoreCase(value) ? id : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static @Nullable AttemptHeaders read(Function<String, @Nullable String> headers) {
        String caller = headers.apply(REQUEST_ID);
        String key = headers.apply(IDEMPOTENCY_KEY);
        if (caller == null && key == null) {
            return null;
        }
        UUID id = uuid(caller);
        if (caller != null && id == null) {
            throw GatewayException.invalidRequest("The caller request ID must be a canonical UUID", REQUEST_ID);
        }
        if (key != null && (key.isEmpty() || key.length() > 128 || !key.chars().allMatch(c -> c >= 33 && c <= 126))) {
            throw GatewayException.invalidRequest(
                    "The idempotency key must contain 1 to 128 visible ASCII characters", IDEMPOTENCY_KEY);
        }
        return new AttemptHeaders(id, key);
    }

    static byte[] fingerprintInput(
            String requestHmac,
            WireFormat endpoint,
            Function<String, @Nullable String> headers,
            @Nullable String userHeader) {
        // The exact body and behavior-changing headers are bound; transport credentials and correlation are not.
        var parts = JSON.createArrayNode();
        parts.add("fennas-idempotency-v1").add(endpoint.configName()).add(requestHmac);
        addHeader(parts, headers.apply(Gateway.DATA_CLASS_HEADER));
        parts.add("true".equalsIgnoreCase(headers.apply(Gateway.DRY_RUN_HEADER)));
        addHeader(parts, userHeader == null ? null : headers.apply(userHeader));
        if (endpoint == WireFormat.ANTHROPIC) {
            addHeader(parts, headers.apply("anthropic-version"));
            addHeader(parts, headers.apply(Gateway.ANTHROPIC_BETA_HEADER));
        }
        return JSON.writeValueAsBytes(parts);
    }

    private static void addHeader(ArrayNode parts, @Nullable String header) {
        if (header == null) {
            parts.addNull();
        } else {
            parts.add(header);
        }
    }
}
