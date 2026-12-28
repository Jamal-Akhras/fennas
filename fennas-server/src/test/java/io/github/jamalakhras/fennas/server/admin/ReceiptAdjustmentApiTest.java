package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.audit.AttemptEvent;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.gateway.audit.AuditBatches;
import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ReceiptAdjustmentApiTest extends ServerTestSupport {

    private static final String JSON = "application/json";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Test
    void onlyTheAuthenticatedAdminPortCanSubmitAChargeCorrection() throws Exception {
        String path = path(UUID.randomUUID().toString());
        String body = body();
        String route = "/admin/v1" + path;

        assertThat(post(route, body, "Authorization", "Bearer " + ADMIN_TOKEN).statusCode())
                .isEqualTo(404);
        assertThat(TestHttp.send("POST", ADMIN_PORT, route, body, "Content-Type", JSON)
                        .statusCode())
                .isEqualTo(401);
        assertThat(TestHttp.send(
                                "POST",
                                ADMIN_PORT,
                                route,
                                body,
                                "Authorization",
                                "Bearer " + KEY.value(),
                                "Content-Type",
                                JSON)
                        .statusCode())
                .isEqualTo(401);
        assertThat(admin("POST", path, body, "Content-Type", JSON).statusCode()).isEqualTo(404);
    }

    @Test
    void fixedSchemaRejectsContentBeforeLookingUpAnAttempt() throws Exception {
        String path = path(UUID.randomUUID().toString());
        String body = body();
        for (String invalid : new String[] {
            body.replace("\"0.000008\"", "0.000008"),
            body.replace("0.000010", "-0.000010"),
            body.replace("0.000008", "0.0000000008"),
            body.replace("0.000008", "9999999999.999999999"),
            body.replace("USD", "usd"),
            body.replace("USD", "ZZZ"),
            body.replace("expected_current", "memo"),
            body.replace("RECONCILIATION", "private operator note"),
            body.replace("\"reason\":", "\"memo\":\"unbounded data\",\"reason\":"),
            body.replace("\"reason\":", "\"reason\":\"RECONCILIATION\",\"reason\":"),
            body + "{}",
            "",
            "[]",
            " ".repeat(1025)
        }) {
            var response = admin("POST", path, invalid, "Content-Type", JSON);
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body())
                    .contains("invalid_request")
                    .doesNotContain("private operator note", "unbounded data");
        }
        assertThat(admin("POST", path("1-1-1-1-1"), body, "Content-Type", JSON).statusCode())
                .isEqualTo(400);
    }

    @Test
    void appliesExactlyOneSignedCorrectionWithoutChangingTheOriginalOutcomeOrDispatchingAgain() throws Exception {
        PROVIDER.respond(200, """
                {"id":"tracked","choices":[],"usage":{"prompt_tokens":7,"completion_tokens":3}}
                """);
        var call = post(
                CHAT,
                "{\"model\":\"qwen3\",\"messages\":[]}",
                "Authorization",
                "Bearer " + KEY.value(),
                "X-Fennas-Request-Id",
                UUID.randomUUID().toString());
        assertThat(call.statusCode()).isEqualTo(200);
        String traceId = call.headers().firstValue("X-Fennas-Trace-Id").orElseThrow();
        String route = path(traceId);
        var original = auditRecordsOf(call);
        Outcome outcome = original.stream()
                .filter(Outcome.class::isInstance)
                .map(Outcome.class::cast)
                .findFirst()
                .orElseThrow();
        String currency = outcome.cost().currency().getCurrencyCode();
        String expected = outcome.cost().toBigDecimal().toPlainString();
        String corrected =
                outcome.cost().toBigDecimal().add(new BigDecimal("0.000008")).toPlainString();
        UUID id = UUID.randomUUID();
        String adjustment = body(id, expected, corrected, currency);

        var otherTenant = submit(route.replace("/support-bot/", "/metered/"), adjustment);
        assertThat(otherTenant.statusCode()).isEqualTo(404);
        assertThat(otherTenant.body()).contains("not_found").doesNotContain(traceId, id.toString());

        var applied = submit(route, adjustment);
        assertThat(applied.statusCode()).isEqualTo(200);
        assertThat(applied.headers().firstValue("Cache-Control")).contains("no-store");
        var proof = MAPPER.readTree(applied.body());
        assertThat(proof.path("seal_state").asString()).isEqualTo("sealed");
        assertThat(proof.path("proof").path("encoding").asString()).isNotBlank();
        assertThat(proof.path("seal").path("signature").asString()).isNotBlank();
        assertThat(proof.path("record").path("adjustmentId").asString()).isEqualTo(id.toString());
        assertThat(new BigDecimal(proof.path("record")
                        .path("correctedTotal")
                        .path("amount")
                        .asString()))
                .isEqualByComparingTo(corrected);
        var replay = submit(route, adjustment);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(MAPPER.readTree(replay.body())).isEqualTo(proof);

        var stale = submit(route, body(UUID.randomUUID(), expected, "0.000009", currency));
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(stale.body()).contains("adjustment_conflict");
        var reusedId = submit(route, body(id, corrected, "0.000009", currency));
        assertThat(reusedId.statusCode()).isEqualTo(409);
        assertThat(reusedId.body()).contains("adjustment_conflict");
        var unchanged = submit(route, body(UUID.randomUUID(), corrected, corrected, currency));
        assertThat(unchanged.statusCode()).isEqualTo(409);
        assertThat(unchanged.body()).contains("not eligible");

        var records = auditRecordsOf(call);
        assertThat(records)
                .filteredOn(record -> !(record instanceof ChargeAdjustment))
                .containsExactlyElementsOf(original);
        assertThat(records)
                .filteredOn(ChargeAdjustment.class::isInstance)
                .singleElement()
                .satisfies(record -> {
                    var correction = (ChargeAdjustment) record;
                    assertThat(correction.adjustmentId()).isEqualTo(id);
                    assertThat(correction.expectedCurrent()).isEqualTo(outcome.cost());
                });
        assertThat(PROVIDER.received()).hasSize(1);

        long attemptBatch = AuditBatches.recent(AUDIT_DIRECTORY, 20).stream()
                .filter(batch -> batch.records().stream()
                        .anyMatch(record ->
                                record instanceof AttemptEvent && record.id().equals(traceId)))
                .findFirst()
                .orElseThrow()
                .seal()
                .batch();
        assertBatchLeaf(attemptBatch, traceId, "attempt");
        assertBatchLeaf(proof.path("seal").path("batch").asLong(), traceId, "charge_adjustment");
    }

    private static void assertBatchLeaf(long batch, String traceId, String type) throws Exception {
        var response = admin("/audit/batches/" + batch);
        assertThat(response.statusCode()).isEqualTo(200);
        var detail = MAPPER.readTree(response.body());
        assertThat(detail.path("signatureValid").asBoolean()).isTrue();
        assertThat(detail.path("rootMatches").asBoolean()).isTrue();
        assertThat(detail.path("leaves")).anySatisfy(leaf -> {
            assertThat(leaf.path("id").asString()).isEqualTo(traceId);
            assertThat(leaf.path("type").asString()).isEqualTo(type);
            assertThat(leaf.path("time").asString()).isNotBlank();
            assertThat(leaf.path("leafHash").asString()).hasSize(64);
        });
    }

    private static HttpResponse<String> submit(String route, String body) throws Exception {
        return admin("POST", route, body, "Content-Type", JSON);
    }

    private static String path(String trace) {
        return "/tenants/support-bot/receipts/" + trace + "/adjustments";
    }

    private static String body() {
        return body(UUID.randomUUID(), "0.000010", "0.000008", "USD");
    }

    private static String body(UUID id, String expected, String corrected, String currency) {
        return """
                {"adjustment_id":"%s","expected_current":"%s","corrected_total":"%s",
                 "currency":"%s","reason":"RECONCILIATION"}
                """.formatted(id, expected, corrected, currency);
    }
}
