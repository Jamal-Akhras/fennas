package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentReaders;
import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.ServiceLoader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReadersTest {

    private static final String FONT_CACHE = "pdfbox.fontcache";

    @TempDir
    Path temp;

    private String savedFontCache;

    @BeforeEach
    void forgetTheFontCache() {
        savedFontCache = System.getProperty(FONT_CACHE);
        System.clearProperty(FONT_CACHE);
    }

    @AfterEach
    void restoreTheFontCache() {
        if (savedFontCache == null) {
            System.clearProperty(FONT_CACHE);
        } else {
            System.setProperty(FONT_CACHE, savedFontCache);
        }
    }

    @Test
    void isFoundByTheServiceLoader() {
        assertThat(ServiceLoader.load(AttachmentReaders.class).findFirst())
                .hasValueSatisfying(readers -> assertThat(readers).isInstanceOf(TesseractReaders.class));
    }

    @Test
    void readsItsWarmUpImageWhenItOpens() {
        assertThatCode(() -> new TesseractReaders().open(Fixtures.settings(1)).close())
                .doesNotThrowAnyException();
    }

    @Test
    void refusesMultilingualRecognitionBeforeLoadingAnyNativeModel() {
        for (List<String> languages : List.of(List.of("eng", "deu"), List.of("eng+deu"))) {
            var settings = new AttachmentSettings(1, 10, false, languages, temp);
            assertThatThrownBy(() -> new TesseractReaders().open(settings))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("requires one OCR language");
        }
    }

    @Test
    void readsAnImageOnceOpen() {
        byte[] png = Fixtures.encode(Fixtures.text(900, 200, 44, "Hello world"), "png");
        try (AttachmentReader reader = new TesseractReaders().open(Fixtures.settings(1))) {
            AttachmentText text = reader.read(
                    Fixtures.attachment("image/png", png), Instant.now().plusSeconds(60));
            assertThat(text.words()).extracting(AttachmentText.Word::text).containsExactly("Hello", "world");
            assertThat(text.candidates()).containsExactly(List.of("Hello ", "world"));
        }
    }

    @Test
    void joinsLinesWithANewlineInTheFirstCandidate() {
        byte[] png = Fixtures.encode(Fixtures.text(900, 300, 44, "Hello world", "Second line"), "png");
        try (AttachmentReader reader = new TesseractReaders().open(Fixtures.settings(1))) {
            AttachmentText text = reader.read(
                    Fixtures.attachment("image/png", png), Instant.now().plusSeconds(60));
            assertThat(text.candidates().getFirst()).containsExactly("Hello ", "world\n", "Second ", "line");
            assertThat(text.candidates()).contains(List.of("Hello ", "world", "Second ", "line"));
        }
    }

    @Test
    void readsNothingFromABlankImage() {
        byte[] png = Fixtures.encode(Fixtures.text(400, 200, 40), "png");
        try (AttachmentReader reader = new TesseractReaders().open(Fixtures.settings(1))) {
            AttachmentText text = reader.read(
                    Fixtures.attachment("image/png", png), Instant.now().plusSeconds(60));
            assertThat(text.words()).isEmpty();
            assertThat(text.candidates()).containsExactly(List.of());
        }
    }

    @Test
    void refusesPdfBeforeDecodingItsPayload() {
        try (AttachmentReader reader = new TesseractReaders().open(Fixtures.settings(1))) {
            Fixtures.assertUnreadable(
                    () -> reader.read(
                            new Attachment("attachment", "application/pdf", "!"),
                            Instant.now().plusSeconds(60)),
                    Reason.UNREADABLE,
                    "PDF inspection is unavailable");
        }
    }

    @Test
    void refusesAnOrdinaryPdfBeforeParsing() {
        byte[] pdf = PdfFixtures.textPages(12, "Contact jane@example.com today");
        try (AttachmentReader reader = new TesseractReaders().open(Fixtures.settings(1))) {
            Fixtures.assertUnreadable(
                    () -> reader.read(
                            Fixtures.attachment("application/pdf", pdf),
                            Instant.now().plusSeconds(60)),
                    Reason.UNREADABLE,
                    "PDF inspection is unavailable");
        }
    }

    @Test
    void createsTheFontCacheFolderBeforeSettingIt() {
        assertThat(System.getProperty(FONT_CACHE)).isNull();
        TesseractReaders.useFontCache(temp);
        Path cache = Path.of(System.getProperty(FONT_CACHE));
        assertThat(cache).isDirectory();
        assertThat(cache.getParent()).isEqualTo(temp);
        assertThat(cache.getFileName().toString()).startsWith("fennas-pdfbox-");
    }

    @Test
    void keepsAFontCacheThatIsAlreadySet() {
        System.setProperty(FONT_CACHE, "somewhere");
        TesseractReaders.useFontCache(temp);
        assertThat(System.getProperty(FONT_CACHE)).isEqualTo("somewhere");
    }

    @Test
    void leavesTheFontCacheUnsetWhenItsFolderCannotBeMade() throws IOException {
        Path file = Files.write(temp.resolve("file"), new byte[] {1});
        assertThatCode(() -> TesseractReaders.useFontCache(file)).doesNotThrowAnyException();
        assertThat(System.getProperty(FONT_CACHE)).isNull();
    }

    @Test
    void explainsAFolderThatDoesNotAllowRunningCode() {
        UnsatisfiedLinkError error = new UnsatisfiedLinkError("x.so: failed to map segment from shared object");
        assertThat(TesseractReaders.explain(error, "/tmp/.javacpp").getMessage())
                .isEqualTo("Fennas could not load its OCR engine from /tmp/.javacpp, because that folder does not"
                        + " allow running code (it is probably mounted noexec)."
                        + " Start Java with -Dorg.bytedeco.javacpp.cachedir set to a folder that does");
    }

    @Test
    void explainsNoExecWhenTheNativeLoadErrorIsWrapped() {
        RuntimeException error = new RuntimeException(
                "Could not initialize the native library",
                new IllegalStateException(
                        "Could not load the native library",
                        new UnsatisfiedLinkError("x.so: failed to map segment from shared object")));

        assertThat(TesseractReaders.explain(error, "/tmp/.javacpp").getMessage())
                .isEqualTo("Fennas could not load its OCR engine from /tmp/.javacpp, because that folder does not"
                        + " allow running code (it is probably mounted noexec)."
                        + " Start Java with -Dorg.bytedeco.javacpp.cachedir set to a folder that does");
    }

    @Test
    void explainsAForbiddenMappingAsAFolderThatDoesNotAllowRunningCode() {
        UnsatisfiedLinkError error = new UnsatisfiedLinkError("Operation not permitted");
        assertThat(TesseractReaders.explain(error, "/tmp/.javacpp").getMessage())
                .startsWith("Fennas could not load its OCR engine from /tmp/.javacpp");
    }

    @Test
    void doesNotStartWhenTesseractCannotLoadItsLanguageData() throws IOException {
        Files.write(temp.resolve("eng.traineddata"), new byte[] {1, 2, 3});
        AttachmentSettings settings = new AttachmentSettings(1, 100, false, List.of("eng"), temp);
        assertThatThrownBy(() -> new TesseractReaders().open(settings))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Tesseract could not load the language data in " + temp);
    }

    @Test
    void explainsAnyOtherLoadFailureWithThePlatform() {
        UnsatisfiedLinkError error = new UnsatisfiedLinkError("no libjnitesseract");
        assertThat(TesseractReaders.explain(error, "/tmp/.javacpp").getMessage())
                .isEqualTo("Fennas could not load Tesseract on " + System.getProperty("os.name") + " "
                        + System.getProperty("os.arch") + ": no libjnitesseract");
    }
}
