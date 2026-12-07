package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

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
class PolicyEditApiTest {

    @LocalServerPort
    private int port;

    private static final int ADMIN_PORT = TestPorts.free();
    private static final String ADMIN_TOKEN = "a-long-enough-admin-token-for-tests-0006";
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
            Path folder = Files.createTempDirectory("fennas-policy-edits");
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

    private static HttpResponse<String> post(String path, String body) throws IOException, InterruptedException {
        return edit("POST", path, body);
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

    @Test
    void loweringTheLargestRequestStopsAnOrdinaryRequest() throws Exception {
        String key = keyOf(post("/tenants/app/keys", ""));

        HttpResponse<String> response =
                put("/policies/default/guards/0", "{\"type\":\"request-size\",\"maxBytes\":10}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"changed\":true").contains("\"diff\":\"@@ ");
        assertThat(view()).contains("\"type\":\"request-size\",\"mode\":\"enforce\",\"maxBytes\":10");
        assertThat(call(key)).isEqualTo(413);
    }

    @Test
    void addsAGuardInMonitorAndRemovesIt() throws Exception {
        HttpResponse<String> added =
                post("/policies/loose/guards", "{\"type\":\"tool-names\",\"mode\":\"monitor\",\"refuse\":[\"shell\"]}");

        assertThat(added.statusCode()).isEqualTo(200);
        String loose = view().substring(view().indexOf("\"name\":\"loose\""));
        assertThat(loose.indexOf("\"type\":\"tool-names\",\"mode\":\"monitor\""))
                .isGreaterThan(loose.indexOf("\"type\":\"data-class\",\"mode\":\"enforce\""));
        assertThat(loose).contains("\"refuse\":[\"shell\"]");

        HttpResponse<String> removed = edit("DELETE", "/policies/loose/guards/1", "");

        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(view()).doesNotContain("\"refuse\":[\"shell\"]");
        assertThat(Files.readString(CONFIG)).doesNotContain("shell");
    }

    @Test
    void doesNotFindAGuardThatIsNotThere() throws Exception {
        HttpResponse<String> response = edit("DELETE", "/policies/default/guards/9", "");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("\"code\":\"not_found\"").contains("Policy 'default' has no guard 9");
    }

    @Test
    void doesNotFindAPolicyThatIsNotThere() throws Exception {
        HttpResponse<String> response = post("/policies/nobody/guards", "{\"type\":\"request-size\",\"maxBytes\":10}");

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("No policy named 'nobody'");
    }

    @Test
    void refusesATypeThatIsNotTheGuardsOwn() throws Exception {
        HttpResponse<String> response =
                put("/policies/default/guards/1", "{\"type\":\"request-size\",\"maxBytes\":10}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body())
                .contains("\"code\":\"invalid_request\"")
                .contains("Guard 1 of policy 'default' is a tool-names guard, not a request-size guard");
    }

    @Test
    void refusesAModeWhenChangingAGuard() throws Exception {
        HttpResponse<String> response =
                put("/policies/default/guards/0", "{\"type\":\"request-size\",\"mode\":\"monitor\",\"maxBytes\":10}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("mode is changed with PUT");
    }

    @Test
    void refusesAMaxBytesOfZeroInTheReadersWords() throws Exception {
        HttpResponse<String> response = put("/policies/default/guards/0", "{\"type\":\"request-size\",\"maxBytes\":0}");

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(response.body()).contains("\"code\":\"invalid_config\"").contains("maxBytes must be positive");
    }

    @Test
    void aDryRunOfRemovingTheDataClassGuardIsRefusedAndWritesNothing() throws Exception {
        String before = Files.readString(CONFIG);

        HttpResponse<String> response = edit("DELETE", "/policies/default/guards/2?dryRun=true", "");

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(response.body())
                .contains("\"code\":\"invalid_config\"")
                .contains("has no data-class guard, so data class 'internal' would not be enforced");
        assertThat(Files.readString(CONFIG)).isEqualTo(before);
        assertThat(Files.exists(ORIGINAL)).isFalse();
    }

    @Test
    void rejectsAFieldThatDoesNotBelong() throws Exception {
        HttpResponse<String> response = put("/policies/default/guards/0", "{\"type\":\"request-size\",\"maxByte\":10}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\":\"invalid_request\"");
        assertThat(Files.readString(CONFIG)).isEqualTo(SampleConfig.TEXT);
    }

    @Test
    void allowsAFeatureForDataClasses() throws Exception {
        HttpResponse<String> response =
                put("/policies/default/features/remote-images", "{\"dataClasses\":[\"internal\",\"confidential\"]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"changed\":true");
        assertThat(view()).contains("\"features\":{\"remote-images\":[\"internal\",\"confidential\"]}");
    }

    @Test
    void redactsWhatADetectorFinds() throws Exception {
        HttpResponse<String> response =
                put("/policies/default/redact/phone", "{\"dataClasses\":[\"internal\",\"confidential\"]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(view()).contains("\"redact\":{\"email\":[\"internal\",\"confidential\"],\"phone\":");
    }

    @Test
    void refusesWhatADetectorFinds() throws Exception {
        HttpResponse<String> response =
                put("/policies/default/refuse/card", "{\"dataClasses\":[\"public\",\"internal\",\"confidential\"]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(Files.readString(CONFIG)).contains("card:");
    }

    @Test
    void doesNotFindAnUnknownFeature() throws Exception {
        HttpResponse<String> response = put("/policies/default/features/nope", "{\"dataClasses\":[]}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("feature must be one of remote-images");
    }

    @Test
    void aDryRunOfARedactionAStricterClassCouldAvoidIsRefusedInTheReadersWords() throws Exception {
        String before = Files.readString(CONFIG);

        HttpResponse<String> response =
                put("/policies/default/redact/email?dryRun=true", "{\"dataClasses\":[\"internal\"]}");

        assertThat(response.statusCode()).isEqualTo(422);
        assertThat(response.body())
                .contains("\"code\":\"invalid_config\"")
                .contains(
                        "lists internal but not confidential, so tenants.app could avoid it by asking for confidential");
        assertThat(Files.readString(CONFIG)).isEqualTo(before);
    }

    @Test
    void addsAPolicyMovesATenantToItAndRemovesItAgain() throws Exception {
        HttpResponse<String> added = post("/policies", "{\"name\":\"strict\",\"from\":\"default\"}");

        assertThat(added.statusCode()).isEqualTo(200);
        assertThat(added.body()).contains("\"changed\":true");
        assertThat(view()).contains("\"name\":\"strict\"");
        assertThat(put("/tenants/app/policy", "{\"policy\":\"strict\"}").statusCode())
                .isEqualTo(200);

        HttpResponse<String> inUse = edit("DELETE", "/policies/strict", "");

        assertThat(inUse.statusCode()).isEqualTo(409);
        assertThat(inUse.body()).contains("\"code\":\"in_use\"").contains("is used by tenants app");
        assertThat(put("/tenants/app/policy", "{\"policy\":\"default\"}").statusCode())
                .isEqualTo(200);

        HttpResponse<String> removed = edit("DELETE", "/policies/strict", "");

        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(view()).doesNotContain("\"name\":\"strict\"");
    }

    @Test
    void addsAnEmptyPolicy() throws Exception {
        HttpResponse<String> response = post("/policies", "{\"name\":\"bare\",\"from\":null}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(view()).contains("\"name\":\"bare\",\"guards\":[]");
    }

    @Test
    void doesNotAddAPolicyWhoseNameIsTakenOrCopyOneThatIsNotThere() throws Exception {
        HttpResponse<String> taken = post("/policies", "{\"name\":\"loose\",\"from\":null}");
        HttpResponse<String> missing = post("/policies", "{\"name\":\"strict\",\"from\":\"nope\"}");

        assertThat(taken.statusCode()).isEqualTo(409);
        assertThat(taken.body()).contains("\"code\":\"already_exists\"");
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat(missing.body()).contains("No policy named 'nope'");
    }

    @Test
    void doesNotRemoveDefaultWhileTenantsHaveNoPolicyOfTheirOwn() throws Exception {
        HttpResponse<String> response = edit("DELETE", "/policies/default", "");

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(response.body()).contains("is used by tenants app, paid");
        assertThat(Files.readString(CONFIG)).isEqualTo(SampleConfig.TEXT);
    }

    @Test
    void asksForTheConfigVersion() throws Exception {
        HttpResponse<String> response =
                admin("PUT", "/admin/v1/policies/default/guards/0", "{\"type\":\"request-size\",\"maxBytes\":10}", "");

        assertThat(response.statusCode()).isEqualTo(428);
    }
}
