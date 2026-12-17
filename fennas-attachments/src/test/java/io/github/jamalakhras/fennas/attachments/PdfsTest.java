package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.Candidates.Source;
import io.github.jamalakhras.fennas.attachments.Candidates.Sourced;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class PdfsTest {

    private static final String EMAIL = "jane@example.com";

    private static Engines engines;
    private static Images images;
    private static Pdfs pdfs;

    @BeforeAll
    static void open() {
        engines = new Engines(2, Fixtures.dataFolder(), List.of("eng"));
        images = new Images(engines);
        pdfs = new Pdfs(images, 100, false);
    }

    @AfterAll
    static void close() {
        engines.close();
    }

    private static Instant soon() {
        return Instant.now().plusSeconds(120);
    }

    private static Sourced find(List<Sourced> words, String text) {
        return words.stream()
                .filter(w -> w.word().text().equals(text))
                .findFirst()
                .orElseThrow();
    }

    private static List<String> texts(List<Sourced> words) {
        return words.stream().map(w -> w.word().text()).toList();
    }

    @Test
    void readsTheTextLayerWithItsPositions() {
        byte[] pdf = PdfFixtures.textPages(12, "first page here", "Contact " + EMAIL + " today");
        List<Sourced> words = pdfs.read(pdf, soon());
        Box box = find(words, EMAIL).word().box();
        double left = PdfFixtures.TEXT_X + PdfFixtures.width("Contact ", 12);
        double width = PdfFixtures.width(EMAIL, 12);
        assertThat(box.page()).isEqualTo(1);
        assertThat(box.x()).isCloseTo(left, org.assertj.core.data.Offset.offset(2.0));
        assertThat(box.width()).isCloseTo(width, org.assertj.core.data.Offset.offset(2.0));
        assertThat(box.y() + box.height())
                .isCloseTo(
                        PDRectangle.A4.getHeight() - PdfFixtures.TEXT_BASELINE,
                        org.assertj.core.data.Offset.offset(2.0));
        assertThat(box.y()).isLessThan(PDRectangle.A4.getHeight() - PdfFixtures.TEXT_BASELINE);
        assertThat(texts(words)).startsWith("first", "page", "here", "Contact");
    }

    @Test
    void readsTextInAnImageOnAPage() {
        List<Sourced> words = pdfs.read(PdfFixtures.imagePage(Fixtures.text(800, 120, 44, EMAIL)), soon());
        Box box = find(words, EMAIL).word().box();
        assertThat(box.page()).isZero();
        assertThat(box.x()).isBetween(50.0, 450.0);
        assertThat(box.y()).isBetween(180.0, 244.0);
    }

    @Test
    void readsAScannedPageWithOcr() {
        BufferedImage scan = Fixtures.text(1200, 1600, 60, "Scanned for " + EMAIL);
        assertThat(texts(pdfs.read(PdfFixtures.scannedPages(1, scan), soon()))).contains(EMAIL);
    }

    @Test
    void readsAPageWhoseFontHasNoUnicodeMapWithOcr() {
        List<Sourced> words = pdfs.read(PdfFixtures.fontMappedTo(EMAIL, "E000"), soon());
        assertThat(find(words, EMAIL).source()).isEqualTo(Source.PIXELS);
    }

    @Test
    void readsHiddenText() {
        List<Sourced> words = pdfs.read(PdfFixtures.hiddenText(), soon());
        assertThat(texts(words)).contains("white@example.com", "invisible@example.com", "covered@example.com");
        assertThat(find(words, "invisible@example.com").source()).isEqualTo(Source.TYPED);
    }

    @Test
    void readsAnnotationsFormFieldsBookmarksAndTheInformationDictionary() {
        List<Sourced> words = pdfs.read(PdfFixtures.withEverythingElse(), soon());
        double top = PDRectangle.A4.getHeight();
        Box field = find(words, "field@example.com").word().box();
        assertThat(field.page()).isZero();
        assertThat(field.x()).isCloseTo(150, org.assertj.core.data.Offset.offset(0.01));
        assertThat(field.y()).isCloseTo(top - 722, org.assertj.core.data.Offset.offset(0.01));
        assertThat(field.width()).isCloseTo(300, org.assertj.core.data.Offset.offset(0.01));
        assertThat(field.height()).isCloseTo(22, org.assertj.core.data.Offset.offset(0.01));
        Box note = find(words, "note@example.com").word().box();
        assertThat(note.page()).isZero();
        assertThat(note.x()).isCloseTo(300, org.assertj.core.data.Offset.offset(0.01));
        assertThat(note.height()).isCloseTo(20, org.assertj.core.data.Offset.offset(0.01));
        assertThat(note.y()).isCloseTo(top - 520, org.assertj.core.data.Offset.offset(0.01));
        for (String other : List.of("bookmark@example.com", "title@example.com")) {
            Sourced found = find(words, other);
            assertThat(found.source()).isEqualTo(Source.TYPED);
            assertThat(found.word().box()).isEqualTo(new Box(-1, 0, 0, 0, 0));
        }
        assertThat(find(words, "note@example.com").source()).isEqualTo(Source.TYPED);
        assertThat(find(words, "field@example.com").source()).isEqualTo(Source.TYPED);
    }

    @Test
    void missesAValueBehindAWrongFontMapUnlessEveryPageIsRead() {
        byte[] pdf = PdfFixtures.fontMappedTo(EMAIL + " ok", "0100");
        assertThat(texts(pdfs.read(pdf, soon()))).doesNotContain(EMAIL);
        assertThat(texts(new Pdfs(images, 100, true).read(pdf, soon()))).contains(EMAIL);
    }

    @Test
    void refusesMorePagesThanTheLimit() {
        byte[] pdf = PdfFixtures.blankPages(600, PDRectangle.A4);
        Instant started = Instant.now();
        Fixtures.assertUnreadable(
                () -> pdfs.read(pdf, soon()), Reason.TOO_LARGE, "has 600 pages, more than the 100 Fennas reads");
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void reads600TextPagesWhenAllowed() {
        String[] lines = new String[600];
        for (int i = 0; i < lines.length; i++) {
            lines[i] = "Page " + i + " mail " + EMAIL;
        }
        byte[] pdf = PdfFixtures.textPages(12, lines);
        Instant started = Instant.now();
        List<Sourced> words = new Pdfs(images, 600, false).read(pdf, soon());
        System.out.println("600 text pages read in "
                + Duration.between(started, Instant.now()).toMillis() + " ms");
        assertThat(words).filteredOn(w -> w.word().text().equals(EMAIL)).hasSize(600);
    }

    @Test
    void refusesAPasswordProtectedPdf() {
        byte[] pdf = PdfFixtures.protectedWith("user", "owner", "Contact " + EMAIL + " today");
        Fixtures.assertUnreadable(() -> pdfs.read(pdf, soon()), Reason.UNREADABLE, "it is protected by a password");
    }

    @Test
    void readsAPdfWithOnlyAnOwnerPassword() {
        byte[] pdf = PdfFixtures.protectedWith("", "owner", "Contact " + EMAIL + " today");
        assertThat(texts(pdfs.read(pdf, soon()))).contains(EMAIL);
    }

    @Test
    void readsOrRefusesAPdfWithABrokenXref() {
        byte[] pdf = PdfFixtures.withBrokenXref(PdfFixtures.textPages(12, "Contact " + EMAIL + " today"));
        try {
            assertThat(texts(pdfs.read(pdf, soon()))).contains(EMAIL);
        } catch (UnreadableAttachmentException e) {
            assertThat(e.reason()).isEqualTo(Reason.UNREADABLE);
            assertThat(e.getMessage()).isEqualTo("it could not be parsed");
        }
    }

    @Test
    void refusesAPdfThatIsNotOne() {
        byte[] pdf = "%PDF-1.7\nthis is not a document".getBytes(StandardCharsets.US_ASCII);
        Fixtures.assertUnreadable(() -> pdfs.read(pdf, soon()), Reason.UNREADABLE, "it could not be parsed");
    }

    @Test
    void skipsTinyImages() {
        byte[] pdf = PdfFixtures.tinyImages(5000);
        Instant started = Instant.now();
        pdfs.read(pdf, soon());
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void refusesAnEmbeddedImageWithTooManyPixels() {
        Fixtures.assertUnreadable(
                () -> pdfs.read(PdfFixtures.declaredImage(20_000, 20_000), soon()),
                Reason.TOO_LARGE,
                "holds an image of 20000 by 20000 pixels, more than the 64,000,000 Fennas reads");
    }

    @Test
    void readsASelfReferencingFormWithoutOverflowingTheStack() {
        assertThat(pdfs.read(PdfFixtures.selfReferencingForm(), soon())).isEmpty();
    }

    @Test
    void rendersAPageForOcrAtMost2576PixelsLong() {
        try (SpyEngines spy = new SpyEngines()) {
            Pdfs spied = new Pdfs(new Images(spy), 100, false);
            spied.read(PdfFixtures.blankPages(1, PDRectangle.A4), soon());
            assertThat(Math.max(spy.seen.getWidth(), spy.seen.getHeight())).isBetween(2575, 2576);
            spied.read(PdfFixtures.blankPages(1, new PDRectangle(216, 360)), soon());
            assertThat(spy.seen.getWidth()).isBetween(899, 900);
            assertThat(spy.seen.getHeight()).isBetween(1499, 1500);
        }
    }

    @Test
    void readsAScannedPageWithOneOcrCall() {
        try (SpyEngines spy = new SpyEngines()) {
            new Pdfs(new Images(spy), 100, false)
                    .read(PdfFixtures.scannedPages(1, Fixtures.text(1200, 1600, 60, "Scanned for " + EMAIL)), soon());
            assertThat(spy.reads).isEqualTo(1);
        }
    }

    @Test
    void readsAnImageOnAPageThatKeepsItsTextLayer() {
        byte[] pdf = PdfFixtures.textAndImagePage("Contact us at the office", Fixtures.text(800, 120, 44, EMAIL));
        try (SpyEngines spy = new SpyEngines()) {
            List<Sourced> words = new Pdfs(new Images(spy), 100, false).read(pdf, soon());
            assertThat(spy.reads).isEqualTo(1);
            assertThat(find(words, EMAIL).source()).isEqualTo(Source.PIXELS);
        }
    }

    @Test
    void refusesAnOversizeImageOnAPageReadWhole() {
        Fixtures.assertUnreadable(
                () -> new Pdfs(images, 100, true).read(PdfFixtures.declaredImage(20_000, 20_000), soon()),
                Reason.TOO_LARGE,
                "holds an image of 20000 by 20000 pixels, more than the 64,000,000 Fennas reads");
    }

    @Test
    void splitsWordsAtEveryRunOfSpaces() {
        List<Sourced> words = pdfs.read(PdfFixtures.textPages(12, "  Contact   " + EMAIL + " today  "), soon());
        assertThat(texts(words)).containsExactly("Contact", EMAIL, "today");
    }

    @Test
    void stopsWhenTheThreadIsInterrupted() {
        byte[] pdf = PdfFixtures.textPages(12, "Contact " + EMAIL + " today");
        Thread.currentThread().interrupt();
        try {
            Fixtures.assertUnreadable(() -> pdfs.read(pdf, soon()), Reason.OUT_OF_TIME, "ran out of time");
        } finally {
            assertThat(Thread.interrupted()).isTrue();
        }
    }

    @Test
    void marksTextLayerWordsAsTypedAndOcrWordsAsPixels() {
        assertThat(pdfs.read(PdfFixtures.textPages(12, "Contact " + EMAIL + " today"), soon()))
                .isNotEmpty()
                .allMatch(w -> w.source() == Source.TYPED);
        assertThat(pdfs.read(PdfFixtures.imagePage(Fixtures.text(800, 120, 44, EMAIL)), soon()))
                .isNotEmpty()
                .allMatch(w -> w.source() == Source.PIXELS);
    }

    @Test
    void stopsAtTheDeadline() {
        byte[] pdf = PdfFixtures.scannedPages(200, Fixtures.text(1200, 1600, 60, "Scanned for " + EMAIL));
        Pdfs every = new Pdfs(images, 600, true);
        Instant started = Instant.now();
        Fixtures.assertUnreadable(
                () -> every.read(pdf, started.plusMillis(500)), Reason.OUT_OF_TIME, "ran out of time");
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(5));
    }
}
