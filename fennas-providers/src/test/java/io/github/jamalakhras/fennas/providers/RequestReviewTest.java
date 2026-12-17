package io.github.jamalakhras.fennas.providers;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.policy.Feature;
import io.github.jamalakhras.fennas.core.policy.RequestFeatures;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RequestReviewTest {

    private static RequestFeatures openAi(String fields) {
        return review(WireFormat.OPENAI, "{\"model\":\"m\"," + fields + "}", null);
    }

    private static RequestFeatures openAiContent(String part) {
        return openAi("\"messages\":[{\"role\":\"user\",\"content\":[" + part + "]}]");
    }

    private static RequestFeatures anthropic(String fields, @Nullable String betas) {
        return review(WireFormat.ANTHROPIC, "{\"model\":\"m\",\"max_tokens\":5," + fields + "}", betas);
    }

    private static RequestFeatures anthropicContent(String block) {
        return anthropic("\"messages\":[{\"role\":\"user\",\"content\":[" + block + "]}]", null);
    }

    private static RequestFeatures review(WireFormat format, String json, @Nullable String betas) {
        return ChatRequest.parse(json.getBytes(StandardCharsets.UTF_8)).review(format, betas, List.of());
    }

    @Test
    void acceptsEveryReviewedOpenAiField() {
        RequestFeatures features = openAi("""
                "messages":[{"role":"system","content":"Be brief"},{"role":"user","content":[{"type":"text","text":"Hi"}]},
                  {"role":"assistant","content":[{"type":"refusal","refusal":"No"}]}],
                "max_tokens":5,"max_completion_tokens":5,"n":2,"temperature":0.2,"top_p":0.9,"stop":["x"],"seed":1,
                "presence_penalty":0,"frequency_penalty":0,"logit_bias":{},"logprobs":true,"top_logprobs":2,
                "tools":[{"type":"function","function":{"name":"f"}},{"type":"custom","custom":{"name":"g"}}],
                "tool_choice":"auto","parallel_tool_calls":false,"response_format":{"type":"json_object"},
                "reasoning_effort":"low","verbosity":"low","user":"u","safety_identifier":"s","prompt_cache_key":"k",
                "store":false,"stream":false""");

        assertThat(features).isEqualTo(named("f", "g"));
    }

    private static RequestFeatures named(String... tools) {
        return new RequestFeatures(List.of(), List.of(), Set.of(), List.of(tools));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"text\",\"text\":\"Hi\"}", "1", "true"})
    void refusesOpenAiContentThatIsNotTextOrAList(String content) {
        assertThat(openAi("\"messages\":[{\"role\":\"user\",\"content\":" + content + "}]")
                        .refused())
                .containsExactly("Message content that is not text or a list is not allowed");
    }

    @Test
    void allowsMissingAndNullContent() {
        RequestFeatures features = openAi("\"messages\":[{\"role\":\"assistant\",\"content\":null,"
                + "\"tool_calls\":[]},{\"role\":\"user\"},{\"role\":\"user\",\"content\":\"Hi\"}]");

        assertThat(features).isEqualTo(RequestFeatures.NONE);
    }

    @Test
    void refusesAnthropicContentSystemPromptsAndToolResultsThatAreNotTextOrAList() {
        assertThat(anthropic("\"messages\":[{\"role\":\"user\",\"content\":{\"type\":\"text\"}}]", null)
                        .refused())
                .containsExactly("Message content that is not text or a list is not allowed");
        assertThat(anthropic("\"system\":{\"type\":\"text\",\"text\":\"Hi\"}", null)
                        .refused())
                .containsExactly("A system prompt that is not text or a list is not allowed");
        assertThat(anthropicContent("{\"type\":\"tool_result\",\"content\":7}").refused())
                .containsExactly("Tool result content that is not text or a list is not allowed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "content"})
    void refusesAnImageWithATextOrContentSource(String type) {
        assertThat(anthropicContent("{\"type\":\"image\",\"source\":{\"type\":\"" + type + "\"}}")
                        .refused())
                .containsExactly("The image source type '" + type + "' is not allowed");
    }

    @Test
    void omitsAnOverLongContentTypeFromTheRefusal() {
        String type = "t".repeat(3_000_000);

        assertThat(openAiContent("{\"type\":\"" + type + "\"}").refused())
                .containsExactly("A content block has a type that is not allowed");
    }

    @Test
    void omitsAnOverLongFieldNameAndBetaFromTheRefusals() {
        String name = "f".repeat(40_000);

        assertThat(openAi("\"" + name + "\":1").unreviewed())
                .singleElement()
                .isEqualTo("The request contains a top-level field Fennas has not reviewed");
        assertThat(anthropic("\"messages\":[]", "mcp-client-" + name).refused())
                .singleElement()
                .asString()
                .hasSizeLessThan(200);
    }

    @Test
    void collectsTheNamesOfOpenAiTools() {
        RequestFeatures features = openAi("""
                "tools":[{"type":"function","function":{"name":"get_weather"}},
                  {"type":"custom","custom":{"name":"run_command"}},{"type":"function","function":{}}],
                "functions":[{"name":"old_style"},{"description":"nameless"}]""");

        assertThat(features.tools()).containsExactly("get_weather", "run_command", "old_style");
        assertThat(features.unreviewed()).hasSize(1);
    }

    @Test
    void collectsTheNamesOfAnthropicToolsAndOfThoseAddedMidConversation() {
        RequestFeatures features = anthropic("""
                "messages":[{"role":"system","content":[{"type":"tool_addition","tool":{"type":"tool_definition",
                  "definition":{"name":"Late","input_schema":{}}}}]}],
                "tools":[{"name":"Read","input_schema":{}},{"type":"bash_20250124"}]""", null);

        assertThat(features.tools()).containsExactly("Late", "Read");
    }

    @Test
    void acceptsEveryReviewedAnthropicField() {
        RequestFeatures features = anthropic("""
                "system":[{"type":"text","text":"Be brief","cache_control":{"type":"ephemeral"}}],
                "messages":[{"role":"user","content":"Hi"},{"role":"assistant","content":[{"type":"thinking"},
                  {"type":"redacted_thinking"},{"type":"tool_use","name":"emit"}]}],
                "temperature":0.2,"top_p":0.9,"top_k":5,"stop_sequences":["x"],"tool_choice":{"type":"auto"},
                "thinking":{"type":"enabled","budget_tokens":1024},"metadata":{"user_id":"u"},"stream":false,
                "tools":[{"name":"emit","input_schema":{}},{"type":"custom","name":"c"},{"type":"bash_20250124"},
                  {"type":"text_editor_20250728"},{"type":"computer_20250124"},{"type":"memory_20250818"}]""", null);

        assertThat(features).isEqualTo(named("emit", "c"));
    }

    @Test
    void acceptsWhatClaudeCodeSends() {
        RequestFeatures features = anthropic(
                """
                "system":[{"type":"text","text":"Be brief","cache_control":{"type":"ephemeral","ttl":"1h"}}],
                "messages":[{"role":"user","content":"Hi"},{"role":"system","content":[
                  {"type":"tool_addition","tool":{"type":"tool_definition","definition":{"name":"Late",
                    "input_schema":{}}}},{"type":"tool_removal","name":"Early"}]}],
                "tools":[{"name":"Read","input_schema":{},"defer_loading":true}],
                "thinking":{"type":"adaptive","display":"summarized"},
                "context_management":{"edits":[{"type":"clear_thinking_20251015","keep":"all"}]},
                "output_config":{"effort":"high","format":{"type":"json_schema","schema":{}}},
                "safeguards":[{"type":"dangerous_tool_use","classifier_context":{"v":1}}]""",
                "advanced-tool-use-2025-11-20,advisor-tool-2026-03-01,afk-mode-2026-01-31,claude-code-20250219,"
                        + "context-management-2025-06-27,dangerous-tool-use-2026-09-03,effort-2025-11-24,"
                        + "extended-cache-ttl-2025-04-11,fallback-credit-2026-06-01,inline-tools-2026-09-15,"
                        + "interleaved-thinking-2025-05-14,mid-conversation-tool-changes-2026-07-01,"
                        + "per-turn-control-2026-07-01,redact-thinking-2026-02-12,structured-outputs-2025-12-15,"
                        + "thinking-display-updates-2026-08-18,thinking-token-count-2026-05-13");

        assertThat(features).isEqualTo(named("Late", "Read"));
    }

    @Test
    void checksToolsAddedMidConversation() {
        String addition = "{\"type\":\"tool_addition\",\"tool\":{\"type\":\"tool_definition\","
                + "\"definition\":{\"type\":\"code_execution_20250825\",\"name\":\"run\"}}}";

        assertThat(anthropicContent(addition).refused())
                .containsExactly(
                        "A tool has a type that is not allowed: provider-run tools must be explicitly supported by Fennas");
        assertThat(anthropicContent(addition.replace("code_execution_20250825", "web_search_20250305"))
                        .used())
                .containsExactly(Feature.WEB_SEARCH);
        assertThat(anthropicContent(addition.replace("code_execution_20250825", "web_search_20250305"))
                        .refused())
                .containsExactly("Inline web search tools cannot be capped or reserved; declare them in tools instead");
    }

    @Test
    void acceptsTheProvidersExtraFields() {
        RequestFeatures features = ChatRequest.parse(
                        "{\"model\":\"m\",\"top_k\":5,\"min_p\":0.1}".getBytes(StandardCharsets.UTF_8))
                .review(WireFormat.OPENAI, null, List.of("top_k"));

        assertThat(features.unreviewed())
                .containsExactly("The request contains a top-level field Fennas has not reviewed");
    }

    @Test
    void marksUnknownFieldsAsUnreviewed() {
        assertThat(openAi("\"prediction\":{}").unreviewed())
                .containsExactly("The request contains a top-level field Fennas has not reviewed");
        assertThat(anthropic("\"inference_geo\":\"us\"", null).unreviewed())
                .containsExactly("The request contains a top-level field Fennas has not reviewed");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "mcp_servers        | it makes the provider connect to other servers",
                "container          | it runs code in a provider sandbox",
                "web_search_options | it sends searches to a search engine",
                "metadata           | it keeps the conversation at the provider",
                "service_tier       | it changes the price Fennas budgets for",
                "modalities         | audio is priced differently from text",
                "audio              | audio is priced differently from text"
            })
    void refusesFieldsThatSendDataElsewhereOrChangeThePrice(String field, String reason) {
        assertThat(openAi("\"" + field + "\":{}").refused())
                .containsExactly("The field '" + field + "' is not allowed: " + reason);
        assertThat(openAi("\"" + field + "\":{}").unreviewed()).isEmpty();
    }

    @Test
    void refusesFastModeOnAnthropicEvenWhereUnreviewedFieldsAreAllowed() {
        assertThat(anthropic("\"speed\":\"fast\"", null).refused())
                .containsExactly("The field 'speed' is not allowed: it changes the price Fennas budgets for");
        assertThat(anthropic("\"speed\":\"fast\"", null).unreviewed()).isEmpty();
    }

    @Test
    void refusesMcpServersOnAnthropicToo() {
        assertThat(anthropic("\"mcp_servers\":[]", null).refused())
                .containsExactly(
                        "The field 'mcp_servers' is not allowed: it makes the provider connect to other servers");
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "\"false\"", "null"})
    void allowsStoreOnlyAsFalse(String value) {
        assertThat(openAi("\"store\":" + value).refused())
                .containsExactly("The field 'store' is not allowed: it keeps the conversation at the provider");
    }

    @Test
    void refusesOpenAiServerTools() {
        assertThat(openAi("\"tools\":[{\"type\":\"function\"},{\"type\":\"web_search\"},{}]")
                        .refused())
                .containsExactly(
                        "A tool has a type that is not allowed: provider-run tools must be explicitly supported by Fennas",
                        "A tool has a type that is not allowed: provider-run tools must be explicitly supported by Fennas");
    }

    @ParameterizedTest
    @ValueSource(strings = {"web_fetch_20250910", "code_execution_20250825", "tool_search_x"})
    void refusesAnthropicServerTools(String type) {
        assertThat(anthropic("\"tools\":[{\"type\":\"" + type + "\"}]", null).refused())
                .containsExactly(
                        "A tool has a type that is not allowed: provider-run tools must be explicitly supported by Fennas");
    }

    @Test
    void marksAnthropicWebSearchAsAFeature() {
        RequestFeatures features = anthropic("\"tools\":[{\"type\":\"web_search_20250305\"}]", null);

        assertThat(features.used()).containsExactly(Feature.WEB_SEARCH);
        assertThat(features.refused()).isEmpty();
        assertThat(openAi("\"tools\":[{\"type\":\"web_search_20250305\"}]").refused())
                .hasSize(1);
    }

    @Test
    void checksOpenAiContentParts() {
        assertThat(openAiContent("{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/png;base64,AA\"}}"))
                .isEqualTo(RequestFeatures.NONE);
        assertThat(openAiContent("{\"type\":\"image_url\",\"image_url\":{\"url\":\"https://x/y.png\"}}")
                        .used())
                .containsExactly(Feature.REMOTE_IMAGES);
        assertThat(openAiContent("{\"type\":\"image_url\",\"image_url\":{\"url\":\"http://x/y.png\"}}")
                        .used())
                .containsExactly(Feature.REMOTE_IMAGES);
        assertThat(openAiContent("{\"type\":\"image_url\",\"image_url\":{\"url\":\"file:///etc/passwd\"}}")
                        .refused())
                .containsExactly("Images must be inline data or an http or https URL");
        assertThat(openAiContent("{\"type\":\"file\",\"file\":{\"file_data\":\"data:application/pdf;base64,AA\"}}"))
                .isEqualTo(RequestFeatures.NONE);
        assertThat(openAiContent("{\"type\":\"file\",\"file\":{\"file_id\":\"file-1\"}}")
                        .used())
                .containsExactly(Feature.PROVIDER_FILES);
        assertThat(openAiContent("{\"type\":\"input_audio\"}").refused())
                .containsExactly("A content block has a type that is not allowed");
    }

    @Test
    void checksAnthropicContentBlocks() {
        assertThat(anthropicContent("{\"type\":\"image\",\"source\":{\"type\":\"base64\"}}"))
                .isEqualTo(RequestFeatures.NONE);
        assertThat(anthropicContent("{\"type\":\"document\",\"source\":{\"type\":\"base64\"}}"))
                .isEqualTo(RequestFeatures.NONE);
        assertThat(anthropicContent("{\"type\":\"document\",\"source\":{\"type\":\"text\"}}"))
                .isEqualTo(RequestFeatures.NONE);
        assertThat(anthropicContent("{\"type\":\"image\",\"source\":{\"type\":\"url\"}}")
                        .used())
                .containsExactly(Feature.REMOTE_IMAGES);
        assertThat(anthropicContent("{\"type\":\"document\",\"source\":{\"type\":\"url\"}}")
                        .used())
                .containsExactly(Feature.REMOTE_DOCUMENTS);
        assertThat(anthropicContent("{\"type\":\"image\",\"source\":{\"type\":\"file\"}}")
                        .used())
                .containsExactly(Feature.PROVIDER_FILES);
        assertThat(anthropicContent("{\"type\":\"image\",\"source\":{\"type\":\"s3\"}}")
                        .refused())
                .containsExactly("An image or document source has a type that is not allowed");
        assertThat(anthropicContent("{\"type\":\"container_upload\"}").refused())
                .containsExactly("A content block has a type that is not allowed");
    }

    @Test
    void looksInsideToolResultsDocumentsAndTheSystemPrompt() {
        String remoteImage = "{\"type\":\"image\",\"source\":{\"type\":\"url\"}}";

        assertThat(anthropicContent("{\"type\":\"tool_result\",\"content\":[" + remoteImage + "]}")
                        .used())
                .containsExactly(Feature.REMOTE_IMAGES);
        assertThat(anthropicContent("{\"type\":\"document\",\"source\":{\"type\":\"content\",\"content\":["
                                + remoteImage + "]}}")
                        .used())
                .containsExactly(Feature.REMOTE_IMAGES);
        assertThat(anthropic("\"system\":[{\"type\":\"web_search_tool_result\"}]", null)
                        .refused())
                .containsExactly("A content block has a type that is not allowed");
        assertThat(anthropicContent("{\"type\":\"tool_result\",\"content\":\"text\"}"))
                .isEqualTo(RequestFeatures.NONE);
        assertThat(
                        anthropicContent(
                                "{\"type\":\"tool_result\",\"content\":[{\"type\":\"tool_reference\",\"tool_name\":\"Read\"}]}"))
                .isEqualTo(RequestFeatures.NONE);
    }

    @Test
    void reviewsEachAnthropicBeta() {
        RequestFeatures features = anthropic(
                "\"messages\":[]", "interleaved-thinking-2025-05-14, ,oauth-2025-04-20,mcp-client-2025-11-20,");

        assertThat(features.unreviewed()).containsExactly("An anthropic-beta value is not one Fennas has reviewed");
        assertThat(features.refused())
                .containsExactly("An anthropic-beta value is not allowed: it switches on a provider"
                        + " ability Fennas refuses");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "code-execution-2025-08-25",
                "web-fetch-2025-09-10",
                "files-api-2025-04-14",
                "context-1m-2025-08-07"
            })
    void refusesBetasForRefusedAbilities(String beta) {
        assertThat(anthropic("\"messages\":[]", beta).refused()).hasSize(1);
    }

    @Test
    void ignoresBetasOnOpenAiRequests() {
        assertThat(review(WireFormat.OPENAI, "{\"model\":\"m\"}", "mcp-client-2025-11-20"))
                .isEqualTo(RequestFeatures.NONE);
    }
}
