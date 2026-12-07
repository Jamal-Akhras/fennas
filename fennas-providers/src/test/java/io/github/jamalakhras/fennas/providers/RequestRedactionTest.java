package io.github.jamalakhras.fennas.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;

class RequestRedactionTest {

    private static Redactor redactor() {
        return new Redactor(Set.of(Detector.SECRET), Set.of(Detector.EMAIL, Detector.CARD, Detector.PHONE));
    }

    private static String sent(String json, WireFormat format, Redactor redactor) {
        ChatRequest request = ChatRequest.parse(json.getBytes(StandardCharsets.UTF_8));
        return new String(
                request.redacted(format, redactor)
                        .forward("m", format, null, 0, false)
                        .body(),
                StandardCharsets.UTF_8);
    }

    private static Optional<ChatRequest.FixedMatch> fixed(String json, WireFormat format, Redactor redactor) {
        return ChatRequest.parse(json.getBytes(StandardCharsets.UTF_8))
                .redacted(format, redactor)
                .fixedMatch();
    }

    private static void assertFixed(String json, String path, Detector detector, ChatRequest.FixedMatch.Kind kind) {
        assertThat(fixed(json, WireFormat.OPENAI, redactor()))
                .hasValue(new ChatRequest.FixedMatch(path, detector, kind));
    }

    private static void assertFixed(String json, String path) {
        assertFixed(json, path, Detector.EMAIL, ChatRequest.FixedMatch.Kind.VALUE);
    }

    private static void assertAnthropicFixed(String json, String path, ChatRequest.FixedMatch.Kind kind) {
        assertThat(fixed(json, WireFormat.ANTHROPIC, redactor()))
                .hasValue(new ChatRequest.FixedMatch(path, Detector.EMAIL, kind));
    }

    private static void assertAnthropicFixed(String json, String path) {
        assertAnthropicFixed(json, path, ChatRequest.FixedMatch.Kind.VALUE);
    }

    private static JsonNode tree(String json) {
        return ChatRequest.JSON.readTree(json);
    }

    @Test
    void redactsEveryOpenAiTextAndLeavesTheRestAlone() {
        String json = """
                {"model":"gpt","temperature":0.7,"messages":[
                  {"role":"system","content":"Support for jane@example.com"},
                  {"role":"user","content":[
                    {"type":"text","text":"My card is 4111 1111 1111 1111"},
                    {"type":"image_url","image_url":{"url":"https://example.com/jane@example.com.png"}}]},
                  {"role":"assistant","content":null,"refusal":"Not for bob@example.org",
                   "reasoning_content":"jane@example.com wants","tool_calls":[
                    {"id":"call_1","type":"function","function":{"name":"send_email",
                      "arguments":"{\\"to\\": \\"jane@example.com\\", \\"cc\\": [\\"bob@example.org\\"], \\"n\\": 1.50}"}},
                    {"id":"call_2","type":"custom","custom":{"name":"note","input":"call +44 20 7946 0958"}}]},
                  {"role":"tool","tool_call_id":"call_1","content":"Sent to jane@example.com"},
                  {"role":"user","content":[{"type":"refusal","refusal":"jane@example.com"}]}],
                 "tools":[{"type":"function","function":{"name":"send_email","description":"e.g. jane@example.com"}}]}
                """;

        JsonNode sent = tree(sent(json, WireFormat.OPENAI, redactor()));

        JsonNode messages = sent.path("messages");
        assertThat(messages.path(0).path("content").stringValue()).isEqualTo("Support for [EMAIL_1]");
        assertThat(messages.at("/1/content/0/text").stringValue()).isEqualTo("My card is [CARD_1]");
        assertThat(messages.at("/1/content/1/image_url/url").stringValue())
                .isEqualTo("https://example.com/jane@example.com.png");
        assertThat(messages.path(2).path("refusal").stringValue()).isEqualTo("Not for [EMAIL_2]");
        assertThat(messages.path(2).path("reasoning_content").stringValue()).isEqualTo("[EMAIL_1] wants");
        assertThat(messages.at("/2/tool_calls/0/function/arguments").stringValue())
                .isEqualTo("{\"to\":\"[EMAIL_1]\",\"cc\":[\"[EMAIL_2]\"],\"n\":1.50}");
        assertThat(messages.at("/2/tool_calls/1/custom/input").stringValue()).isEqualTo("call [PHONE_1]");
        assertThat(messages.path(3).path("content").stringValue()).isEqualTo("Sent to [EMAIL_1]");
        assertThat(messages.at("/4/content/0/refusal").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(sent.at("/tools/0/function/description").stringValue()).isEqualTo("e.g. [EMAIL_1]");
        assertThat(sent.path("temperature").decimalValue()).isEqualByComparingTo("0.7");
    }

    @Test
    void leavesToolArgumentsAsWrittenWhenNothingInThemIsRedacted() {
        String arguments = "{\\\"city\\\":  \\\"Paris\\\" }";
        String json = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"assistant\",\"tool_calls\":[{\"type\":\"function\","
                + "\"function\":{\"name\":\"weather\",\"arguments\":\"" + arguments + "\"}}]}]}";

        JsonNode sent = tree(sent(json, WireFormat.OPENAI, redactor()));

        assertThat(sent.at("/messages/0/tool_calls/0/function/arguments").stringValue())
                .isEqualTo("{\"city\":  \"Paris\" }");
    }

    @Test
    void redactsToolArgumentsThatAreNotJsonAsText() {
        String json = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"assistant\",\"tool_calls\":[{\"type\":\"function\","
                + "\"function\":{\"name\":\"f\",\"arguments\":\"{\\\"to\\\": \\\"jane@example.com\"}},"
                + "{\"type\":\"function\",\"function\":{\"name\":\"g\",\"arguments\":\"\\\"bob@example.org\\\"\"}}]}]}";

        JsonNode calls = tree(sent(json, WireFormat.OPENAI, redactor())).at("/messages/0/tool_calls");

        assertThat(calls.at("/0/function/arguments").stringValue()).isEqualTo("{\"to\": \"[EMAIL_1]");
        assertThat(calls.at("/1/function/arguments").stringValue()).isEqualTo("\"[EMAIL_2]\"");
    }

    @Test
    void redactsEveryAnthropicTextButLeavesThinkingSigned() {
        String json = """
                {"model":"claude","max_tokens":100,
                 "system":[{"type":"text","text":"Agent for jane@example.com","cache_control":{"type":"ephemeral"}}],
                 "messages":[
                  {"role":"user","content":"Card 4111111111111111"},
                  {"role":"assistant","content":[
                    {"type":"thinking","thinking":"jane@example.com needs help","signature":"c2ln"},
                    {"type":"redacted_thinking","data":"ZW5j"},
                    {"type":"text","text":"Writing to jane@example.com"},
                    {"type":"tool_use","id":"t1","name":"send","input":{"to":["jane@example.com"],"meta":{"cc":"bob@example.org","n":2}}}]},
                  {"role":"user","content":[
                    {"type":"tool_result","tool_use_id":"t1","content":"Sent to bob@example.org"},
                    {"type":"tool_result","tool_use_id":"t2","content":[{"type":"text","text":"jane@example.com"}]},
                    {"type":"document","source":{"type":"text","media_type":"text/plain","data":"Invoice for jane@example.com"}},
                    {"type":"document","source":{"type":"content","content":[{"type":"text","text":"bob@example.org"}]}},
                    {"type":"image","source":{"type":"base64","media_type":"image/png","data":"amFuZUBleGFtcGxlLmNvbQ=="}}]}]}
                """;

        JsonNode sent = tree(sent(json, WireFormat.ANTHROPIC, redactor()));

        assertThat(sent.at("/system/0/text").stringValue()).isEqualTo("Agent for [EMAIL_1]");
        assertThat(sent.at("/system/0/cache_control/type").stringValue()).isEqualTo("ephemeral");
        JsonNode messages = sent.path("messages");
        assertThat(messages.path(0).path("content").stringValue()).isEqualTo("Card [CARD_1]");
        JsonNode answer = messages.path(1).path("content");
        assertThat(answer.path(0).path("thinking").stringValue()).isEqualTo("jane@example.com needs help");
        assertThat(answer.path(0).path("signature").stringValue()).isEqualTo("c2ln");
        assertThat(answer.path(1).path("data").stringValue()).isEqualTo("ZW5j");
        assertThat(answer.path(2).path("text").stringValue()).isEqualTo("Writing to [EMAIL_1]");
        assertThat(answer.at("/3/input/to/0").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(answer.at("/3/input/meta/cc").stringValue()).isEqualTo("[EMAIL_2]");
        assertThat(answer.at("/3/input/meta/n").intValue()).isEqualTo(2);
        JsonNode results = messages.path(2).path("content");
        assertThat(results.path(0).path("content").stringValue()).isEqualTo("Sent to [EMAIL_2]");
        assertThat(results.at("/1/content/0/text").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(results.at("/2/source/data").stringValue()).isEqualTo("Invoice for [EMAIL_1]");
        assertThat(results.at("/3/source/content/0/text").stringValue()).isEqualTo("[EMAIL_2]");
        assertThat(results.at("/4/source/data").stringValue()).isEqualTo("amFuZUBleGFtcGxlLmNvbQ==");
    }

    @Test
    void redactsASystemPromptWrittenAsText() {
        String json = "{\"model\":\"claude\",\"system\":\"For jane@example.com\",\"messages\":[]}";

        assertThat(tree(sent(json, WireFormat.ANTHROPIC, redactor()))
                        .path("system")
                        .stringValue())
                .isEqualTo("For [EMAIL_1]");
    }

    @Test
    void redactsTheContextClaudeCodeSendsToItsSafeguards() {
        String json = "{\"model\":\"claude\",\"messages\":[],\"safeguards\":[{\"type\":\"dangerous_tool_use\","
                + "\"classifier_context\":{\"user_identity\":\"jane@example.com\",\"rules\":{\"deny\":[]}}}]}";

        assertThat(tree(sent(json, WireFormat.ANTHROPIC, redactor()))
                        .at("/safeguards/0/classifier_context/user_identity")
                        .stringValue())
                .isEqualTo("[EMAIL_1]");
    }

    @Test
    void sendsTheSameBytesEachTurnSoPromptCachingStillWorks() {
        String history = "{\"role\":\"user\",\"content\":\"I am jane@example.com, card 4111111111111111\"},"
                + "{\"role\":\"assistant\",\"content\":\"Thanks jane@example.com\"}";
        String turnOne = "{\"model\":\"gpt\",\"messages\":[" + history + "]}";
        String turnTwo = "{\"model\":\"gpt\",\"messages\":[" + history
                + ",{\"role\":\"user\",\"content\":\"Also bob@example.org\"}]}";

        String first = sent(turnOne, WireFormat.OPENAI, redactor());
        String second = sent(turnTwo, WireFormat.OPENAI, redactor());

        assertThat(second).startsWith(first.substring(0, first.lastIndexOf(']')));
        assertThat(sent(turnOne, WireFormat.OPENAI, redactor())).isEqualTo(first);
    }

    @Test
    void leavesTheOriginalRequestAsItWas() {
        ChatRequest request = ChatRequest.parse(
                "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":\"jane@example.com\"}]}"
                        .getBytes(StandardCharsets.UTF_8));

        request.redacted(WireFormat.OPENAI, redactor());

        assertThat(new String(
                        request.forward("m", WireFormat.OPENAI, null, 0, false).body(), StandardCharsets.UTF_8))
                .contains("jane@example.com");
    }

    @Test
    void notesARefusedSecretAnywhereInTheRequest() {
        Redactor redactor = redactor();
        String key = "sk-proj-" + "a1B2".repeat(12);
        String json = "{\"model\":\"claude\",\"messages\":[{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\","
                + "\"id\":\"t\",\"name\":\"f\",\"input\":{\"deep\":[{\"key\":\"" + key + "\"}]}}]}]}";

        sent(json, WireFormat.ANTHROPIC, redactor);

        assertThat(redactor.refused()).contains(Detector.SECRET);
        assertThat(redactor.values()).isEqualTo(Map.of());
    }

    @Test
    void ignoresShapesItDoesNotKnow() {
        String json = "{\"model\":\"gpt\",\"messages\":[\"odd\",{\"role\":\"user\",\"content\":[\"odd\",1]},"
                + "{\"role\":\"assistant\",\"tool_calls\":[{\"function\":{\"arguments\":7}},\"odd\"]}]}";
        String anthropic = "{\"model\":\"claude\",\"messages\":[\"odd\",{\"role\":\"user\",\"content\":[\"odd\","
                + "{\"type\":\"document\",\"source\":\"odd\"},{\"type\":\"tool_use\",\"input\":[\"jane@example.com\",[1]]}]}]}";

        assertThat(tree(sent(json, WireFormat.OPENAI, redactor()))
                        .path("messages")
                        .path(0)
                        .stringValue())
                .isEqualTo("odd");
        assertThat(sent(anthropic, WireFormat.ANTHROPIC, redactor())).contains("[\"[EMAIL_1]\",[1]]");
    }

    @Test
    void findsADetectedValueInAFieldItCannotRewrite() {
        String json = "{\"model\":\"gpt\",\"top_k\":\"jane@example.com\",\"messages\":[]}";

        assertFixed(json, "top_k");
        assertThat(sent(json, WireFormat.OPENAI, redactor())).contains("\"top_k\":\"jane@example.com\"");
    }

    @Test
    void findsARefusedValueInAFixedFieldWithoutMarkingTheTextRefused() {
        Redactor redactor = redactor();
        String key = "sk-proj-" + "a1B2".repeat(12);
        String json = "{\"model\":\"gpt\",\"top_k\":\"" + key + "\",\"messages\":[]}";

        assertThat(fixed(json, WireFormat.OPENAI, redactor))
                .hasValue(new ChatRequest.FixedMatch("top_k", Detector.SECRET, ChatRequest.FixedMatch.Kind.VALUE));
        assertThat(redactor.refused()).isEmpty();
    }

    @Test
    void checksNamesOfToolsToolChoicesAndToolCalls() {
        assertFixed(
                "{\"model\":\"gpt\",\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"jane@example.com\"}}]}",
                "tools[0].function.name");
        assertFixed(
                "{\"model\":\"gpt\",\"tool_choice\":{\"type\":\"function\",\"function\":{\"name\":\"jane@example.com\"}}}",
                "tool_choice.function.name");
        assertFixed(
                "{\"model\":\"gpt\",\"messages\":[{\"role\":\"assistant\",\"tool_calls\":[{\"id\":\"c\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"jane@example.com\",\"arguments\":\"{}\"}}]}]}",
                "messages[0].tool_calls[0].function.name");
    }

    @Test
    void checksASchemaTitleInAToolDefinition() {
        String json = "{\"model\":\"gpt\",\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\","
                + "\"parameters\":{\"type\":\"object\",\"properties\":{\"to\":{\"type\":\"string\","
                + "\"title\":\"jane@example.com\"}}}}}]}";

        assertFixed(json, "tools[0].function.parameters.properties.to.title");
    }

    @Test
    void checksProviderExtraFieldsAndUnreviewedFields() {
        assertFixed("{\"model\":\"gpt\",\"top_k\":\"jane@example.com\",\"messages\":[]}", "top_k");
        assertFixed(
                "{\"model\":\"gpt\",\"prediction\":{\"content\":\"call +44 20 7946 0958\"},\"messages\":[]}",
                "prediction.content",
                Detector.PHONE,
                ChatRequest.FixedMatch.Kind.VALUE);
    }

    @Test
    void checksUnknownKeysInsideMessagesAndParts() {
        assertFixed(
                "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\",\"note\":\"jane@example.com\"}]}",
                "messages[0].note");
        assertFixed(
                "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"hi\","
                        + "\"note\":\"jane@example.com\"}]}]}",
                "messages[0].content[0].note");
    }

    @Test
    void checksKeysInToolArgumentsButLeavesThemAsWritten() {
        String arguments = "{\\\"jane@example.com\\\":1}";
        String json = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"assistant\",\"tool_calls\":[{\"type\":\"function\","
                + "\"function\":{\"name\":\"f\",\"arguments\":\"" + arguments + "\"}}]}]}";

        assertFixed(
                json, "messages[0].tool_calls[0].function.arguments", Detector.EMAIL, ChatRequest.FixedMatch.Kind.KEY);
        assertThat(tree(sent(json, WireFormat.OPENAI, redactor()))
                        .at("/messages/0/tool_calls/0/function/arguments")
                        .stringValue())
                .isEqualTo("{\"jane@example.com\":1}");
    }

    @Test
    void checksAKeyDeepInToolArgumentsAndNamesItsObject() {
        String arguments = "{\\\"to\\\":{\\\"jane@example.com\\\":true}}";
        String json = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"assistant\",\"tool_calls\":[{\"type\":\"function\","
                + "\"function\":{\"name\":\"f\",\"arguments\":\"" + arguments + "\"}}]}]}";

        assertFixed(
                json,
                "messages[0].tool_calls[0].function.arguments.to",
                Detector.EMAIL,
                ChatRequest.FixedMatch.Kind.KEY);
    }

    @Test
    void checksAMachineKeyInsideAShapeItDoesNotKnow() {
        assertFixed("{\"model\":\"gpt\",\"metadata\":{\"id\":\"jane@example.com\"},\"messages\":[]}", "metadata.id");
        assertFixed(
                "{\"model\":\"gpt\",\"prediction\":{\"type\":\"jane@example.com\"},\"messages\":[]}",
                "prediction.type");
    }

    @Test
    void skipsMachineValuesInlineBytesAndUrls() {
        String json = """
                {"model":"jane@example.com","messages":[
                  {"role":"jane@example.com","tool_call_id":"jane@example.com","content":[
                    {"type":"image_url","image_url":{"url":"https://x/jane@example.com.png"}},
                    {"type":"image_url","image_url":{"url":"data:image/png;base64,jane@example.com"}},
                    {"type":"file","file":{"file_data":"jane@example.com","file_id":"jane@example.com"}}]},
                  {"role":"assistant","tool_calls":[{"id":"jane@example.com","type":"jane@example.com",
                    "function":{"name":"f","arguments":"{}"}}]}]}
                """;

        assertThat(fixed(json, WireFormat.OPENAI, redactor())).isEmpty();
    }

    @Test
    void skipsNumbersAndBooleans() {
        String json = "{\"model\":\"gpt\",\"seed\":4111111111111111,\"logprobs\":true,\"messages\":[]}";

        assertThat(fixed(json, WireFormat.OPENAI, redactor())).isEmpty();
    }

    @Test
    void reportsTheFirstMatchInWalkOrder() {
        String json = "{\"model\":\"gpt\",\"top_k\":\"bob@example.org\",\"messages\":[{\"role\":\"user\","
                + "\"note\":\"jane@example.com\",\"content\":\"hi\"}]}";

        assertFixed(json, "messages[0].note");
    }

    @Test
    void keepsRedactingTextAfterAFixedMatch() {
        String json =
                "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"note\":\"jane@example.com\",\"content\":\"hi\"},"
                        + "{\"role\":\"user\",\"content\":\"mail bob@example.org\"}]}";

        assertFixed(json, "messages[0].note");
        assertThat(tree(sent(json, WireFormat.OPENAI, redactor()))
                        .at("/messages/1/content")
                        .stringValue())
                .isEqualTo("mail [EMAIL_1]");
    }

    @Test
    void checksStringsInShapesItDoesNotKnow() {
        assertFixed("{\"model\":\"gpt\",\"messages\":[\"jane@example.com\"]}", "messages[0]");
        assertFixed(
                "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":{\"text\":\"jane@example.com\"}}]}",
                "messages[0].content.text");
    }

    @Test
    void findsNothingInAnOrdinaryRequestWithToolsAndAUser() {
        String json = """
                {"model":"gpt","user":"u-1234","tool_choice":"auto","stop":["\\n\\n"],
                 "response_format":{"type":"json_object"},"stream_options":{"include_usage":true},
                 "tools":[{"type":"function","function":{"name":"send","parameters":{"type":"object","properties":{"to":{"type":"string"}}}}}],
                 "messages":[{"role":"user","content":"Mail jane@example.com"}]}
                """;

        assertThat(fixed(json, WireFormat.OPENAI, redactor())).isEmpty();
        assertThat(tree(sent(json, WireFormat.OPENAI, redactor()))
                        .at("/messages/0/content")
                        .stringValue())
                .isEqualTo("Mail [EMAIL_1]");
    }

    @Test
    void findsADetectedValueInAnthropicMetadata() {
        assertAnthropicFixed(
                "{\"model\":\"claude\",\"metadata\":{\"note\":\"jane@example.com\"},\"messages\":[]}", "metadata.note");
    }

    @Test
    void checksToolUseNamesAndToolChoiceNames() {
        assertAnthropicFixed(
                "{\"model\":\"claude\",\"messages\":[{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\","
                        + "\"id\":\"t1\",\"name\":\"jane@example.com\",\"input\":{}}]}]}",
                "messages[0].content[0].name");
        assertAnthropicFixed(
                "{\"model\":\"claude\",\"tool_choice\":{\"type\":\"tool\",\"name\":\"jane@example.com\"},\"messages\":[]}",
                "tool_choice.name");
    }

    @Test
    void checksKeysInToolUseInput() {
        String json = "{\"model\":\"claude\",\"messages\":[{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\","
                + "\"id\":\"t1\",\"name\":\"f\",\"input\":{\"meta\":{\"jane@example.com\":1}}}]}]}";

        assertAnthropicFixed(json, "messages[0].content[0].input.meta", ChatRequest.FixedMatch.Kind.KEY);
        assertThat(sent(json, WireFormat.ANTHROPIC, redactor()))
                .contains("\"input\":{\"meta\":{\"jane@example.com\":1}}");
    }

    @Test
    void checksAToolDefinitionsSchemaTitle() {
        String json = "{\"model\":\"claude\",\"tools\":[{\"name\":\"f\",\"input_schema\":{\"type\":\"object\","
                + "\"properties\":{\"to\":{\"type\":\"string\",\"title\":\"jane@example.com\"}}}}],\"messages\":[]}";

        assertAnthropicFixed(json, "tools[0].input_schema.properties.to.title");
    }

    @Test
    void skipsThinkingSignaturesInlineBytesAndUrls() {
        String json = """
                {"model":"claude","messages":[{"role":"assistant","content":[
                  {"type":"thinking","thinking":"jane@example.com","signature":"jane@example.com"},
                  {"type":"redacted_thinking","data":"jane@example.com"},
                  {"type":"image","source":{"type":"base64","media_type":"image/png","data":"jane@example.com"}},
                  {"type":"document","source":{"type":"base64","media_type":"application/pdf","data":"jane@example.com"}},
                  {"type":"image","source":{"type":"url","url":"https://x/jane@example.com.png"}},
                  {"type":"document","source":{"type":"url","url":"https://x/jane@example.com.pdf"}},
                  {"type":"document","source":{"type":"file","file_id":"jane@example.com"}}]}]}
                """;

        assertThat(fixed(json, WireFormat.ANTHROPIC, redactor())).isEmpty();
    }

    @Test
    void checksCacheControlAndUnknownKeysInBlocks() {
        assertAnthropicFixed(
                "{\"model\":\"claude\",\"system\":[{\"type\":\"text\",\"text\":\"hi\","
                        + "\"cache_control\":{\"type\":\"ephemeral\",\"ttl\":\"jane@example.com\"}}],\"messages\":[]}",
                "system[0].cache_control.ttl");
        assertAnthropicFixed(
                "{\"model\":\"claude\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\","
                        + "\"text\":\"hi\",\"note\":\"jane@example.com\"}]}]}",
                "messages[0].content[0].note");
    }

    @Test
    void findsNothingInWhatClaudeCodeSends() {
        String json = """
                {"model":"claude","max_tokens":100,
                "system":[{"type":"text","text":"Be brief","cache_control":{"type":"ephemeral","ttl":"1h"}}],
                "messages":[{"role":"user","content":"Hi"},{"role":"system","content":[
                  {"type":"tool_addition","tool":{"type":"tool_definition","definition":{"name":"Late",
                    "input_schema":{}}}},{"type":"tool_removal","name":"Early"}]}],
                "tools":[{"name":"Read","input_schema":{},"defer_loading":true}],
                "thinking":{"type":"adaptive","display":"summarized"},
                "context_management":{"edits":[{"type":"clear_thinking_20251015","keep":"all"}]},
                "output_config":{"effort":"high","format":{"type":"json_schema","schema":{}}},
                "safeguards":[{"type":"dangerous_tool_use","classifier_context":{"v":1}}],
                "metadata":{"user_id":"user_3f9a1c7e5b2d48a0c6e1f7b3a9d5c2e8147f0a6b9c3d5e2f8a1b4c7d0e3f6a92_account_8c1d4e7a-2b5f-4a90-9e3c-6d7f1a2b3c4d_session_5e8f2a1b-7c4d-4b30-a1e9-0f3d6c9b2a57"}}
                """;
        Redactor everything = new Redactor(
                Set.of(Detector.SECRET),
                Detector.BUILT_IN.stream()
                        .filter(detector -> !detector.equals(Detector.SECRET))
                        .collect(Collectors.toSet()));

        assertThat(fixed(json, WireFormat.ANTHROPIC, everything)).isEmpty();
    }

    private static JsonNode contentOf(String json, WireFormat format, String pointer) {
        return tree(sent(json, format, redactor())).at(pointer);
    }

    private static String openAiParts(String... parts) {
        return "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":[" + String.join(",", parts) + "]}]}";
    }

    private static String textPart(String text) {
        return "{\"type\":\"text\",\"text\":\"" + text + "\"}";
    }

    private static String anthropicBlocks(String... blocks) {
        return "{\"model\":\"claude\",\"messages\":[{\"role\":\"user\",\"content\":[" + String.join(",", blocks)
                + "]}]}";
    }

    @Test
    void redactsAnEmailSplitAcrossTwoOpenAiTextParts() {
        JsonNode content = contentOf(
                openAiParts(textPart("Write to jane@exa"), textPart("mple.com today")),
                WireFormat.OPENAI,
                "/messages/0/content");

        assertThat(content.at("/0/text").stringValue()).isEqualTo("Write to [EMAIL_1]");
        assertThat(content.at("/1/text").stringValue()).isEqualTo(" today");
    }

    @Test
    void redactsAValueSplitAcrossThreeAnthropicBlocksAndKeepsTheEmptyOne() {
        JsonNode content = contentOf(
                anthropicBlocks(textPart("jane@"), textPart("example"), textPart(".com!")),
                WireFormat.ANTHROPIC,
                "/messages/0/content");

        assertThat(content.size()).isEqualTo(3);
        assertThat(content.at("/0/text").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(content.at("/1/text").stringValue()).isEmpty();
        assertThat(content.at("/2/text").stringValue()).isEqualTo("!");
    }

    @Test
    void joinsTextBlocksOfTheSystemPromptAndOfAToolResult() {
        String json = "{\"model\":\"claude\",\"system\":[" + textPart("jane@") + "," + textPart("example.com")
                + "],\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"tool_result\",\"tool_use_id\":\"t\","
                + "\"content\":[" + textPart("bob@") + "," + textPart("example.org") + "]}]}]}";

        JsonNode sent = tree(sent(json, WireFormat.ANTHROPIC, redactor()));

        assertThat(sent.at("/system/0/text").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(sent.at("/system/1/text").stringValue()).isEmpty();
        assertThat(sent.at("/messages/0/content/0/content/0/text").stringValue())
                .isEqualTo("[EMAIL_2]");
        assertThat(sent.at("/messages/0/content/0/content/1/text").stringValue())
                .isEmpty();
    }

    @Test
    void doesNotJoinAcrossAPartOfAnotherType() {
        String json = openAiParts(
                textPart("jane@"),
                "{\"type\":\"image_url\",\"image_url\":{\"url\":\"https://x/a.png\"}}",
                textPart("example.com"));

        assertThat(contentOf(json, WireFormat.OPENAI, "/messages/0/content"))
                .isEqualTo(tree(json).at("/messages/0/content"));
    }

    @Test
    void doesNotJoinARefusalPartWithText() {
        String json = openAiParts(textPart("jane@"), "{\"type\":\"refusal\",\"refusal\":\"example.com\"}");

        assertThat(contentOf(json, WireFormat.OPENAI, "/messages/0/content"))
                .isEqualTo(tree(json).at("/messages/0/content"));
    }

    @Test
    void doesNotJoinTwoMessagesOrTheSystemPromptAndAMessage() {
        String openAi = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":[" + textPart("jane@")
                + "]},{\"role\":\"user\",\"content\":[" + textPart("example.com") + "]}]}";
        String anthropic = "{\"model\":\"claude\",\"system\":[" + textPart("jane@")
                + "],\"messages\":[{\"role\":\"user\",\"content\":[" + textPart("example.com") + "]}]}";

        assertThat(contentOf(openAi, WireFormat.OPENAI, "/messages"))
                .isEqualTo(tree(openAi).path("messages"));
        assertThat(contentOf(anthropic, WireFormat.ANTHROPIC, "/system"))
                .isEqualTo(tree(anthropic).path("system"));
        assertThat(contentOf(anthropic, WireFormat.ANTHROPIC, "/messages"))
                .isEqualTo(tree(anthropic).path("messages"));
    }

    @Test
    void endsARunAtAThinkingBlock() {
        String json = anthropicBlocks(
                textPart("jane@"),
                "{\"type\":\"thinking\",\"thinking\":\"hm\",\"signature\":\"c2ln\"}",
                textPart("example.com"));

        assertThat(contentOf(json, WireFormat.ANTHROPIC, "/messages/0/content"))
                .isEqualTo(tree(json).at("/messages/0/content"));
    }

    @Test
    void leavesPartsAsTheyWereWhenNothingMatches() {
        String json = openAiParts(textPart("one"), textPart("two"), textPart("three"));

        assertThat(contentOf(json, WireFormat.OPENAI, "/messages"))
                .isEqualTo(tree(json).path("messages"));
    }

    @Test
    void refusesASecretSplitAcrossTwoTextParts() {
        Redactor redactor = redactor();
        String key = "sk-proj-" + "a1B2".repeat(12);
        String json = openAiParts(textPart(key.substring(0, 20)), textPart(key.substring(20)));

        sent(json, WireFormat.OPENAI, redactor);

        assertThat(redactor.refused()).contains(Detector.SECRET);
    }

    @Test
    void keepsTheOtherFieldsOfATextBlock() {
        String json = anthropicBlocks(
                "{\"type\":\"text\",\"text\":\"jane@\",\"cache_control\":{\"type\":\"ephemeral\"}}",
                textPart("example.com"));

        JsonNode content = contentOf(json, WireFormat.ANTHROPIC, "/messages/0/content");

        assertThat(content.at("/0/text").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(content.at("/0/cache_control")).isEqualTo(tree("{\"type\":\"ephemeral\"}"));
    }

    @Test
    void numbersARunBeforeTheBlockThatEndsIt() {
        String json = anthropicBlocks(
                textPart("jane@example.com"),
                "{\"type\":\"tool_use\",\"id\":\"t\",\"name\":\"f\",\"input\":{\"to\":\"bob@example.org\"}}",
                textPart("carl@example.net"));

        JsonNode content = contentOf(json, WireFormat.ANTHROPIC, "/messages/0/content");

        assertThat(content.at("/0/text").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(content.at("/1/input/to").stringValue()).isEqualTo("[EMAIL_2]");
        assertThat(content.at("/2/text").stringValue()).isEqualTo("[EMAIL_3]");
    }

    private static JsonNode sentTree(String json, WireFormat format) {
        return tree(sent(json, format, redactor()));
    }

    @Test
    void redactsToolDescriptionsAndTheTextInTheirSchemas() {
        String json = """
                {"model":"gpt","tools":[{"type":"function","function":{"name":"send","description":"a@example.com",
                 "parameters":{"type":"object","required":["to"],"properties":{"to":{"type":"string",
                  "description":"b@example.com","enum":["c@example.com","plain"],"default":"d@example.com",
                  "examples":["e@example.com"],"const":"f@example.com"}}}}}]}
                """;

        JsonNode sent = sentTree(json, WireFormat.OPENAI);

        JsonNode function = sent.at("/tools/0/function");
        assertThat(function.path("description").stringValue()).isEqualTo("[EMAIL_1]");
        JsonNode to = function.at("/parameters/properties/to");
        assertThat(to.path("description").stringValue()).isEqualTo("[EMAIL_2]");
        assertThat(to.at("/enum/0").stringValue()).isEqualTo("[EMAIL_3]");
        assertThat(to.at("/enum/1").stringValue()).isEqualTo("plain");
        assertThat(to.path("default").stringValue()).isEqualTo("[EMAIL_4]");
        assertThat(to.at("/examples/0").stringValue()).isEqualTo("[EMAIL_5]");
        assertThat(to.path("const").stringValue()).isEqualTo("[EMAIL_6]");
        assertThat(to.path("type").stringValue()).isEqualTo("string");
        assertThat(function.at("/parameters/required/0").stringValue()).isEqualTo("to");
        assertThat(fixed(json, WireFormat.OPENAI, redactor())).isEmpty();
    }

    @Test
    void checksTheStructureOfASchemaButNeverRewritesIt() {
        String json = "{\"model\":\"gpt\",\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\","
                + "\"parameters\":{\"type\":\"object\",\"pattern\":\"jane@example.com\",\"format\":\"jane@example.com\","
                + "\"title\":\"jane@example.com\"}}}]}";

        assertFixed(json, "tools[0].function.parameters.pattern");
        JsonNode parameters = sentTree(json, WireFormat.OPENAI).at("/tools/0/function/parameters");
        assertThat(parameters.path("pattern").stringValue()).isEqualTo("jane@example.com");
        assertThat(parameters.path("format").stringValue()).isEqualTo("jane@example.com");
        assertThat(parameters.path("title").stringValue()).isEqualTo("jane@example.com");
    }

    @Test
    void checksSchemaPropertyNames() {
        String json = "{\"model\":\"gpt\",\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\","
                + "\"parameters\":{\"type\":\"object\",\"properties\":{\"jane@example.com\":{\"type\":\"string\"}}}}}]}";

        assertFixed(json, "tools[0].function.parameters.properties", Detector.EMAIL, ChatRequest.FixedMatch.Kind.KEY);
    }

    @Test
    void walksAPropertyNamedDescriptionAsASchema() {
        String json = "{\"model\":\"gpt\",\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\","
                + "\"parameters\":{\"type\":\"object\",\"properties\":{\"description\":{\"type\":\"string\","
                + "\"description\":\"jane@example.com\"}}}}}]}";

        assertThat(sentTree(json, WireFormat.OPENAI)
                        .at("/tools/0/function/parameters/properties/description/description")
                        .stringValue())
                .isEqualTo("[EMAIL_1]");
        assertThat(fixed(json, WireFormat.OPENAI, redactor())).isEmpty();
    }

    @Test
    void redactsACustomToolsDescriptionButChecksItsFormat() {
        String json = "{\"model\":\"gpt\",\"tools\":[{\"type\":\"custom\",\"custom\":{\"name\":\"c\","
                + "\"description\":\"for jane@example.com\",\"format\":{\"type\":\"grammar\","
                + "\"grammar\":{\"syntax\":\"lark\",\"definition\":\"start: \\\"bob@example.org\\\"\"}}}}]}";

        assertFixed(json, "tools[0].custom.format.grammar.definition");
        assertThat(sentTree(json, WireFormat.OPENAI)
                        .at("/tools/0/custom/description")
                        .stringValue())
                .isEqualTo("for [EMAIL_1]");
    }

    @Test
    void redactsTheResponseFormatsDescriptionAndSchemaButChecksItsName() {
        String json = "{\"model\":\"gpt\",\"response_format\":{\"type\":\"json_schema\",\"json_schema\":{"
                + "\"name\":\"jane@example.com\",\"description\":\"for bob@example.org\",\"schema\":{\"type\":\"object\","
                + "\"properties\":{\"a\":{\"type\":\"string\",\"description\":\"carl@example.net\"}}}}}}";

        assertFixed(json, "response_format.json_schema.name");
        JsonNode format =
                sentTree(json, WireFormat.OPENAI).path("response_format").path("json_schema");
        assertThat(format.path("name").stringValue()).isEqualTo("jane@example.com");
        assertThat(format.path("description").stringValue()).isEqualTo("for [EMAIL_1]");
        assertThat(format.at("/schema/properties/a/description").stringValue()).isEqualTo("[EMAIL_2]");
    }

    @Test
    void redactsStopAsAStringAndAsAList() {
        assertThat(sentTree("{\"model\":\"gpt\",\"stop\":\"jane@example.com\",\"messages\":[]}", WireFormat.OPENAI)
                        .path("stop")
                        .stringValue())
                .isEqualTo("[EMAIL_1]");
        JsonNode list = sentTree(
                        "{\"model\":\"gpt\",\"stop\":[\"jane@example.com\",\"END\",7],\"messages\":[]}",
                        WireFormat.OPENAI)
                .path("stop");
        assertThat(list.path(0).stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(list.path(1).stringValue()).isEqualTo("END");
        assertThat(list.path(2).intValue()).isEqualTo(7);
    }

    @Test
    void givesAStopSequenceThePlaceholderItsValueHasInTheMessages() {
        String json = "{\"model\":\"gpt\",\"stop\":[\"jane@example.com\"],\"messages\":[{\"role\":\"user\","
                + "\"content\":\"mail jane@example.com\"}]}";

        JsonNode sent = sentTree(json, WireFormat.OPENAI);

        assertThat(sent.at("/stop/0").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(sent.at("/messages/0/content").stringValue()).isEqualTo("mail [EMAIL_1]");
    }

    @Test
    void redactsLegacyFunctionCallArgumentsAndChecksTheirKeys() {
        String json = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"assistant\",\"function_call\":{\"name\":\"f\","
                + "\"arguments\":\"{\\\"to\\\":\\\"jane@example.com\\\"}\"}}]}";
        String keyed = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"assistant\",\"function_call\":{\"name\":\"f\","
                + "\"arguments\":\"{\\\"jane@example.com\\\":1}\"}}]}";

        assertThat(sentTree(json, WireFormat.OPENAI)
                        .at("/messages/0/function_call/arguments")
                        .stringValue())
                .isEqualTo("{\"to\":\"[EMAIL_1]\"}");
        assertFixed(keyed, "messages[0].function_call.arguments", Detector.EMAIL, ChatRequest.FixedMatch.Kind.KEY);
    }

    @Test
    void redactsAFilesNameButNotItsData() {
        String json = openAiParts("{\"type\":\"file\",\"file\":{\"filename\":\"jane@example.com\","
                + "\"file_data\":\"jane@example.com\",\"file_id\":\"jane@example.com\"}}");

        JsonNode file = contentOf(json, WireFormat.OPENAI, "/messages/0/content/0/file");

        assertThat(file.path("filename").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(file.path("file_data").stringValue()).isEqualTo("jane@example.com");
        assertThat(fixed(json, WireFormat.OPENAI, redactor())).isEmpty();
    }

    @Test
    void redactsAnthropicToolDescriptionsInputSchemasAndToolsAddedMidConversation() {
        String json = """
                {"model":"claude","tools":[{"name":"send","description":"a@example.com",
                  "input_schema":{"type":"object","properties":{"to":{"type":"string","description":"b@example.com"}}}}],
                 "messages":[{"role":"system","content":[{"type":"tool_addition","tool":{"type":"tool_definition",
                  "definition":{"name":"late","description":"c@example.com",
                   "input_schema":{"type":"object","properties":{"x":{"type":"string","description":"d@example.com"}}}}}}]}]}
                """;

        JsonNode sent = sentTree(json, WireFormat.ANTHROPIC);

        assertThat(sent.at("/tools/0/description").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(sent.at("/tools/0/input_schema/properties/to/description").stringValue())
                .isEqualTo("[EMAIL_2]");
        JsonNode definition = sent.at("/messages/0/content/0/tool/definition");
        assertThat(definition.path("description").stringValue()).isEqualTo("[EMAIL_3]");
        assertThat(definition.at("/input_schema/properties/x/description").stringValue())
                .isEqualTo("[EMAIL_4]");
        assertThat(fixed(json, WireFormat.ANTHROPIC, redactor())).isEmpty();
    }

    @Test
    void redactsADocumentsTitleContextAndPlainStringContent() {
        String json =
                anthropicBlocks("{\"type\":\"document\",\"title\":\"a@example.com\",\"context\":\"b@example.com\","
                        + "\"source\":{\"type\":\"content\",\"content\":\"c@example.com\"}}");

        JsonNode document = contentOf(json, WireFormat.ANTHROPIC, "/messages/0/content/0");

        assertThat(document.path("title").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(document.path("context").stringValue()).isEqualTo("[EMAIL_2]");
        assertThat(document.at("/source/content").stringValue()).isEqualTo("[EMAIL_3]");
    }

    @Test
    void redactsCitedTextFromEarlierTurns() {
        String json = "{\"model\":\"claude\",\"messages\":[{\"role\":\"assistant\",\"content\":[{\"type\":\"text\","
                + "\"text\":\"ok\",\"citations\":[{\"type\":\"char_location\",\"cited_text\":\"mail jane@example.com\","
                + "\"document_index\":0,\"document_title\":\"for bob@example.org\",\"start_char_index\":3}]}]}]}";

        JsonNode citation = contentOf(json, WireFormat.ANTHROPIC, "/messages/0/content/0/citations/0");

        assertThat(citation.path("cited_text").stringValue()).isEqualTo("mail [EMAIL_1]");
        assertThat(citation.path("document_title").stringValue()).isEqualTo("for [EMAIL_2]");
        assertThat(citation.path("type").stringValue()).isEqualTo("char_location");
        assertThat(citation.path("start_char_index").intValue()).isEqualTo(3);
        assertThat(fixed(json, WireFormat.ANTHROPIC, redactor())).isEmpty();
    }

    @Test
    void redactsStopSequencesAndTheOutputFormatSchema() {
        String json =
                "{\"model\":\"claude\",\"stop_sequences\":[\"jane@example.com\"],\"output_config\":{\"effort\":\"high\","
                        + "\"format\":{\"type\":\"json_schema\",\"schema\":{\"type\":\"object\",\"properties\":{\"a\":{"
                        + "\"type\":\"string\",\"description\":\"bob@example.org\"}}}}},\"messages\":[]}";

        JsonNode sent = sentTree(json, WireFormat.ANTHROPIC);

        assertThat(sent.at("/stop_sequences/0").stringValue()).isEqualTo("[EMAIL_2]");
        assertThat(sent.at("/output_config/format/schema/properties/a/description")
                        .stringValue())
                .isEqualTo("[EMAIL_1]");
        assertThat(fixed(json, WireFormat.ANTHROPIC, redactor())).isEmpty();
    }

    @Test
    void walksToolsAndSchemasBeforeMessagesSoEachTurnSendsTheSameTools() {
        String openAiTools = "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\","
                + "\"description\":\"ask jane@example.com\"}}]";
        String openAiOne = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":\"bob@example.org\"}],"
                + openAiTools + "}";
        String openAiTwo = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":\"bob@example.org\"},"
                + "{\"role\":\"user\",\"content\":\"carl@example.net\"}]," + openAiTools + "}";
        String anthropicTools = "\"tools\":[{\"name\":\"f\",\"description\":\"ask jane@example.com\","
                + "\"input_schema\":{\"type\":\"object\"}}],\"system\":\"for dan@example.io\"";
        String anthropicOne =
                "{\"model\":\"claude\",\"messages\":[{\"role\":\"user\",\"content\":\"bob@example.org\"}],"
                        + anthropicTools + "}";
        String anthropicTwo = "{\"model\":\"claude\",\"messages\":[{\"role\":\"user\",\"content\":\"bob@example.org\"},"
                + "{\"role\":\"user\",\"content\":\"carl@example.net\"}]," + anthropicTools + "}";

        assertThat(sentTree(openAiTwo, WireFormat.OPENAI).path("tools"))
                .isEqualTo(sentTree(openAiOne, WireFormat.OPENAI).path("tools"));
        assertThat(sentTree(anthropicTwo, WireFormat.ANTHROPIC).path("tools"))
                .isEqualTo(sentTree(anthropicOne, WireFormat.ANTHROPIC).path("tools"));
        assertThat(sentTree(anthropicTwo, WireFormat.ANTHROPIC).path("system"))
                .isEqualTo(sentTree(anthropicOne, WireFormat.ANTHROPIC).path("system"));
    }

    @Test
    void leavesLegacyFunctionDefinitionsAsFixedStrings() {
        assertFixed(
                "{\"model\":\"gpt\",\"functions\":[{\"name\":\"f\",\"description\":\"jane@example.com\"}],\"messages\":[]}",
                "functions[0].description");
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "OPENAI|{\"model\":\"gpt\",\"user\":\"jane@example.com\",\"messages\":[]}|/user",
                "OPENAI|{\"model\":\"gpt\",\"safety_identifier\":\"jane@example.com\",\"messages\":[]}|/safety_identifier",
                "OPENAI|{\"model\":\"gpt\",\"prompt_cache_key\":\"jane@example.com\",\"messages\":[]}|/prompt_cache_key",
                "ANTHROPIC|{\"model\":\"claude\",\"metadata\":{\"user_id\":\"jane@example.com\"},\"messages\":[]}|/metadata/user_id"
            })
    void redactsEachIdentifierFieldAsText(WireFormat format, String json, String pointer) {
        Redactor redactor = redactor();

        assertThat(tree(sent(json, format, redactor)).at(pointer).stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(redactor.values()).hasSize(1);
        assertThat(fixed(json, format, redactor())).isEmpty();
    }

    @Test
    void givesAnIdentifierTheFirstPlaceholderBeforeToolsAndMessages() {
        String json = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":\"bob@example.org\"}],"
                + "\"tools\":[{\"type\":\"function\",\"function\":{\"name\":\"f\",\"description\":\"carl@example.net\"}}],"
                + "\"user\":\"jane@example.com\"}";

        JsonNode sent = sentTree(json, WireFormat.OPENAI);

        assertThat(sent.path("user").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(sent.at("/tools/0/function/description").stringValue()).isEqualTo("[EMAIL_2]");
        assertThat(sent.at("/messages/0/content").stringValue()).isEqualTo("[EMAIL_3]");
    }

    @Test
    void givesAValueInAnIdentifierAndInAMessageTheSamePlaceholder() {
        String json = "{\"model\":\"gpt\",\"user\":\"jane@example.com\",\"messages\":[{\"role\":\"user\","
                + "\"content\":\"mail jane@example.com\"}]}";

        JsonNode sent = sentTree(json, WireFormat.OPENAI);

        assertThat(sent.path("user").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(sent.at("/messages/0/content").stringValue()).isEqualTo("mail [EMAIL_1]");
    }

    @Test
    void refusesWhenARefuseDetectorMatchesAnIdentifier() {
        Redactor redactor = redactor();
        String key = "sk-proj-" + "a1B2".repeat(12);

        sent("{\"model\":\"gpt\",\"user\":\"" + key + "\",\"messages\":[]}", WireFormat.OPENAI, redactor);

        assertThat(redactor.refused()).contains(Detector.SECRET);
    }

    @Test
    void reportsAnIdentifierThatIsNotTextAsAValue() {
        assertAnthropicFixed(
                "{\"model\":\"claude\",\"metadata\":{\"user_id\":{\"email\":\"jane@example.com\"}},\"messages\":[]}",
                "metadata.user_id.email");
    }

    @Test
    void reportsAMatchInAMessagesNameAsAFixedValue() {
        assertFixed(
                "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"name\":\"jane@example.com\",\"content\":\"hi\"}]}",
                "messages[0].name");
    }

    @Test
    void checksAMegabyteOfShortStringsInAnUnknownFieldQuickly() {
        String json = "{\"model\":\"gpt\",\"messages\":[],\"prediction\":[" + "\"x1\",".repeat(100_000) + "\"x1\"]}";

        Optional<ChatRequest.FixedMatch> match =
                assertTimeoutPreemptively(Duration.ofSeconds(10), () -> fixed(json, WireFormat.OPENAI, redactor()));

        assertThat(match).isEmpty();
    }

    @Test
    void walksDeeplyNestedToolInputAndUnknownFields() {
        String nested = "[".repeat(400) + "\"jane@example.com\"" + "]".repeat(400);
        String json = "{\"model\":\"claude\",\"messages\":[{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\","
                + "\"id\":\"t1\",\"name\":\"send\",\"input\":" + nested + "}]}],\"extra\":" + nested + "}";

        JsonNode sent = tree(sent(json, WireFormat.ANTHROPIC, redactor()));
        Optional<ChatRequest.FixedMatch> match = fixed(json, WireFormat.ANTHROPIC, redactor());

        JsonNode bottom = sent.at("/messages/0/content/0/input");
        for (int i = 0; i < 400; i++) {
            bottom = bottom.path(0);
        }
        assertThat(bottom.stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(match).isPresent();
        assertThat(match.get().path()).startsWith("extra[0][0]").endsWith("[0]");
        assertThat(match.get().detector()).isEqualTo(Detector.EMAIL);
    }

    @Test
    void skipsALargeInlineImageQuickly() {
        String bytes = "1@".repeat(1 << 19);
        String openAi = "{\"model\":\"gpt\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image_url\","
                + "\"image_url\":{\"url\":\"data:image/png;base64," + bytes + "\"}}]}]}";
        String anthropic = "{\"model\":\"claude\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image\","
                + "\"source\":{\"type\":\"base64\",\"media_type\":\"image/png\",\"data\":\"" + bytes + "\"}}]}]}";

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            assertThat(fixed(openAi, WireFormat.OPENAI, redactor())).isEmpty();
            assertThat(fixed(anthropic, WireFormat.ANTHROPIC, redactor())).isEmpty();
        });
    }

    @Test
    void redactsAMessageOfManyTextBlocksQuickly() {
        String[] blocks = new String[50_000];
        for (int i = 0; i < blocks.length; i += 2) {
            blocks[i] = textPart("jane@");
            blocks[i + 1] = textPart("example.com ");
        }

        JsonNode content = assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () -> contentOf(anthropicBlocks(blocks), WireFormat.ANTHROPIC, "/messages/0/content"));

        assertThat(content.size()).isEqualTo(50_000);
        assertThat(content.at("/0/text").stringValue()).isEqualTo("[EMAIL_1]");
        assertThat(content.at("/1/text").stringValue()).isEqualTo(" ");
        assertThat(content.at("/49999/text").stringValue()).isEqualTo(" ");
    }
}
