package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(properties = "fennas.admin.port=" + AdminApiSpecTest.ADMIN_PORT)
@AutoConfigureMockMvc
class AdminApiSpecTest {

    static final int ADMIN_PORT = 18_081;
    private static final Path PUBLISHED_SPEC = Path.of("..", "docs", "api", "admin-openapi.json");

    @Autowired
    private MockMvc mvc;

    @Test
    void publishedContractMatchesTheCode() throws Exception {
        String generated = mvc.perform(
                        get("/v3/api-docs/" + AdminApiDocsConfiguration.GROUP).with(request -> {
                            request.setLocalPort(ADMIN_PORT);
                            return request;
                        }))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8)
                .strip()
                .replace("\r\n", "\n");

        assertSealContracts(JsonMapper.builder()
                .build()
                .readTree(generated)
                .path("components")
                .path("schemas"));

        if (Boolean.getBoolean("fennas.updateApiSpec")) {
            Files.writeString(PUBLISHED_SPEC, generated + "\n");
        }

        assertThat(Files.readString(PUBLISHED_SPEC).strip().replace("\r\n", "\n"))
                .as("docs/api/admin-openapi.json is out of date; rerun with -Dfennas.updateApiSpec=true")
                .isEqualTo(generated);
    }

    private static void assertSealContracts(JsonNode schemas) {
        JsonNode oldSeal = schemas.path("SealView").path("properties");
        assertThat(oldSeal.has("key")).isTrue();
        assertThat(oldSeal.has("hmacKey")).isTrue();
        assertThat(oldSeal.has("signature")).isFalse();

        JsonNode adjustment = schemas.path("ReceiptAdjustmentView").path("properties");
        assertThat(adjustment.has("seal_state")).isTrue();
        assertThat(adjustment.path("seal").path("$ref").asString()).isEqualTo("#/components/schemas/ReceiptSealView");
        JsonNode receiptSeal = schemas.path("ReceiptSealView").path("properties");
        assertThat(receiptSeal.has("key_id")).isTrue();
        assertThat(receiptSeal.has("hmac_key_id")).isTrue();
        assertThat(receiptSeal.has("signature")).isTrue();
    }
}
