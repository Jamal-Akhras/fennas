package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AuditRecord;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.policy.Decision;
import java.io.ByteArrayInputStream;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

class FallbackTest extends GatewayTestSupport {

    private final Gateway gateway;

    @Autowired
    FallbackTest(Gateway gateway) {
        this.gateway = gateway;
    }

    private HttpResponse<String> chat(String model) throws Exception {
        return chat(model, "internal");
    }

    private HttpResponse<String> chat(String model, String dataClass) throws Exception {
        return chat(CODER_KEY, "{\"model\":\"" + model + "\",\"messages\":[]}", Gateway.DATA_CLASS_HEADER, dataClass);
    }

    private static String traceOf(HttpResponse<String> response) {
        return response.headers().firstValue(TraceIdFilter.HEADER).orElseThrow();
    }

    private static double fallbacks(String model, String provider, String reason) {
        return count(GatewayMetrics.FALLBACKS, "model", model, "provider", provider, "reason", reason);
    }

    @Test
    void answersFromTheFallbackWhenTheProviderCannotBeReached() throws Exception {
        PROVIDER.respond(200, CLOUD_ANSWER);
        double before = fallbacks("sturdy-model", "down", "provider_unavailable");

        HttpResponse<String> response = chat("sturdy-model");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"model\":\"cloud-model\"");
        assertThat(PROVIDER.received())
                .singleElement()
                .satisfies(received -> assertThat(received.body()).contains("\"model\":\"qwen3:235b\""));
        String trace = traceOf(response);
        List<AuditRecord> first = auditRecordsOf(trace);
        assertThat(first.getFirst()).isInstanceOfSatisfying(Intent.class, intent -> {
            assertThat(intent.model()).isEqualTo("sturdy-model");
            assertThat(intent.provider()).isEqualTo("down");
        });
        assertThat(first.get(1))
                .isInstanceOfSatisfying(
                        Outcome.class, outcome -> assertThat(outcome.result()).isEqualTo(Outcome.Result.UNREACHABLE));
        List<AuditRecord> second = auditRecordsOf(trace + ".2");
        assertThat(second.getFirst()).isInstanceOfSatisfying(Intent.class, intent -> {
            assertThat(intent.model()).isEqualTo("cloud-model");
            assertThat(intent.provider()).isEqualTo("cloud");
            assertThat(intent.allowed()).isTrue();
        });
        assertThat(second.get(1))
                .isInstanceOfSatisfying(
                        Outcome.class, outcome -> assertThat(outcome.result()).isEqualTo(Outcome.Result.RESPONDED));
        assertThat(fallbacks("sturdy-model", "down", "provider_unavailable")).isEqualTo(before + 1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void receiptStaysPendingWhileFallbackCanStillSend(boolean keyed) throws Exception {
        String model = keyed ? "sturdy-model" : "backed-model";
        PROVIDER.respond(keyed ? 200 : 503, keyed ? CLOUD_ANSWER : "{\"error\":{\"message\":\"overloaded\"}}");
        UUID requestId = UUID.randomUUID();
        Map<String, String> headers = new HashMap<>(
                Map.of(AttemptHeaders.REQUEST_ID, requestId.toString(), Gateway.DATA_CLASS_HEADER, "internal"));
        if (keyed) {
            headers.put(AttemptHeaders.IDEMPOTENCY_KEY, "fallback-" + requestId);
        }
        CountDownLatch evaluatingFallback = new CountDownLatch(1);
        CountDownLatch finishFallback = new CountDownLatch(1);
        AtomicInteger dataClassReads = new AtomicInteger();
        Function<String, @Nullable String> paused = name -> {
            // The fingerprint and primary admission each read this header before fallback admission.
            if (Gateway.DATA_CLASS_HEADER.equals(name) && dataClassReads.incrementAndGet() == 3) {
                evaluatingFallback.countDown();
                try {
                    assertThat(finishFallback.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }
            return headers.get(name);
        };
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Gateway.Result> original = threads.submit(() -> completeWithFallback(model, paused));
            try {
                assertThat(evaluatingFallback.await(10, TimeUnit.SECONDS)).isTrue();
                if (keyed) {
                    assertThat(completeWithFallback(model, headers::get).status())
                            .isEqualTo(202);
                }
                var receipt = Objects.requireNonNull(gateway.receiptAudit())
                        .findAttempt("coder", requestId)
                        .orElseThrow();
                assertThat(receipt.evidence().result()).isEqualTo(AttemptEvidence.Result.PENDING);
                assertThat(ReceiptView.of(receipt).retrySafety()).isEqualTo("inconclusive");
                assertThat(PROVIDER.received()).hasSize(keyed ? 0 : 1);
                PROVIDER.respond(200, CLOUD_ANSWER);
            } finally {
                finishFallback.countDown();
            }
            assertThat(original.get(10, TimeUnit.SECONDS).status()).isEqualTo(200);
            assertThat(Objects.requireNonNull(gateway.receiptAudit())
                            .findAttempt("coder", requestId)
                            .orElseThrow()
                            .evidence()
                            .result())
                    .isEqualTo(AttemptEvidence.Result.SUCCESS);
            if (keyed) {
                assertThat(completeWithFallback(model, headers::get).status()).isEqualTo(200);
            }
            assertThat(PROVIDER.received()).hasSize(keyed ? 1 : 2);
        }
    }

    private Gateway.Result completeWithFallback(String model, Function<String, @Nullable String> headers) {
        byte[] body = "{\"model\":\"%s\",\"messages\":[]}".formatted(model).getBytes(StandardCharsets.UTF_8);
        return gateway.complete(
                        UUID.randomUUID().toString(),
                        WireFormat.OPENAI,
                        Optional.of(CODER_KEY.value()),
                        new ByteArrayInputStream(body),
                        headers,
                        TestGateway.NOT_STREAMED)
                .orElseThrow();
    }

    @Test
    void neverFallsBackWhereThePolicyKeepsTheData() throws Exception {
        PROVIDER.respond(200, CLOUD_ANSWER);
        UUID requestId = UUID.randomUUID();

        HttpResponse<String> response = chat(
                CODER_KEY,
                "{\"model\":\"sturdy-model\",\"messages\":[{\"role\":\"user\",\"content\":\"Say hello\"}]}",
                Gateway.DATA_CLASS_HEADER,
                "confidential",
                AttemptHeaders.REQUEST_ID,
                requestId.toString());

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).contains("\"code\":\"provider_unavailable\"");
        assertThat(PROVIDER.received()).isEmpty();
        String trace = traceOf(response);
        assertThat(auditRecordsOf(trace + ".2")).singleElement().isInstanceOfSatisfying(Intent.class, intent -> {
            assertThat(intent.model()).isEqualTo("cloud-model");
            assertThat(intent.provider()).isEqualTo("cloud");
            assertThat(intent.decision()).isInstanceOf(Decision.Deny.class);
            assertThat(intent.steps()).anySatisfy(step -> {
                assertThat(step.guard()).isEqualTo("data-class");
                assertThat(step.monitored()).isFalse();
                assertThat(step.decision()).isInstanceOf(Decision.Deny.class);
            });
        });

        var audit = Objects.requireNonNull(gateway.receiptAudit());
        var receipt = audit.findAttempt("coder", requestId).orElseThrow();
        assertThat(audit.findAttemptByTrace("coder", trace))
                .hasValueSatisfying(found -> assertThat(found.latest()).isEqualTo(receipt.latest()));
        assertThat(receipt.evidence().result()).isEqualTo(AttemptEvidence.Result.FAILURE);
        assertThat(receipt.evidence().dispatch()).isEqualTo(AttemptEvidence.Dispatch.NOT_DISPATCHED);
        assertThat(receipt.evidence().failure()).isEqualTo(Outcome.Result.UNREACHABLE.code());

        HttpResponse<String> direct = chat("cloud-model", "confidential");
        assertThat(direct.statusCode()).isEqualTo(404);
        assertThat(direct.body()).contains("\"code\":\"model_not_found\"");
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void neverFallsBackAfterLosingTheResponseToAnUnkeyedRequest() throws Exception {
        PROVIDER.respond(200, CLOUD_ANSWER);
        PROVIDER.truncateBody();

        HttpResponse<String> response = chat("backed-model");

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).contains("\"code\":\"provider_unavailable\"");
        assertThat(PROVIDER.received()).hasSize(1);
        String trace = traceOf(response);
        assertThat(auditRecordsOf(trace).getLast()).isInstanceOfSatisfying(Outcome.class, outcome -> {
            assertThat(outcome.result()).isEqualTo(Outcome.Result.TRANSPORT_LOST);
            assertThat(outcome.status()).isEqualTo(200);
        });
        assertThat(auditRecordsOf(trace + ".2")).isEmpty();
    }

    @Test
    void fallsBackWhenTheProviderFailsButNotWhenItRefusesTheRequest() throws Exception {
        PROVIDER.respond(503, "{\"error\":{\"message\":\"overloaded\"}}");
        HttpResponse<String> overloaded = chat("backed-model");
        assertThat(overloaded.statusCode()).isEqualTo(502);
        assertThat(PROVIDER.received()).hasSize(2);

        PROVIDER.reset();
        PROVIDER.respond(429, "{\"error\":{\"message\":\"slow down\"}}");
        HttpResponse<String> limited = chat("backed-model");
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(PROVIDER.received()).hasSize(2);

        PROVIDER.reset();
        PROVIDER.respond(400, "{\"error\":{\"message\":\"messages must not be empty\"}}");
        HttpResponse<String> refused = chat("backed-model");
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("messages must not be empty");
        assertThat(PROVIDER.received()).hasSize(1);
        assertThat(auditRecordsOf(traceOf(refused) + ".2")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void truncatedRateLimitBodyDoesNotHideTheRejection(boolean streaming) throws Exception {
        PROVIDER.respond(429, "{\"error\":{\"message\":\"not for the client\"}}");
        PROVIDER.truncateBody();

        HttpResponse<String> response =
                chat(CODER_KEY, "{\"model\":\"backed-model\",\"messages\":[],\"stream\":" + streaming + "}");

        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("Retry-After")).contains("7");
        assertThat(response.body())
                .contains("\"code\":\"provider_rate_limited\"")
                .doesNotContain("not for the client");
        assertThat(PROVIDER.received()).hasSize(1);
        String trace = traceOf(response);
        assertThat(auditRecordsOf(trace).getLast()).isInstanceOfSatisfying(Outcome.class, outcome -> {
            assertThat(outcome.result()).isEqualTo(Outcome.Result.RESPONDED);
            assertThat(outcome.status()).isEqualTo(429);
            assertThat(outcome.cost().nanos()).isZero();
        });
        assertThat(auditRecordsOf(trace + ".2")).isEmpty();
    }

    @Test
    void spillsOverWhenTheProviderIsBusy() throws Exception {
        PROVIDER.respond(200, CLOUD_ANSWER);
        PROVIDER.delay(Duration.ofSeconds(1));
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<HttpResponse<String>> first = threads.submit(() -> chat("gpu-model"));
            awaitProviderCall();

            HttpResponse<String> spilled = chat("spill-model");

            assertThat(spilled.statusCode()).isEqualTo(200);
            assertThat(spilled.body()).contains("\"model\":\"cloud-model\"");
            assertThat(auditRecordsOf(traceOf(spilled))).isEmpty();
            assertThat(auditRecordsOf(traceOf(spilled) + ".2")).hasSize(2);
            assertThat(first.get().statusCode()).isEqualTo(200);
        }
    }

    @Test
    void fallsBackBeforeAStreamStarts() throws Exception {
        PROVIDER.respond(200, """
                data: {"id":"c","model":"qwen3:235b","choices":[{"delta":{"content":"Hi"}}]}

                data: [DONE]

                """);

        HttpResponse<String> response = chat(CODER_KEY, "{\"model\":\"sturdy-model\",\"stream\":true,\"messages\":[]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"model\":\"cloud-model\"").contains("data: [DONE]");
    }
}
