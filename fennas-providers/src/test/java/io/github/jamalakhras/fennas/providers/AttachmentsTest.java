package io.github.jamalakhras.fennas.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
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

        assertThat(read.fixedMatch()).isEmpty();
        assertThat(read.coverings()).hasSize(1);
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
        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor(), Map.of(IMAGE_PATH, text("4111 ", "1111 ", "1111 ", "1111")));

        assertThat(read.coverings().getFirst().covers())
                .extracting(Cover::label)
                .containsExactly("[CARD_1]");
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
                        "messages[0].content[0]", text(KEY),
                        "messages[0].content[1]", text(KEY)));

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

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor(), Map.of(IMAGE_PATH, reading));

        assertThat(read.coverings().getFirst().covers())
                .extracting(Cover::label)
                .containsExactly("[CARD_1]");
    }

    private static AttachmentText onLines(List<List<String>> candidates, int... lines) {
        List<AttachmentText.Word> words = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            var box = new AttachmentText.Box(0, i * 10, lines[i] * 20, 8, 8);
            words.add(new AttachmentText.Word(candidates.getFirst().get(i).strip(), lines[i], box));
        }
        return new AttachmentText(words, candidates);
    }

    private static ChatRequest.Covering covering(String data, Cover... covers) {
        return new ChatRequest.Covering(new Attachment(IMAGE_PATH, "image/png", data), List.of(covers));
    }

    private static String twoImages() {
        return """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"text","text":"mail a@example.com"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,BBBB"}}]}]}""";
    }

    @Test
    void coversAnEmailInAnImageWithItsPlaceholder() {
        ChatRequest read = parse(OPENAI)
                .redacted(
                        WireFormat.OPENAI,
                        redactor(),
                        Map.of(
                                IMAGE_PATH,
                                text("Mail ", "jane@example.com"),
                                "messages[0].content[2]",
                                text("nothing")));

        assertThat(read.fixedMatch()).isEmpty();
        assertThat(read.coverings())
                .containsExactly(covering(
                        "AAAA",
                        new Cover(
                                "[EMAIL_1]",
                                List.of(new AttachmentText.Box(0, 0, -1, 1.5, 3)),
                                new AttachmentText.Box(0, 0, 0, 1.5, 1))));
    }

    @Test
    void givesTheSameValueInTextAndInAnImageOnePlaceholder() {
        Redactor redactor = redactor();

        ChatRequest read = parse(twoImages())
                .redacted(
                        WireFormat.OPENAI,
                        redactor,
                        Map.of(IMAGE_PATH, text("a@example.com"), "messages[0].content[2]", text("nothing")));

        assertThat(read.coverings().getFirst().covers())
                .extracting(Cover::label)
                .containsExactly("[EMAIL_1]");
        assertThat(redactor.values()).containsExactly(Map.entry("email", 1));
        Cover cover = read.coverings().getFirst().covers().getFirst();
        assertThat(cover.boxes()).containsExactly(new AttachmentText.Box(0, -0.5, -1, 2, 3));
        assertThat(cover.labelBox()).isEqualTo(new AttachmentText.Box(0, -0.5, 0, 2, 1));
        assertThat(redactor.placeholders().restore(cover.label())).isEqualTo("a@example.com");
    }

    @Test
    void numbersValuesInImagesInPromptOrder() {
        ChatRequest read = parse(twoImages())
                .redacted(
                        WireFormat.OPENAI,
                        redactor(),
                        Map.of(IMAGE_PATH, text("b@example.com"), "messages[0].content[2]", text("c@example.com")));

        assertThat(read.coverings())
                .extracting(covering -> covering.covers().getFirst().label())
                .containsExactly("[EMAIL_2]", "[EMAIL_3]");
    }

    @Test
    void coversAValueOverTwoLinesWithALabelledBoxAndAPlainOne() {
        AttachmentText reading = onLines(List.of(List.of("4111 ", "1111 ", "1111 ", "1111")), 3, 3, 4, 4);

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor(), Map.of(IMAGE_PATH, reading));

        assertThat(read.coverings())
                .containsExactly(covering(
                        "AAAA",
                        new Cover(
                                "[CARD_1]",
                                List.of(
                                        new AttachmentText.Box(0, -4, 59, 26, 10),
                                        new AttachmentText.Box(0, 16, 79, 26, 10)),
                                new AttachmentText.Box(0, -4, 60, 26, 8))));
    }

    @Test
    void mergesTheWordsOfOneLineIntoOneBox() {
        AttachmentText reading = onLines(List.of(List.of("4111 ", "1111 ", "1111 ", "1111")), 0, 0, 0, 0);

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor(), Map.of(IMAGE_PATH, reading));

        assertThat(read.coverings().getFirst().covers().getFirst().boxes())
                .containsExactly(new AttachmentText.Box(0, -4, -1, 46, 10));
    }

    @Test
    void refusesASecretInAnImage() {
        Redactor redactor = redactor();

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor, Map.of(IMAGE_PATH, text("jane@example.com ", KEY)));

        assertThat(read.fixedMatch())
                .hasValue(new ChatRequest.FixedMatch(IMAGE_PATH, Detector.SECRET, ChatRequest.FixedMatch.Kind.IMAGE));
        assertThat(read.coverings()).isEmpty();
        assertThat(redactor.values()).isEmpty();
    }

    @Test
    void stillRefusesAValueInAPdf() {
        ChatRequest read = parse(OPENAI)
                .redacted(
                        WireFormat.OPENAI,
                        redactor(),
                        Map.of(IMAGE_PATH, text("nothing"), "messages[0].content[2]", text("jane@example.com")));

        assertThat(read.fixedMatch())
                .hasValue(new ChatRequest.FixedMatch(
                        "messages[0].content[2]", Detector.EMAIL, ChatRequest.FixedMatch.Kind.PDF));
        assertThat(read.coverings()).isEmpty();
    }

    @Test
    void writesTheNewImageBackInEachShape() {
        String openAi = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"image_url","image_url":{"url":"data:image/PNG;base64,AAAA","detail":"low"}},
                  {"type":"file","file":{"filename":"a","file_data":"data:image/png;base64,BBBB"}},
                  {"type":"file","file":{"file_data":"CCCC"}}]}]}""";
        String anthropic = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"image","source":{"type":"base64","media_type":"image/png","data":"DDDD"}}]}]}""";
        ChatRequest original = parse(openAi);
        byte[] before = forwarded(original, WireFormat.OPENAI);

        ChatRequest written = original.withAttachments(List.of(
                new Attachment("messages[0].content[0]", "image/jpeg", "NEW1"),
                new Attachment("messages[0].content[1]", "image/jpeg", "NEW2"),
                new Attachment("messages[0].content[2]", "image/jpeg", "NEW3")));

        assertThat(forwarded(original, WireFormat.OPENAI)).isEqualTo(before);
        assertThat(forwarded(written, WireFormat.OPENAI)).isEqualTo(forwarded(parse("""
                                {"model":"m","messages":[{"role":"user","content":[
                                  {"type":"image_url","image_url":{"url":"data:image/jpeg;base64,NEW1","detail":"low"}},
                                  {"type":"file","file":{"filename":"a","file_data":"data:image/jpeg;base64,NEW2"}},
                                  {"type":"file","file":{"file_data":"NEW3"}}]}]}"""), WireFormat.OPENAI));
        assertThat(forwarded(
                        parse(anthropic)
                                .withAttachments(
                                        List.of(new Attachment("messages[0].content[0]", "image/jpeg", "NEW4"))),
                        WireFormat.ANTHROPIC))
                .isEqualTo(forwarded(parse("""
                                {"model":"m","messages":[{"role":"user","content":[
                                  {"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"NEW4"}}]}]}"""), WireFormat.ANTHROPIC));
    }

    private static byte[] forwarded(ChatRequest request, WireFormat format) {
        return request.forward("m", format, null, 0, false).body();
    }

    @Test
    void turnsAPathIntoAPointer() {
        assertThat(ChatRequest.pointer("messages[12].content[3].source.content[0]"))
                .isEqualTo("/messages/12/content/3/source/content/0");
    }

    @Test
    void prefersTheLongerMatchFromAnyCandidate() {
        Redactor redactor = redactor();
        AttachmentText reading = onLines(
                List.of(List.of("2223 ", "@031 ", "2200 ", "3222"), List.of("2223 ", "0031 ", "2200 ", "3222")),
                0,
                0,
                0,
                0);

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor, Map.of(IMAGE_PATH, reading));

        assertThat(read.coverings().getFirst().covers())
                .containsExactly(new Cover(
                        "[CARD_1]",
                        List.of(new AttachmentText.Box(0, -4, -1, 46, 10)),
                        new AttachmentText.Box(0, -4, 0, 46, 8)));
        assertThat(redactor.values()).containsExactly(Map.entry("card", 1));
    }

    @Test
    void keepsTheEarlierCandidateWhenTwoMatchTheSameWords() {
        Redactor redactor = redactor();
        List<String> other = List.of("nothing");
        AttachmentText reading =
                onLines(List.of(List.of("a@example.com"), other, other, other, List.of("a@example.com")), 0);

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor, Map.of(IMAGE_PATH, reading));

        assertThat(read.coverings().getFirst().covers()).hasSize(1);
        assertThat(redactor.values()).containsExactly(Map.entry("email", 1));
    }

    @Test
    void refusesWhenAnyCandidateHoldsARefusedValue() {
        List<String> mail = List.of("a@example.com");
        AttachmentText reading = onLines(List.of(mail, mail, mail, mail, mail, mail, mail, List.of(KEY)), 0);

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor(), Map.of(IMAGE_PATH, reading));

        assertThat(read.fixedMatch())
                .hasValue(new ChatRequest.FixedMatch(IMAGE_PATH, Detector.SECRET, ChatRequest.FixedMatch.Kind.IMAGE));
        assertThat(read.coverings()).isEmpty();
    }

    @Test
    void givesARepairedValueThePlaceholderItHasInText() {
        Redactor redactor = redactor();
        String json = """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"text","text":"card 4000056655665556"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}}]}]}""";
        AttachmentText reading = onLines(List.of(List.of("4@00056655665556"), List.of("4000056655665556")), 0);

        ChatRequest read = parse(json).redacted(WireFormat.OPENAI, redactor, Map.of(IMAGE_PATH, reading));

        assertThat(read.coverings().getFirst().covers())
                .extracting(Cover::label)
                .containsExactly("[CARD_1]");
        assertThat(redactor.values()).containsExactly(Map.entry("card", 1));
    }

    @Test
    void coversAMatchThatEndsInASeparatorUpToItsWord() {
        var boxes = List.of(
                new AttachmentText.Box(0, 0, 0, 10, 8),
                new AttachmentText.Box(0, 12, 0, 10, 8),
                new AttachmentText.Box(0, 24, 0, 10, 8),
                new AttachmentText.Box(0, 36, 0, 10, 8));
        List<AttachmentText.Word> words = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            words.add(new AttachmentText.Word(i == 3 ? "111" : "1111", 0, boxes.get(i)));
        }
        var reading = new AttachmentText(words, List.of(List.of("4111 ", "1111 ", "1111 ", "1111")));

        ChatRequest read = parse(openAiImageWith("data:image/png;base64,AAAA"))
                .redacted(WireFormat.OPENAI, redactor(), Map.of(IMAGE_PATH, reading));

        assertThat(read.coverings().getFirst().covers())
                .containsExactly(new Cover(
                        "[CARD_1]",
                        List.of(new AttachmentText.Box(0, -4, -1, 54, 10)),
                        new AttachmentText.Box(0, -4, 0, 54, 8)));
    }

    private static AttachmentText.Word word(String text, int line, double x, double width) {
        return new AttachmentText.Word(text, line, new AttachmentText.Box(0, x, line * 20, width, 10));
    }

    private static ChatRequest read(String json, Redactor redactor, AttachmentText reading) {
        return parse(json).redacted(WireFormat.OPENAI, redactor, Map.of(IMAGE_PATH, reading));
    }

    private static String mailInTextAndImage() {
        return """
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"text","text":"mail jane@example.com"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,AAAA"}}]}]}""";
    }

    @Test
    void coversAnEmailOnItsOwnLineAndNotTheLinesAroundIt() {
        Redactor redactor = redactor();
        var reading = new AttachmentText(
                List.of(word("Doe", 1, 0, 30), word("jane@example.com", 2, 0, 100), word("Acme", 3, 0, 40)),
                List.of(List.of("Doe\n", "jane@example.com\n", "Acme"), List.of("Doe", "jane@example.com", "Acme")));

        ChatRequest read = read(mailInTextAndImage(), redactor, reading);

        assertThat(read.coverings().getFirst().covers())
                .containsExactly(new Cover(
                        "[EMAIL_1]",
                        List.of(new AttachmentText.Box(0, -5, 39, 110, 12)),
                        new AttachmentText.Box(0, -5, 40, 110, 10)));
        assertThat(redactor.values()).containsExactly(Map.entry("email", 1));
        assertThat(new String(forwarded(read, WireFormat.OPENAI), StandardCharsets.UTF_8))
                .contains("mail [EMAIL_1]");
    }

    @Test
    void coversAnEmailGluedOnlyToTheLineBeforeOverItsOwnWordOnly() {
        Redactor redactor = redactor();
        var reading = new AttachmentText(
                List.of(word("Doe", 1, 0, 30), word("jane@example.com", 2, 0, 100)),
                List.of(List.of("Doe\n", "jane@example.com"), List.of("Doe", "jane@example.com")));

        ChatRequest read = read(mailInTextAndImage(), redactor, reading);

        assertThat(read.coverings().getFirst().covers())
                .containsExactly(new Cover(
                        "[EMAIL_1]",
                        List.of(new AttachmentText.Box(0, -5, 39, 110, 12)),
                        new AttachmentText.Box(0, -5, 40, 110, 10)));
        assertThat(redactor.values()).containsExactly(Map.entry("email", 1));
    }

    @Test
    void coversAnEmailGluedOnlyToTheLineAfterOverItsOwnWordOnly() {
        Redactor redactor = redactor();
        var reading = new AttachmentText(
                List.of(word("jane@example.com", 2, 0, 100), word("Acme", 3, 0, 40)),
                List.of(List.of("jane@example.com\n", "Acme"), List.of("jane@example.com", "Acme")));

        ChatRequest read = read(mailInTextAndImage(), redactor, reading);

        assertThat(read.coverings().getFirst().covers())
                .containsExactly(new Cover(
                        "[EMAIL_1]",
                        List.of(new AttachmentText.Box(0, -5, 39, 110, 12)),
                        new AttachmentText.Box(0, -5, 40, 110, 10)));
        assertThat(redactor.values()).containsExactly(Map.entry("email", 1));
    }

    @Test
    void keepsTheLongerSecretWhenItsFirstLineAloneAlsoMatches() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.SECRET));
        String head = KEY.substring(0, 40);
        String tail = KEY.substring(40);
        var reading = new AttachmentText(
                List.of(word(head, 1, 0, 80), word(tail, 2, 0, 30)),
                List.of(List.of(head + "\n", tail), List.of(head, tail)));

        ChatRequest read = read(openAiImageWith("data:image/png;base64,AAAA"), redactor, reading);

        assertThat(read.coverings().getFirst().covers())
                .containsExactly(new Cover(
                        "[SECRET_1]",
                        List.of(new AttachmentText.Box(0, -5, 19, 90, 12), new AttachmentText.Box(0, -5, 39, 40, 12)),
                        new AttachmentText.Box(0, -5, 20, 90, 10)));
    }

    private static ChatRequest readOnOneLine(AttachmentText.Word... words) {
        List<String> parts = new ArrayList<>();
        for (AttachmentText.Word word : words) {
            parts.add(word.text() + " ");
        }
        return read(
                openAiImageWith("data:image/png;base64,AAAA"),
                redactor(),
                new AttachmentText(List.of(words), List.of(parts)));
    }

    @Test
    void stretchesABoxToTheNeighbourWhenItIsWithinTheHeight() {
        ChatRequest read =
                readOnOneLine(word("prev", 0, 0, 10), word("a@example.com", 0, 15, 50), word("next", 0, 70, 10));

        assertThat(read.coverings().getFirst().covers().getFirst().boxes())
                .containsExactly(new AttachmentText.Box(0, 11, -1, 58, 12));
    }

    @Test
    void stretchesABoxByItsHeightWhenTheNeighbourIsFurther() {
        ChatRequest read =
                readOnOneLine(word("prev", 0, 0, 10), word("a@example.com", 0, 40, 50), word("next", 0, 200, 10));

        assertThat(read.coverings().getFirst().covers().getFirst().boxes())
                .containsExactly(new AttachmentText.Box(0, 30, -1, 70, 12));
    }

    @Test
    void stretchesABoxByHalfItsHeightWhereThereIsNoNeighbour() {
        ChatRequest read = readOnOneLine(word("a@example.com", 0, 40, 50));

        assertThat(read.coverings().getFirst().covers().getFirst().boxes())
                .containsExactly(new AttachmentText.Box(0, 35, -1, 60, 12));
    }

    @Test
    void neverStretchesABoxIntoItsOwnSideWhenANeighbourOverlapsIt() {
        ChatRequest read =
                readOnOneLine(word("prev", 0, 0, 30), word("a@example.com", 0, 20, 50), word("next", 0, 60, 10));

        assertThat(read.coverings().getFirst().covers().getFirst().boxes())
                .containsExactly(new AttachmentText.Box(0, 20, -1, 50, 12));
    }

    @Test
    void checksCandidatesInOrder() {
        AttachmentText reading = text(List.of(List.of("nothing"), List.of("jane@example.com"), List.of(KEY)));

        ChatRequest.FixedMatch match =
                match(WireFormat.OPENAI, openAiImageWith("data:image/png;base64,AAAA"), Map.of(IMAGE_PATH, reading));

        assertThat(match.detector()).isEqualTo(Detector.SECRET);
    }
}
