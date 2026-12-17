package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class AttemptHeadersTest {
    @Test
    void ordinaryCallsDoNotCreateAnAttempt() {
        assertThat(AttemptHeaders.read(name -> null)).isNull();
    }

    @Test
    void rejectsAmbiguousAndMalformedIdentitiesWithoutEchoingTheirValues() {
        var headers = new HttpHeaders();
        headers.add(AttemptHeaders.IDEMPOTENCY_KEY, "first-key");
        headers.add(AttemptHeaders.IDEMPOTENCY_KEY, "second-key");
        assertThatThrownBy(() -> Relay.clientHeaders(headers))
                .isInstanceOfSatisfying(
                        GatewayException.class, e -> assertThat(e.code()).isEqualTo("invalid_request"))
                .hasMessageNotContaining("first-key");
        for (var malformed : java.util.List.of(
                Map.of(AttemptHeaders.REQUEST_ID, "1-2-3-4-5"),
                Map.of(AttemptHeaders.IDEMPOTENCY_KEY, "a b"),
                Map.of(AttemptHeaders.IDEMPOTENCY_KEY, "x".repeat(129)))) {
            assertThatThrownBy(() -> AttemptHeaders.read(malformed::get))
                    .isInstanceOfSatisfying(
                            GatewayException.class, e -> assertThat(e.code()).isEqualTo("invalid_request"));
        }
    }

    @Test
    void callerUuidAndIdempotencyKeyAreIndependent() {
        UUID id = UUID.randomUUID();
        AttemptHeaders identity = java.util.Objects.requireNonNull(
                AttemptHeaders.read(Map.of(AttemptHeaders.REQUEST_ID, id.toString())::get));
        assertThat(identity.requestId()).isEqualTo(id);
        assertThat(identity.idempotencyKey()).isNull();
    }
}
