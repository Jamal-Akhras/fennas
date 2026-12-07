package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;

class ConfigEditsOffTest extends ServerTestSupport {

    private static HttpResponse<String> put(String path, String body) throws Exception {
        return admin("PUT", path, body, "Content-Type", "application/json", "If-Match", "\"anything\"");
    }

    private static HttpResponse<String> send(String method, String path) throws Exception {
        return admin(method, path, "", "If-Match", "\"anything\"");
    }

    @Test
    void refusesEveryEditAndLeavesTheFileAlone() throws Exception {
        byte[] before = Files.readAllBytes(CONFIG);

        HttpResponse<String> response = put("/policies/default/guards/0/mode", "{\"mode\":\"monitor\"}");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("\"code\":\"edits_off\"").contains("FENNAS_ADMIN_EDITS=file");
        assertThat(Files.readAllBytes(CONFIG)).isEqualTo(before);
    }

    @Test
    void refusesABudgetEdit() throws Exception {
        HttpResponse<String> response = put("/tenants/metered/budget", "{\"limit\":\"5\",\"period\":\"daily\"}");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("\"code\":\"edits_off\"");
    }

    @Test
    void refusesToCreateOrRevokeAKey() throws Exception {
        byte[] before = Files.readAllBytes(CONFIG);

        HttpResponse<String> created = send("POST", "/tenants/metered/keys");
        HttpResponse<String> revoked = send("DELETE", "/keys/" + KEY.id());

        assertThat(created.statusCode()).isEqualTo(409);
        assertThat(created.body()).contains("\"code\":\"edits_off\"").doesNotContain("fen_");
        assertThat(revoked.statusCode()).isEqualTo(409);
        assertThat(Files.readAllBytes(CONFIG)).isEqualTo(before);
    }

    @Test
    void answersEditsOffBeforeCheckingTheBody() throws Exception {
        assertThat(put("/policies/default/guards/0/mode", "{\"mode\":\"off\"}").statusCode())
                .isEqualTo(409);
        assertThat(put("/policies/default/guards/0/mode", "not json").statusCode())
                .isEqualTo(409);
        assertThat(put("/policies/default/guards/x/mode", "{\"mode\":\"monitor\"}")
                        .statusCode())
                .isEqualTo(409);
        assertThat(put("/tenants/metered/budget", "{\"limit\":\"abc\",\"period\":\"daily\"}")
                        .statusCode())
                .isEqualTo(409);
    }

    private static HttpResponse<String> tried(String method, String path, String body) throws Exception {
        String version = versionIn(admin("/config"));
        return admin(method, path + "?dryRun=true", body, "Content-Type", "application/json", "If-Match", version);
    }

    @Test
    void letsEachEditBeTriedAndLeavesTheFileAlone() throws Exception {
        byte[] before = Files.readAllBytes(CONFIG);

        HttpResponse<String> mode = tried("PUT", "/policies/default/guards/0/mode", "{\"mode\":\"monitor\"}");
        HttpResponse<String> budget = tried("PUT", "/tenants/metered/budget", "{\"limit\":\"5\",\"period\":\"daily\"}");
        HttpResponse<String> revoked = tried("DELETE", "/keys/" + KEY.id(), "");

        for (HttpResponse<String> response : List.of(mode, budget, revoked)) {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("\"changed\":true").contains("\"diff\":\"@@ ");
        }
        assertThat(Files.readAllBytes(CONFIG)).isEqualTo(before);
    }

    @Test
    void answersABadBodyOfADryRunWith400() throws Exception {
        assertThat(tried("PUT", "/policies/default/guards/0/mode", "{\"mode\":\"off\"}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(tried("PUT", "/policies/default/guards/0/mode", "not json").statusCode())
                .isEqualTo(400);
        assertThat(tried("PUT", "/tenants/metered/budget", "{\"limit\":\"abc\",\"period\":\"daily\"}")
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    void refusesATenantEditUnlessItIsOnlyTried() throws Exception {
        byte[] before = Files.readAllBytes(CONFIG);

        HttpResponse<String> written = put("/tenants/support-bot/policy", "{\"policy\":\"default\"}");
        HttpResponse<String> tried = tried("PUT", "/tenants/support-bot/policy", "{\"policy\":\"default\"}");

        assertThat(written.statusCode()).isEqualTo(409);
        assertThat(written.body()).contains("\"code\":\"edits_off\"");
        assertThat(tried.statusCode()).isEqualTo(200);
        assertThat(tried.body()).contains("\"changed\":true");
        assertThat(Files.readAllBytes(CONFIG)).isEqualTo(before);
    }

    @Test
    void refusesAGuardEditUnlessItIsOnlyTried() throws Exception {
        byte[] before = Files.readAllBytes(CONFIG);
        String body = "{\"type\":\"request-size\",\"maxBytes\":100}";

        HttpResponse<String> written = admin(
                "POST",
                "/policies/default/guards",
                body,
                "Content-Type",
                "application/json",
                "If-Match",
                "\"anything\"");
        HttpResponse<String> tried = tried("POST", "/policies/default/guards", body);

        assertThat(written.statusCode()).isEqualTo(409);
        assertThat(tried.statusCode()).isEqualTo(200);
        assertThat(tried.body()).contains("\"changed\":true").contains("\"diff\":\"@@ ");
        assertThat(Files.readAllBytes(CONFIG)).isEqualTo(before);
    }
}
