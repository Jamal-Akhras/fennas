package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.audit.AuditRecord;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.audit.Redactions;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.policy.GuardStep;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class RedactionTest extends GatewayTestSupport {

    private static final String JANE = "jane@example.com";
    private static final String CARD = "4111 1111 1111 1111";
    private static final String SECRET = "sk-proj-" + "a1B2".repeat(12);

    private HttpResponse<String> chat(String content, String... extra) throws Exception {
        String body = "{\"model\":\"qwen3\"," + String.join("", extra) + "\"messages\":[{\"role\":\"user\",\"content\":"
                + "\"" + content + "\"}]}";
        return chat(CLERK_KEY, body);
    }

    private static String sent() {
        return PROVIDER.received().getFirst().body();
    }

    @Test
    void sendsPlaceholdersAndRestoresTheAnswer() throws Exception {
        PROVIDER.respond(
                200,
                "{\"id\":\"c\",\"model\":\"qwen3:32b\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                        + "\"content\":\"Writing to [EMAIL_1] about [CARD_1].\",\"tool_calls\":[{\"id\":\"t\","
                        + "\"type\":\"function\",\"function\":{\"name\":\"send\",\"arguments\":"
                        + "\"{\\\"to\\\":\\\"[EMAIL_1]\\\"}\"}}]}}],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":5}}");

        HttpResponse<String> response = chat("Email " + JANE + " about card " + CARD + ", from " + JANE);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent())
                .contains("Email [EMAIL_1] about card [CARD_1], from [EMAIL_1]")
                .doesNotContain(JANE)
                .doesNotContain(CARD);
        assertThat(response.body())
                .contains("Writing to jane@example.com about 4111 1111 1111 1111.")
                .contains("{\\\"to\\\":\\\"jane@example.com\\\"}")
                .contains("\"model\":\"qwen3\"");

        List<AuditRecord> records = auditRecordsOf(response);
        Intent intent = intentOf(response);
        assertThat(intent.redactions())
                .isEqualTo(new Redactions(
                        Map.of("email", 1, "card", 1), SIGNING_KEYS.hmac(sent().getBytes(StandardCharsets.UTF_8))));
        assertThat(intent.requestHmac())
                .isNotEqualTo(Objects.requireNonNull(intent.redactions()).sentHmac());
        assertThat(intent.steps().getLast().guard()).isEqualTo(Gateway.PERSONAL_DATA_STEP);
        assertThat(intent.steps().getLast().decision()).isEqualTo(Decision.ALLOW);
        assertThat(records.get(1)).isInstanceOf(Outcome.class);
    }

    @Test
    void refusesASecretWithoutCallingTheProviderOrRepeatingIt() throws Exception {
        HttpResponse<String> response = chat("Use key " + SECRET + " for " + JANE);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body())
                .contains("\"code\":\"policy_denied\"")
                .contains("This request contains a secret such as an API key or private key, which this policy"
                        + " refuses for data class 'internal'")
                .doesNotContain(SECRET);
        assertThat(PROVIDER.received()).isEmpty();
        Intent intent = intentOf(response);
        assertThat(intent.allowed()).isFalse();
        assertThat(intent.redactions()).isNull();
        GuardStep step = intent.steps().getLast();
        assertThat(step.guard()).isEqualTo(Gateway.PERSONAL_DATA_STEP);
        assertThat(step.decision()).isEqualTo(intent.decision());
    }

    private static final String SECRET_MESSAGE = "This request contains a secret such as an API key or private key,"
            + " which this policy refuses for data class 'internal'";

    private HttpResponse<String> chatWith(String fields, String content) throws Exception {
        return chat(
                CLERK_KEY,
                "{\"model\":\"qwen3\"," + fields + "\"messages\":[{\"role\":\"user\",\"content\":\"" + content
                        + "\"}]}");
    }

    @Test
    void refusesAnEmailInAMessagesNameAndNamesTheField() throws Exception {
        HttpResponse<String> response = chat(
                CLERK_KEY,
                "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"name\":\"" + JANE
                        + "\",\"content\":\"hi\"}]}");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body())
                .contains("\"code\":\"policy_denied\"")
                .contains("This request contains an email address in a field, where Fennas cannot replace"
                        + " it, so this policy refuses it for data class 'internal'")
                .doesNotContain(JANE);
        assertThat(PROVIDER.received()).isEmpty();
        Intent intent = intentOf(response);
        assertThat(intent.allowed()).isFalse();
        assertThat(intent.redactions()).isNull();
        GuardStep step = intent.steps().getLast();
        assertThat(step.guard()).isEqualTo(Gateway.PERSONAL_DATA_STEP);
        assertThat(step.decision()).isEqualTo(intent.decision());
    }

    @Test
    void sendsAnEmailInUserAsAPlaceholder() throws Exception {
        PROVIDER.respond(200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");

        HttpResponse<String> response = chatWith("\"user\":\"" + JANE + "\",", "hi");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("\"user\":\"[EMAIL_1]\"").doesNotContain(JANE);
        assertThat(Objects.requireNonNull(intentOf(response).redactions()).values())
                .isEqualTo(Map.of("email", 1));
    }

    @Test
    void sendsAnEmailInAnthropicMetadataAsAPlaceholder() throws Exception {
        PROVIDER.respond(
                200,
                "{\"id\":\"m\",\"model\":\"claude-sonnet-4-5\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"}],"
                        + "\"usage\":{\"input_tokens\":3,\"output_tokens\":3}}");

        HttpResponse<String> response = messages(
                CLERK_KEY,
                "{\"model\":\"claude-sonnet\",\"max_tokens\":64,\"metadata\":{\"user_id\":\"" + JANE + "\"},"
                        + "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("\"user_id\":\"[EMAIL_1]\"").doesNotContain(JANE);
        assertThat(Objects.requireNonNull(intentOf(response).redactions()).values())
                .isEqualTo(Map.of("email", 1));
    }

    @Test
    void refusesASecretInTheUserFieldLikeASecretInAMessage() throws Exception {
        HttpResponse<String> response = chatWith("\"user\":\"" + SECRET + "\",", "hi");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains(SECRET_MESSAGE).doesNotContain(SECRET);
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void refusesASecretInAFieldItCannotRewrite() throws Exception {
        HttpResponse<String> response = chatWith("\"top_k\":\"" + SECRET + "\",", "hi");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body())
                .contains("a secret such as an API key or private key")
                .contains("in a field, where Fennas cannot replace it")
                .doesNotContain(SECRET);
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void refusesADetectedValueInAProvidersExtraField() throws Exception {
        HttpResponse<String> response = chatWith("\"top_k\":\"" + JANE + "\",", "hi");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("an email address in a field, where Fennas cannot replace it");
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void refusesAKeyInToolArgumentsWithoutEchoingItsPath() throws Exception {
        HttpResponse<String> response = chat(
                CLERK_KEY,
                "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"assistant\",\"content\":null,\"tool_calls\":"
                        + "[{\"id\":\"t\",\"type\":\"function\",\"function\":{\"name\":\"send\",\"arguments\":"
                        + "\"{\\\"" + JANE + "\\\":1}\"}}]}]}");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("in an object key").doesNotContain(JANE);
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void prefersTheRefusalOfTextOverAFixedMatch() throws Exception {
        HttpResponse<String> response = chatWith("\"top_k\":\"" + JANE + "\",", "Use key " + SECRET);

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains(SECRET_MESSAGE).doesNotContain(SECRET);
    }

    @Test
    void omitsALongPathFromTheRefusal() throws Exception {
        String key = "k".repeat(60);
        String nested = "{\"" + key + "\":{\"" + key + "\":{\"" + key + "\":{\"" + key + "\":\"" + JANE + "\"}}}}";

        HttpResponse<String> response = chatWith("\"top_k\":" + nested + ",", "hi");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).hasSizeLessThan(400).contains("in a field").doesNotContain(key, JANE);
    }

    @Test
    void redactsAToolDescriptionAndAStopSequenceAndRestoresTheAnswer() throws Exception {
        PROVIDER.respond(
                200,
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"Mail [EMAIL_1]\"}}],"
                        + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":5}}");

        HttpResponse<String> response = chatWith(
                "\"stop\":[\"" + JANE + "\"],\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"send\","
                        + "\"description\":\"e.g. " + JANE + "\",\"parameters\":{\"type\":\"object\"}}}],",
                "hi");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("\"description\":\"e.g. [EMAIL_1]\"").contains("\"stop\":[\"[EMAIL_1]\"]");
        assertThat(sent()).doesNotContain(JANE);
        assertThat(response.body()).contains("Mail jane@example.com");
        assertThat(Objects.requireNonNull(intentOf(response).redactions()).values())
                .isEqualTo(Map.of("email", 1));
    }

    @Test
    void redactsAnEmailSplitAcrossTwoTextBlocks() throws Exception {
        PROVIDER.respond(
                200,
                "{\"id\":\"m\",\"model\":\"claude-sonnet-4-5\",\"content\":[{\"type\":\"text\",\"text\":\"Hi [EMAIL_1]\"}],"
                        + "\"usage\":{\"input_tokens\":3,\"output_tokens\":3}}");

        HttpResponse<String> response = messages(
                CLERK_KEY,
                "{\"model\":\"claude-sonnet\",\"max_tokens\":64,\"messages\":[{\"role\":\"user\",\"content\":"
                        + "[{\"type\":\"text\",\"text\":\"Write to jane@exa\"},"
                        + "{\"type\":\"text\",\"text\":\"mple.com today\"}]}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("\"text\":\"Write to [EMAIL_1]\"").contains("\"text\":\" today\"");
        assertThat(sent()).doesNotContain("jane@exa");
        assertThat(response.body()).contains("Hi jane@example.com");
    }

    @Test
    void restoresCitedTextInAnAnthropicAnswer() throws Exception {
        PROVIDER.respond(
                200,
                "{\"id\":\"m\",\"model\":\"claude-sonnet-4-5\",\"content\":[{\"type\":\"text\",\"text\":\"Yes\","
                        + "\"citations\":[{\"type\":\"char_location\",\"cited_text\":\"[EMAIL_1]\",\"document_index\":0,"
                        + "\"start_char_index\":0,\"end_char_index\":9}]}],"
                        + "\"usage\":{\"input_tokens\":3,\"output_tokens\":3}}");

        HttpResponse<String> response = messages(
                CLERK_KEY,
                "{\"model\":\"claude-sonnet\",\"max_tokens\":64,\"messages\":[{\"role\":\"user\",\"content\":"
                        + "[{\"type\":\"document\",\"source\":{\"type\":\"text\",\"media_type\":\"text/plain\","
                        + "\"data\":\"" + JANE + "\"},\"citations\":{\"enabled\":true}},"
                        + "{\"type\":\"text\",\"text\":\"Who?\"}]}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("[EMAIL_1]").doesNotContain(JANE);
        assertThat(response.body()).contains("\"cited_text\":\"jane@example.com\"");
    }

    @Test
    void sendsAnOrdinaryRequestWithToolsAndAUserAsBefore() throws Exception {
        PROVIDER.respond(200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");

        HttpResponse<String> response = chatWith(
                "\"user\":\"u-1234\",\"tool_choice\":\"auto\",\"tools\":[{\"type\":\"function\",\"function\":"
                        + "{\"name\":\"send\",\"parameters\":{\"type\":\"object\"}}}],",
                "Mail " + JANE);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent())
                .contains("\"user\":\"u-1234\"")
                .contains("\"tool_choice\":\"auto\"")
                .contains("\"name\":\"send\"")
                .contains("Mail [EMAIL_1]");
    }

    @Test
    void refusesASecretInADryRunToo() throws Exception {
        HttpResponse<String> response = chat(
                CLERK_KEY,
                "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":\"" + SECRET + "\"}]}",
                Gateway.DRY_RUN_HEADER,
                "true");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void recordsADryRunWithItsRedactions() throws Exception {
        HttpResponse<String> response = chat(
                CLERK_KEY,
                "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":\"" + JANE + "\"}]}",
                Gateway.DRY_RUN_HEADER,
                "true");

        assertThat(response.statusCode()).isEqualTo(200);
        Intent intent = intentOf(response);
        assertThat(Objects.requireNonNull(intent.redactions()).values()).isEqualTo(Map.of("email", 1));
    }

    @Test
    void recordsTheScanEvenWhenItFindsNothing() throws Exception {
        PROVIDER.respond(200, "{\"choices\":[{\"message\":{\"content\":\"[EMAIL_1]\"}}]}");

        HttpResponse<String> response = chat("Nothing personal");

        assertThat(response.body()).contains("\"content\":\"[EMAIL_1]\"");
        Intent intent = intentOf(response);
        assertThat(intent.redactions()).isNull();
        assertThat(intent.steps().getLast().guard()).isEqualTo(Gateway.PERSONAL_DATA_STEP);
    }

    @Test
    void leavesRequestsAloneForTenantsWhosePolicyDoesNotRedact() throws Exception {
        PROVIDER.respond(200, "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}");

        HttpResponse<String> response = chat(
                KEY,
                "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":\"" + JANE + " " + SECRET + "\"}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains(JANE).contains(SECRET);
        Intent intent = intentOf(response);
        assertThat(intent.redactions()).isNull();
        assertThat(intent.steps()).extracting(GuardStep::guard).doesNotContain(Gateway.PERSONAL_DATA_STEP);
    }

    @Test
    void restoresPlaceholdersInAProvidersErrorMessage() throws Exception {
        PROVIDER.respond(400, "{\"error\":{\"message\":\"Cannot email [EMAIL_1]\"}}");

        HttpResponse<String> response = chat(JANE);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("Cannot email jane@example.com");
    }

    @Test
    void restoresAStreamedAnswerSplitAcrossEvents() throws Exception {
        PROVIDER.respond(200, """
                data: {"id":"c","model":"qwen3:32b","choices":[{"index":0,"delta":{"content":"Hi [EMA"}}]}

                data: {"id":"c","model":"qwen3:32b","choices":[{"index":0,"delta":{"content":"IL_1], card [CA"}}]}

                data: {"id":"c","model":"qwen3:32b","choices":[{"index":0,"delta":{"content":"RD_1] ["},"finish_reason":"stop"}]}

                data: {"id":"c","model":"qwen3:32b","choices":[],"usage":{"prompt_tokens":3,"completion_tokens":3}}

                data: [DONE]

                """);

        HttpResponse<String> response = chat(JANE + " " + CARD, "\"stream\":true,");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("[EMAIL_1] [CARD_1]");
        assertThat(response.body()).isEqualTo("""
                data: {"id":"c","model":"qwen3","choices":[{"index":0,"delta":{"content":"Hi "}}]}

                data: {"id":"c","model":"qwen3","choices":[{"index":0,"delta":{"content":"jane@example.com, card "}}]}

                data: {"id":"c","model":"qwen3","choices":[{"index":0,"delta":{"content":"4111 1111 1111 1111 ["},"finish_reason":"stop"}]}

                data: [DONE]

                : fennas-cost 0 USD

                """);
    }

    @Test
    void restoresAnAnthropicStreamAndLeavesThinkingAsTheModelWroteIt() throws Exception {
        PROVIDER.respond(200, """
                event: message_start
                data: {"type":"message_start","message":{"model":"claude-sonnet-4-5","usage":{"input_tokens":5,"output_tokens":1}}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"[EMAIL_1]"}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"To [EMAIL"}}

                event: content_block_stop
                data: {"type":"content_block_stop","index":1}

                event: message_delta
                data: {"type":"message_delta","usage":{"output_tokens":3}}

                """);

        HttpResponse<String> response = messages(
                CLERK_KEY,
                "{\"model\":\"claude-sonnet\",\"max_tokens\":64,\"stream\":true,\"messages\":[{\"role\":\"user\","
                        + "\"content\":[{\"type\":\"text\",\"text\":\"" + JANE + "\"}]}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("\"text\":\"[EMAIL_1]\"");
        assertThat(response.body())
                .contains("\"thinking\":\"[EMAIL_1]\"")
                .contains("\"text\":\"To \"")
                .contains("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":1,"
                        + "\"delta\":{\"type\":\"text_delta\",\"text\":\"[EMAIL\"}}\n\nevent: content_block_stop");
    }

    @Test
    void restoresAWholeAnthropicAnswer() throws Exception {
        PROVIDER.respond(
                200,
                "{\"id\":\"m\",\"model\":\"claude-sonnet-4-5\",\"content\":[{\"type\":\"thinking\",\"thinking\":"
                        + "\"[EMAIL_1]\",\"signature\":\"c2ln\"},{\"type\":\"text\",\"text\":\"Hi [EMAIL_1]\"},"
                        + "{\"type\":\"tool_use\",\"id\":\"t\",\"name\":\"send\",\"input\":{\"to\":\"[EMAIL_1]\"}}],"
                        + "\"usage\":{\"input_tokens\":3,\"output_tokens\":3}}");

        HttpResponse<String> response = messages(
                CLERK_KEY,
                "{\"model\":\"claude-sonnet\",\"max_tokens\":64,\"system\":\"Clerk for " + JANE + "\","
                        + "\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sent()).contains("\"system\":\"Clerk for [EMAIL_1]\"");
        assertThat(response.body())
                .contains("\"thinking\":\"[EMAIL_1]\"")
                .contains("\"text\":\"Hi jane@example.com\"")
                .contains("\"input\":{\"to\":\"jane@example.com\"}");
    }

    @Test
    void redactsAndRestoresWhatTheConfigsOwnDetectorsFind() throws Exception {
        PROVIDER.respond(
                200,
                "{\"choices\":[{\"message\":{\"content\":\"Refund [CUSTOMER_ID_1] to account"
                        + " [ACCOUNT_NUMBER_1]\"}}]}");

        HttpResponse<String> response = chat("Customer CUST-004211 wants a refund to account 12345678");

        assertThat(sent()).contains("Customer [CUSTOMER_ID_1] wants a refund to account [ACCOUNT_NUMBER_1]");
        assertThat(response.body()).contains("Refund CUST-004211 to account 12345678");
        Intent intent = intentOf(response);
        assertThat(Objects.requireNonNull(intent.redactions()).values())
                .isEqualTo(Map.of("account-number", 1, "customer-id", 1));
    }

    @Test
    void refusesATermTheConfigNames() throws Exception {
        HttpResponse<String> response = chat("When does project falcon launch?");

        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body())
                .contains("This request contains a value matching the 'codenames' detector, which this policy refuses"
                        + " for data class 'internal'")
                .doesNotContain("falcon");
        assertThat(PROVIDER.received()).isEmpty();
    }

    @Test
    void refusesARequestWhoseScanRunsOutOfTime() throws Exception {
        HttpResponse<String> response = chat(
                HASTY_KEY,
                "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":\"" + "a".repeat(40) + "!\"}]}");

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body())
                .contains("\"code\":\"redaction_timeout\"")
                .contains("the shared deadline expired while checking the 'backtracking' detector, so it was not sent");
        assertThat(PROVIDER.received()).isEmpty();
        Intent intent = intentOf(response);
        assertThat(intent.allowed()).isFalse();
        assertThat(intent.steps().getLast().guard()).isEqualTo(Gateway.PERSONAL_DATA_STEP);
    }
}
