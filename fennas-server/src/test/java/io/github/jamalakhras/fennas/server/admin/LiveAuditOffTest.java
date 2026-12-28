package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.testsupport.TestPorts;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class LiveAuditOffTest {

    private static final int ADMIN_PORT = TestPorts.free();
    private static final String ADMIN_TOKEN = "a-long-enough-admin-token-for-tests-0005";

    @DynamicPropertySource
    static void adminPort(DynamicPropertyRegistry registry) {
        registry.add("fennas.admin.port", () -> ADMIN_PORT);
        registry.add("fennas.admin.token", () -> ADMIN_TOKEN);
    }

    @Test
    void answers409WhenTheAuditTrailIsOff() throws Exception {
        for (String path : new String[] {"/live", "/activity"}) {
            HttpResponse<String> response =
                    TestHttp.get(ADMIN_PORT, "/admin/v1" + path, "Authorization", "Bearer " + ADMIN_TOKEN);

            assertThat(response.statusCode()).isEqualTo(409);
            assertThat(response.body())
                    .contains("\"code\":\"audit_off\"")
                    .contains("The live view reads the audit trail, and audit.mode is off");
        }
    }

    @Test
    void refusesAuditInspectionAndChargeCorrectionWithoutAnAuditTrail() throws Exception {
        var audit = TestHttp.get(ADMIN_PORT, "/admin/v1/audit", "Authorization", "Bearer " + ADMIN_TOKEN);
        assertThat(audit.statusCode()).isEqualTo(409);
        assertThat(audit.body()).contains("\"code\":\"audit_off\"");

        var adjustment = TestHttp.send(
                "POST",
                ADMIN_PORT,
                "/admin/v1/tenants/app/receipts/b9603688-ca33-4b32-ade5-78744b59fef8/adjustments",
                """
                {"adjustment_id":"88825edb-48cf-4053-a02a-80789007832c","expected_current":"0.1",
                 "corrected_total":"0.2","currency":"USD","reason":"RECONCILIATION"}
                """,
                "Authorization",
                "Bearer " + ADMIN_TOKEN,
                "Content-Type",
                "application/json");
        assertThat(adjustment.statusCode()).isEqualTo(503);
        assertThat(adjustment.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(adjustment.body()).contains("\"code\":\"adjustment_unavailable\"");
    }

    @Test
    void rejectsOutOfRangeDrainTimeoutsWithoutChangingReadiness() throws Exception {
        for (int seconds : new int[] {0, 301}) {
            var rejected = TestHttp.send(
                    "POST",
                    ADMIN_PORT,
                    "/admin/v1/operations/stop?timeoutSeconds=" + seconds,
                    "",
                    "Authorization",
                    "Bearer " + ADMIN_TOKEN);
            assertThat(rejected.statusCode()).isEqualTo(400);
            assertThat(rejected.body()).contains("\"code\":\"invalid_request\"");
        }
        var readiness =
                TestHttp.get(ADMIN_PORT, "/admin/v1/operations/readiness", "Authorization", "Bearer " + ADMIN_TOKEN);
        assertThat(readiness.statusCode()).isEqualTo(200);
        assertThat(readiness.body()).contains("\"ready\":true", "\"draining\":false", "\"receipts_enabled\":false");
    }
}
