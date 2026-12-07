package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.testsupport.TestPorts;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class TenantEditApiTest {

    @LocalServerPort
    private int port;

    private static final int ADMIN_PORT = TestPorts.free();
    private static final String ADMIN_TOKEN = "a-long-enough-admin-token-for-tests-0005";
    private static final Path FOLDER = temporaryFolder();
    private static final Path CONFIG = FOLDER.resolve("fennas.yaml");
    private static final Path ORIGINAL = Path.of(CONFIG + ".original");
    private static final Pattern VERSION = Pattern.compile("\"version\":\"([0-9a-f]{64})\"");
    private static final Pattern KEY = Pattern.compile("\"key\":\"(fen_[^\"]+)\"");

    @DynamicPropertySource
    static void server(DynamicPropertyRegistry registry) {
        write(SampleConfig.TEXT);
        registry.add("fennas.config", CONFIG::toString);
        registry.add("fennas.admin.port", () -> ADMIN_PORT);
        registry.add("fennas.admin.token", () -> ADMIN_TOKEN);
        registry.add("fennas.admin.edits", () -> "file");
    }

    private static Path temporaryFolder() {
        try {
            Path folder = Files.createTempDirectory("fennas-tenant-edits");
            folder.toFile().deleteOnExit();
            return folder;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(String text) {
        try {
            Files.writeString(CONFIG, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterEach
    void putTheSampleBack() throws Exception {
        write(SampleConfig.TEXT);
        Files.deleteIfExists(ORIGINAL);
        admin("POST", "/admin/v1/config/reload", "", "");
    }

    private static HttpResponse<String> admin(String method, String path, String body, String ifMatch)
            throws IOException, InterruptedException {
        if (ifMatch.isEmpty()) {
            return TestHttp.send(
                    method,
                    ADMIN_PORT,
                    path,
                    body,
                    "Authorization",
                    "Bearer " + ADMIN_TOKEN,
                    "Content-Type",
                    "application/json");
        }
        return TestHttp.send(
                method,
                ADMIN_PORT,
                path,
                body,
                "Authorization",
                "Bearer " + ADMIN_TOKEN,
                "Content-Type",
                "application/json",
                "If-Match",
                "\"" + ifMatch + "\"");
    }

    private static String view() throws IOException, InterruptedException {
        return admin("GET", "/admin/v1/config", "", "").body();
    }

    private static String version() throws IOException, InterruptedException {
        Matcher matcher = VERSION.matcher(view());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private static HttpResponse<String> edit(String method, String path, String body)
            throws IOException, InterruptedException {
        return admin(method, "/admin/v1" + path, body, version());
    }

    private static HttpResponse<String> put(String path, String body) throws IOException, InterruptedException {
        return edit("PUT", path, body);
    }

    @Test
    void choosesATenantsModels() throws Exception {
        HttpResponse<String> response = put("/tenants/app/models", "{\"models\":[\"small\",\"bare\"]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"changed\":true").contains("\"diff\":\"@@ ");
        assertThat(view()).contains("\"models\":[\"small\",\"bare\"]");
    }

    @Test
    void choosesATenantsPolicy() throws Exception {
        HttpResponse<String> response = put("/tenants/app/policy", "{\"policy\":\"loose\"}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(view()).contains("\"name\":\"app\",\"dataClass\":\"internal\",\"policy\":\"loose\"");
    }

    @Test
    void setsATenantsDataClass() throws Exception {
        HttpResponse<String> response = put("/tenants/paid/data-class", "{\"dataClass\":\"confidential\"}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(view()).contains("\"name\":\"paid\",\"dataClass\":\"confidential\"");
    }

    @Test
    void setsATenantsRateLimits() throws Exception {
        HttpResponse<String> response =
                put("/tenants/app/limits", "{\"requestsPerMinute\":60,\"tokensPerMinute\":null,\"concurrent\":4}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(view()).contains("\"requestsPerMinute\":60").contains("\"concurrent\":4");
        assertThat(Files.readString(CONFIG)).contains("requestsPerMinute: 60").doesNotContain("tokensPerMinute");
    }

    @Test
    void removesATenantsBudget() throws Exception {
        assertThat(view()).contains("\"limit\":\"50\"");

        HttpResponse<String> response = edit("DELETE", "/tenants/paid/budget", "");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"changed\":true");
        assertThat(view()).doesNotContain("\"limit\":\"50\"");
    }

    @Test
    void showsATenantItsCosts() throws Exception {
        HttpResponse<String> response = put("/tenants/app/show-costs", "{\"showCosts\":true}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(view()).contains("\"showsCosts\":true");
    }

    @Test
    void refusesAUserHeaderWhileTheAuditTrailIsOff() throws Exception {
        HttpResponse<String> response = put("/tenants/app/user-header", "{\"userHeader\":\"X-User\"}");

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(response.body()).contains("\"code\":\"invalid_config\"").contains("needs the audit trail");
        assertThat(put("/tenants/app/user-header", "{\"userHeader\":null}").body())
                .contains("\"changed\":false");
    }

    @Test
    void doesNotFindAnUnknownTenant() throws Exception {
        HttpResponse<String> response = put("/tenants/nobody/policy", "{\"policy\":\"loose\"}");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("\"code\":\"not_found\"").contains("No tenant named 'nobody'");
    }

    @Test
    void refusesABodyThatIsNotJson() throws Exception {
        HttpResponse<String> response = put("/tenants/app/policy", "loose");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\":\"invalid_request\"");
    }

    @Test
    void rejectsAFieldThatDoesNotBelong() throws Exception {
        HttpResponse<String> response = put("/tenants/app/limits", "{\"requestPerMinute\":5}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\":\"invalid_request\"");
        assertThat(Files.readString(CONFIG)).isEqualTo(SampleConfig.TEXT);
        assertThat(view()).doesNotContain("\"requestsPerMinute\":5");
    }

    @Test
    void refusesAnUnknownModelInTheReadersWords() throws Exception {
        HttpResponse<String> response = put("/tenants/app/models", "{\"models\":[\"nope\"]}");

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(response.body()).contains("\"code\":\"invalid_config\"").contains("no model named");
    }

    @Test
    void asksForTheConfigVersion() throws Exception {
        HttpResponse<String> response = admin("PUT", "/admin/v1/tenants/app/policy", "{\"policy\":\"loose\"}", "");

        assertThat(response.statusCode()).isEqualTo(428);
        assertThat(response.body()).contains("\"code\":\"precondition_required\"");
    }

    @Test
    void aDryRunChangesNothingOnDisk() throws Exception {
        String before = Files.readString(CONFIG);

        HttpResponse<String> response = put("/tenants/app/policy?dryRun=true", "{\"policy\":\"loose\"}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"changed\":true").contains("\"diff\":\"@@ ");
        assertThat(Files.readString(CONFIG)).isEqualTo(before);
        assertThat(Files.exists(ORIGINAL)).isFalse();
        assertThat(view()).doesNotContain("\"name\":\"app\",\"dataClass\":\"internal\",\"policy\":\"loose\"");
    }

    @Test
    void limitingATenantToOneRequestAMinuteStopsItsSecondCall() throws Exception {
        String key = keyOf(edit("POST", "/tenants/app/keys", ""));
        assertThat(put("/tenants/app/limits", "{\"requestsPerMinute\":1}").statusCode())
                .isEqualTo(200);

        call(key);

        assertThat(call(key)).isEqualTo(429);
    }

    private static final String NEW_TENANT =
            "{\"name\":\"newbie\",\"models\":[\"small\"],\"dataClass\":\"internal\",\"policy\":null}";

    @Test
    void addsATenantThatCanBeGivenAKeyAndThenRemovesIt() throws Exception {
        HttpResponse<String> added = edit("POST", "/tenants", NEW_TENANT);

        assertThat(added.statusCode()).isEqualTo(200);
        assertThat(added.body()).contains("\"changed\":true");
        assertThat(view()).contains("\"name\":\"newbie\"");
        HttpResponse<String> created = edit("POST", "/tenants/newbie/keys", "");
        String key = keyOf(created);
        assertThat(call(key)).isNotEqualTo(401);

        HttpResponse<String> stillHasAKey = edit("DELETE", "/tenants/newbie", "");

        assertThat(stillHasAKey.statusCode()).isEqualTo(409);
        assertThat(stillHasAKey.body()).contains("\"code\":\"in_use\"").contains("still has 1 key");
        String id = ApiKey.parse(key).orElseThrow().id();
        assertThat(edit("DELETE", "/keys/" + id, "").statusCode()).isEqualTo(200);
        assertThat(call(key)).isEqualTo(401);

        HttpResponse<String> removed = edit("DELETE", "/tenants/newbie", "");

        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(view()).doesNotContain("\"name\":\"newbie\"");
    }

    @Test
    void doesNotAddATenantWhoseNameIsTaken() throws Exception {
        HttpResponse<String> response = edit(
                "POST",
                "/tenants",
                "{\"name\":\"app\",\"models\":[\"small\"],\"dataClass\":\"internal\",\"policy\":null}");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("\"code\":\"already_exists\"").contains("already exists");
    }

    @Test
    void doesNotRemoveATenantThatHasKeys() throws Exception {
        String before = Files.readString(CONFIG);

        HttpResponse<String> response = edit("DELETE", "/tenants/app", "");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("\"code\":\"in_use\"").contains("Revoke them first");
        assertThat(Files.readString(CONFIG)).isEqualTo(before);
    }

    private static String keyOf(HttpResponse<String> created) {
        Matcher matcher = KEY.matcher(created.body());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private int call(String key) throws IOException, InterruptedException {
        return TestHttp.send(
                        "POST",
                        port,
                        "/v1/chat/completions",
                        "{\"model\":\"small\",\"messages\":[]}",
                        "Authorization",
                        "Bearer " + key,
                        "Content-Type",
                        "application/json")
                .statusCode();
    }
}
