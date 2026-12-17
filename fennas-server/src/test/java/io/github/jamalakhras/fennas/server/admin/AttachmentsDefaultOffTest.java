package io.github.jamalakhras.fennas.server.admin;

import static io.github.jamalakhras.fennas.server.admin.AttachmentHttpFixtures.image;
import static io.github.jamalakhras.fennas.server.admin.AttachmentHttpFixtures.imageBody;
import static io.github.jamalakhras.fennas.server.admin.AttachmentHttpFixtures.pdf;
import static io.github.jamalakhras.fennas.server.admin.AttachmentHttpFixtures.pdfBody;
import static io.github.jamalakhras.fennas.server.admin.AttachmentHttpFixtures.sendBody;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import java.nio.file.Path;
import java.security.SecureRandom;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
class AttachmentsDefaultOffTest {

    private static final FakeProvider PROVIDER = new FakeProvider();
    private static final ApiKey KEY = ApiKey.generate(new SecureRandom());
    private static final ApiKey SHOTS_KEY = ApiKey.generate(new SecureRandom());
    private static final Path CONFIG = AttachmentHttpFixtures.writeConfig(PROVIDER, KEY, SHOTS_KEY);

    @LocalServerPort
    private int gatewayPort;

    @DynamicPropertySource
    static void server(DynamicPropertyRegistry registry) {
        AttachmentHttpFixtures.server(registry, CONFIG);
        // This path cannot hold trained data: CONFIG is a file. It would fail if OCR were opened.
        registry.add(
                "fennas.attachments.language-data",
                () -> CONFIG.resolve("unused-language-data").toString());
    }

    @AfterAll
    static void stopProvider() {
        PROVIDER.close();
    }

    @Test
    void refusesAttachmentsThatRequireInspectionButForwardsText() throws Exception {
        PROVIDER.reset();
        PROVIDER.respond(200, "{\"id\":\"c\",\"choices\":[],\"usage\":{\"prompt_tokens\":7,\"completion_tokens\":3}}");

        String image = image("Weekly report is ready");
        var imageResponse = sendBody(gatewayPort, imageBody(image), SHOTS_KEY);
        assertThat(imageResponse.statusCode()).isEqualTo(403);
        assertThat(imageResponse.body())
                .contains("policy_denied", "cannot read the image", "messages[0].content[1]")
                .doesNotContain(image);

        String pdf = pdf();
        var pdfResponse = sendBody(gatewayPort, pdfBody(pdf), SHOTS_KEY);
        assertThat(pdfResponse.statusCode()).isEqualTo(403);
        assertThat(pdfResponse.body())
                .contains("policy_denied", "cannot read the PDF", "messages[0].content[0]")
                .doesNotContain(pdf);
        assertThat(PROVIDER.received()).isEmpty();

        var textResponse = sendBody(gatewayPort, """
                {"model":"qwen3","messages":[{"role":"user","content":"Weekly report is ready"}]}
                """, SHOTS_KEY);
        assertThat(textResponse.statusCode()).isEqualTo(200);
        assertThat(PROVIDER.received()).hasSize(1);
        assertThat(PROVIDER.received().getFirst().body()).contains("Weekly report is ready");
    }
}
