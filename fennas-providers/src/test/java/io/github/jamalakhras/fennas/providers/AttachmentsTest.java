package io.github.jamalakhras.fennas.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AttachmentsTest {

    private static final String KEY = "sk-proj-" + "a1B2".repeat(12);
    private static final String IMAGE_PATH = "messages[0].content[1]";

    private static final String OPENAI = """
            {"model":"m","messages":[
              {"role":"user","content":[
                {"type":"text","text":"hello"},
                {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}},
                {"type":"file","file":{"filename":"a.pdf","file_data":"data:application/pdf;base64,BBBB"}}]}]}""";

    private static final String ANTHROPIC = """
            {"model":"m",
             "system":[
               {"type":"text","text":"rules"},
               {"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"SSSS"}}],
             "messages":[
               {"role":"user","content":[
                 {"type":"text","text":"hello"},
                 {"type":"image","source":{"type":"base64","media_type":"image/png","data":"AAAA"}},
                 {"type":"document","source":{"type":"content","content":[
                   {"type":"image","source":{"type":"base64","media_type":"image/png","data":"CCCC"}}]}},
                 {"type":"document","source":{"type":"base64","media_type":"application/pdf","data":"BBBB"}}]},
               {"role":"user","content":[
                 {"type":"tool_result","tool_use_id":"t","content":[
                   {"type":"image","source":{"type":"base64","media_type":"image/webp","data":"DDDD"}}]}]}]}""";

    private static Redactor redactor() {
        return new Redactor(Set.of(Detector.SECRET), Set.of(Detector.EMAIL, Detector.CARD, Detector.PHONE));
    }

    private static ChatRequest parse(String json) {
        return ChatRequest.parse(json.getBytes(StandardCharsets.UTF_8));
    }

    private static AttachmentText text(List<List<String>> candidates) {
        var box = new AttachmentText.Box(0, 0, 0, 1, 1);
        List<AttachmentText.Word> words = candidates.getFirst().stream()
                .map(part -> new AttachmentText.Word(part.strip(), 0, box))
                .toList();
        return new AttachmentText(words, candidates);
    }

    private static AttachmentText text(String... parts) {
        return text(List.of(List.of(parts)));
    }

    private static ChatRequest.FixedMatch match(WireFormat format, String json, Map<String, AttachmentText> readings) {
        return parse(json).redacted(format, redactor(), readings).fixedMatch().orElseThrow();
    }

    private static String openAiImageWith(String url) {
        return "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"hi\"},"
                + "{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + url + "\"}}]}]}";
    }

    @Test
    void findsEveryInlineFileWhereTheWalkReadsContent() {
        assertThat(parse(OPENAI).attachments(WireFormat.OPENAI))
                .containsExactly(
                        new Attachment(IMAGE_PATH, "image/png", "AAAA"),
                        new Attachment("messages[0].content[2]", "application/pdf", "BBBB"));
        assertThat(parse(ANTHROPIC).attachments(WireFormat.ANTHROPIC))
                .containsExactly(
                        new Attachment("system[1]", "image/jpeg", "SSSS"),
                        new Attachment(IMAGE_PATH, "image/png", "AAAA"),
                        new Attachment("messages[0].content[2].source.content[0]", "image/png", "CCCC"),
                        new Attachment("messages[0].content[3]", "application/pdf", "BBBB"),
                        new Attachment("messages[1].content[0].content[0]", "image/webp", "DDDD"));
    }

    @Test
    void readsTheMediaTypeOfADataUrl() {
        assertThat(parse(openAiImageWith("data:image/PNG;base64,AAAA")).attachments(WireFormat.OPENAI))
                .containsExactly(new Attachment(IMAGE_PATH, "image/png", "AAAA"));
    }

    @Test
    void keepsTheHeaderOfADataUrlThatIsNotBase64() {
        assertThat(parse(openAiImageWith("data:image/svg+xml,<svg/>")).attachments(WireFormat.OPENAI))
                .containsExactly(new Attachment(IMAGE_PATH, "image/svg+xml", "<svg/>"));
    }

    @Test
    void takesFileDataWithoutAPrefixAsAPdf() {
        String json = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"file","file":{"file_data":"CCCC"}}]}]}""";

        assertThat(parse(json).attachments(WireFormat.OPENAI))
                .containsExactly(new Attachment("messages[0].content[0]", "application/pdf", "CCCC"));
    }

    @Test
    void leavesUrlsFileIdsAndThinkingBlocksAlone() {
        String openAi = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"image_url","image_url":{"url":"https://example.com/a.png"}},
                  {"type":"file","file":{"file_id":"file-1"}}]}]}""";
        String anthropic = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"image","source":{"type":"url","url":"https://example.com/a.png"}},
                  {"type":"document","source":{"type":"file","file_id":"file-1"}},
                  {"type":"thinking","thinking":"t","signature":"s",
                   "source":{"type":"base64","media_type":"image/png","data":"AAAA"}}]}]}""";

        assertThat(parse(openAi).attachments(WireFormat.OPENAI)).isEmpty();
        assertThat(parse(anthropic).attachments(WireFormat.ANTHROPIC)).isEmpty();
    }

    @Test
    void findsAnEmailInAnImage() {
        ChatRequest read = parse(OPENAI)
                .redacted(
                        WireFormat.OPENAI,
                        redactor(),
                        Map.of(
                                IMAGE_PATH,
                                text("Mail ", "jane@example.com"),
                                "messages[0].content[2]",
                                text("nothing")));

        assertThat(read.fixedMatch())
                .hasValue(new ChatRequest.FixedMatch(IMAGE_PATH, Detector.EMAIL, ChatRequest.FixedMatch.Kind.IMAGE));
        assertThat(new String(
                        read.forward("m", WireFormat.OPENAI, null, 0, false).body(), StandardCharsets.UTF_8))
                .isEqualTo(new String(
                        parse(OPENAI)
                                .forward("m", WireFormat.OPENAI, null, 0, false)
                                .body(),
                        StandardCharsets.UTF_8));
    }

    @Test
    void findsAnEmailInAPdf() {
        ChatRequest.FixedMatch match = match(
                WireFormat.OPENAI,
                OPENAI,
                Map.of(IMAGE_PATH, text("nothing"), "messages[0].content[2]", text("Mail ", "jane@example.com")));

        assertThat(match)
                .isEqualTo(new ChatRequest.FixedMatch(
                        "messages[0].content[2]", Detector.EMAIL, ChatRequest.FixedMatch.Kind.PDF));
    }

    @Test
    void findsACardPrintedInFourGroups() {
        ChatRequest.FixedMatch match = match(
                WireFormat.OPENAI,
                openAiImageWith("data:image/png;base64,AAAA"),
                Map.of(IMAGE_PATH, text("4111 ", "1111 ", "1111 ", "1111")));

        assertThat(match.detector()).isEqualTo(Detector.CARD);
    }

    @Test
    void findsNothingAcrossAnImageAndTheTextAroundIt() {
        String json = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"text","text":"jane@exa"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}}]}]}""";

        ChatRequest read = parse(json).redacted(WireFormat.OPENAI, redactor(), Map.of(IMAGE_PATH, text("mple.com")));

        assertThat(read.fixedMatch()).isEmpty();
    }

    @Test
    void checksRefuseDetectorsFirst() {
        ChatRequest.FixedMatch match = match(
                WireFormat.OPENAI,
                openAiImageWith("data:image/png;base64,AAAA"),
                Map.of(IMAGE_PATH, text("jane@example.com ", KEY)));

        assertThat(match.detector()).isEqualTo(Detector.SECRET);
    }

    @Test
    void reportsTheFirstFileInWalkOrder() {
        String json = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,BBBB"}}]}]}""";

        ChatRequest.FixedMatch match = match(
                WireFormat.OPENAI,
                json,
                Map.of(
                        "messages[0].content[0]", text("a@example.com"),
                        "messages[0].content[1]", text("b@example.com")));

        assertThat(match.path()).isEqualTo("messages[0].content[0]");
    }

    @Test
    void failsClosedOnAFileThatWasNotRead() {
        ChatRequest request = parse(OPENAI);

        assertThatThrownBy(() -> request.redacted(WireFormat.OPENAI, redactor(), Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Fennas did not read the attachment at " + IMAGE_PATH);
    }

    @Test
    void collectingChangesNothing() {
        ChatRequest request = parse(ANTHROPIC);
        byte[] before =
                request.forward("m", WireFormat.ANTHROPIC, null, 0, false).body();

        request.attachments(WireFormat.ANTHROPIC);

        assertThat(request.forward("m", WireFormat.ANTHROPIC, null, 0, false).body())
                .isEqualTo(before);
    }

    @Test
    void collectsAThousandSmallImagesQuickly() {
        StringBuilder parts = new StringBuilder();
        for (int i = 0; i < 1_000; i++) {
            parts.append(i == 0 ? "" : ",")
                    .append("{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/png;base64,AAAA\"}}");
        }
        ChatRequest request = parse("{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":[" + parts + "]}]}");
        long start = System.nanoTime();

        List<Attachment> found = request.attachments(WireFormat.OPENAI);

        assertThat(found).hasSize(1_000);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
    }

    @Test
    void findsAValueOnlyInALaterCandidate() {
        AttachmentText reading = text(List.of(List.of("4@00056655665556"), List.of("4000056655665556")));

        ChatRequest.FixedMatch match =
                match(WireFormat.OPENAI, openAiImageWith("data:image/png;base64,AAAA"), Map.of(IMAGE_PATH, reading));

        assertThat(match)
                .isEqualTo(new ChatRequest.FixedMatch(IMAGE_PATH, Detector.CARD, ChatRequest.FixedMatch.Kind.IMAGE));
    }

    @Test
    void checksCandidatesInOrder() {
        AttachmentText reading = text(List.of(List.of("nothing"), List.of("jane@example.com"), List.of(KEY)));

        ChatRequest.FixedMatch match =
                match(WireFormat.OPENAI, openAiImageWith("data:image/png;base64,AAAA"), Map.of(IMAGE_PATH, reading));

        assertThat(match.detector()).isEqualTo(Detector.EMAIL);
    }
}
