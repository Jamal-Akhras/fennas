package io.github.jamalakhras.fennas.gateway;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

final class Relay {

    private static final String BEARER = "Bearer ";

    private Relay() {}

    static Function<String, @Nullable String> clientHeaders(HttpHeaders headers) {
        for (String name : List.of(AttemptHeaders.REQUEST_ID, AttemptHeaders.IDEMPOTENCY_KEY)) {
            var values = headers.get(name);
            if (values != null && values.size() != 1) {
                throw GatewayException.invalidRequest("An attempt header must occur only once", name);
            }
        }
        return headers::getFirst;
    }

    static Optional<String> credential(HttpHeaders headers) {
        String authorization = headers.getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
            return Optional.of(authorization.substring(BEARER.length()).strip());
        }
        return Optional.ofNullable(headers.getFirst("x-api-key"));
    }

    static ResponseEntity<byte[]> response(Gateway.Result result) {
        return ResponseEntity.status(result.status())
                .headers(headers -> {
                    headers.set(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                    result.headers().forEach(headers::set);
                })
                .body(result.body().getBytes(StandardCharsets.UTF_8));
    }
}
