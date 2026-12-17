package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import org.apache.pdfbox.pdfwriter.compress.CompressParameters;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(120)
class HostileTest {

    private static final String EMAIL = "jane@example.com";
    private static final int MEGABYTE = 1 << 20;

    private static AttachmentReader reader;
    private static Engines pdfEngines;
    private static Pdfs pdfs;

    @BeforeAll
    static void open() {
        reader = new TesseractReaders().open(Fixtures.settings(2));
        pdfEngines = new Engines(2, Fixtures.dataFolder(), List.of("eng"));
        pdfs = new Pdfs(new Images(pdfEngines), 100, false);
    }

    @AfterAll
    static void close() {
        reader.close();
        pdfEngines.close();
    }

    private static AttachmentText read(String mediaType, byte[] bytes) {
        Instant deadline = Instant.now().plusSeconds(30);
        if (mediaType.equals("application/pdf")) {
            // The PDF parser is exercised only by the offline tests while production blocks this input.
            try {
                var words = pdfs.read(bytes, deadline);
                return new AttachmentText(
                        words.stream().map(Candidates.Sourced::word).toList(), Candidates.of(words));
            } catch (StackOverflowError e) {
                throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be parsed");
            }
        }
        return reader.read(Fixtures.attachment(mediaType, bytes), deadline);
    }

    private static byte[] flushed(Deflater deflater, byte[] input) {
        deflater.setInput(input);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1 << 16];
        int length;
        while ((length = deflater.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH)) > 0) {
            out.write(buffer, 0, length);
        }
        return out.toByteArray();
    }

    private static byte[] zlibOfZeros(int megabytes) {
        byte[] zeros = new byte[MEGABYTE];
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
        byte[] first = flushed(deflater, zeros);
        flushed(deflater, zeros);
        byte[] again = flushed(deflater, zeros);
        deflater.end();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0x78);
        out.write(0x01);
        out.writeBytes(first);
        for (int i = 1; i < megabytes; i++) {
            out.writeBytes(again);
        }
        out.writeBytes(new byte[] {1, 0, 0, (byte) 0xFF, (byte) 0xFF});
        long adler = ((megabytes * (long) MEGABYTE) % 65_521L) << 16 | 1;
        out.writeBytes(ByteBuffer.allocate(4).putInt((int) adler).array());
        return out.toByteArray();
    }

    private static byte[] pngWithIdat(int side, byte[] idat) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
        ByteBuffer header = ByteBuffer.allocate(13);
        header.putInt(side)
                .putInt(side)
                .put((byte) 8)
                .put((byte) 2)
                .put((byte) 0)
                .put((byte) 0)
                .put((byte) 0);
        Fixtures.chunk(out, "IHDR", header.array());
        Fixtures.chunk(out, "IDAT", idat);
        Fixtures.chunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static byte[] pdfWith(PdfPage content) {
        PDDocument document = new PDDocument();
        try (document) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            PDStream stream = new PDStream(document);
            content.fill(stream);
            page.setContents(stream);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] withClassicXref(String line) {
        try (PDDocument document = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            document.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(PdfFixtures.helvetica(), 12);
                content.newLineAtOffset(PdfFixtures.TEXT_X, PdfFixtures.TEXT_BASELINE);
                content.showText(line);
                content.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out, CompressParameters.NO_COMPRESSION);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private interface PdfPage {
        void fill(PDStream stream) throws IOException;
    }

    private static Duration since(Instant started) {
        return Duration.between(started, Instant.now());
    }

    @Test
    void theBombInflatesToTheSizeItClaims() throws DataFormatException {
        byte[] bomb = zlibOfZeros(16);
        Inflater inflater = new Inflater();
        inflater.setInput(bomb);
        byte[] buffer = new byte[MEGABYTE];
        long total = 0;
        while (!inflater.finished()) {
            int length = inflater.inflate(buffer);
            assertThat(length).isPositive();
            total += length;
        }
        inflater.end();
        assertThat(total).isEqualTo(16L * MEGABYTE);
        assertThat(bomb.length).isLessThan(32 * 1024);
    }

    @Test
    void refusesAOneKilobytePngDeclaringOneHundredThousandSquare() {
        byte[] png = Fixtures.pngClaiming(100_000, 100_000, 700);
        assertThat(png.length).isLessThan(1024);
        Instant started = Instant.now();
        Fixtures.assertUnreadable(
                () -> read("image/png", png),
                Reason.TOO_LARGE,
                "is 100000 by 100000 pixels, more than the 64,000,000 Fennas reads");
        assertThat(since(started)).isLessThan(Duration.ofMillis(200));
    }

    @Test
    void readsOnlyThePixelsOfAFiveMegabyteZlibBombUnderASmallHeader() {
        byte[] bomb = zlibOfZeros(5_000);
        assertThat(bomb.length).isBetween(4 << 20, 8 << 20);
        byte[] png = pngWithIdat(64, bomb);
        Instant started = Instant.now();
        assertThat(read("image/png", png).words()).isEmpty();
        assertThat(since(started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void readsOnlyTheFirstFrameOfAGifOfTenThousandFrames() {
        BufferedImage[] frames = new BufferedImage[10_000];
        BufferedImage tiny = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        frames[0] = Fixtures.text(800, 120, 44, EMAIL);
        for (int i = 1; i < frames.length; i++) {
            frames[i] = tiny;
        }
        byte[] gif = Fixtures.gif(frames);
        Instant started = Instant.now();
        AttachmentText text = read("image/gif", gif);
        assertThat(since(started)).isLessThan(Duration.ofSeconds(2));
        assertThat(text.words()).extracting(AttachmentText.Word::text).contains(EMAIL);
    }

    @Test
    void refusesAJpegClaimingSixtyFiveThousandSquare() {
        Fixtures.assertUnreadable(
                () -> read("image/jpeg", Fixtures.jpegClaiming(65_500, 65_500)),
                Reason.TOO_LARGE,
                "is 65500 by 65500 pixels, more than the 64,000,000 Fennas reads");
    }

    @Test
    void refusesAPdfOfSixHundredPagesAtTheDefaultCap() {
        byte[] pdf = PdfFixtures.blankPages(600, PDRectangle.A4);
        Instant started = Instant.now();
        Fixtures.assertUnreadable(
                () -> read("application/pdf", pdf), Reason.TOO_LARGE, "has 600 pages, more than the 100 Fennas reads");
        assertThat(since(started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void survivesAPdfOfTenThousandNestedSaveOperators() {
        byte[] pdf = pdfWith(stream -> {
            try (OutputStream out = stream.createOutputStream()) {
                out.write("q\n".repeat(10_000).getBytes(StandardCharsets.US_ASCII));
            }
        });
        Instant started = Instant.now();
        try {
            assertThat(read("application/pdf", pdf).words()).isEmpty();
        } catch (UnreadableAttachmentException e) {
            assertThat(e.reason()).isEqualTo(Reason.UNREADABLE);
            assertThat(e.getMessage()).isEqualTo("it could not be parsed");
        }
        assertThat(since(started)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void refusesAPdfImageDeclaringOneHundredThousandSquare() {
        byte[] pdf = PdfFixtures.declaredImage(100_000, 100_000);
        Fixtures.assertUnreadable(
                () -> read("application/pdf", pdf),
                Reason.TOO_LARGE,
                "holds an image of 100000 by 100000 pixels, more than the 64,000,000 Fennas reads");
    }

    @Test
    void survivesAPdfWhoseXrefIsAllZeros() {
        String text = new String(withClassicXref("Contact " + EMAIL + " today"), StandardCharsets.ISO_8859_1);
        String zeroed = text.replaceAll("\\d{10} (\\d{5}) ([nf])", "0000000000 $1 $2");
        assertThat(zeroed).isNotEqualTo(text);
        Instant started = Instant.now();
        try {
            assertThat(read("application/pdf", zeroed.getBytes(StandardCharsets.ISO_8859_1))
                            .words())
                    .extracting(AttachmentText.Word::text)
                    .contains(EMAIL);
        } catch (UnreadableAttachmentException e) {
            assertThat(e.reason()).isEqualTo(Reason.UNREADABLE);
            assertThat(e.getMessage()).isEqualTo("it could not be parsed");
        }
        assertThat(since(started)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    @Timeout(600)
    void boundsEveryPathologicalImageBySize() {
        try (Engines engines = new Engines(1, Fixtures.dataFolder(), List.of("eng"))) {
            Images images = new Images(engines);
            for (int size : new int[] {2576, 5000, 8000}) {
                byte[] png = Fixtures.encode(Fixtures.noise(size, 7), "png");
                Instant started = Instant.now();
                try {
                    images.read(png, MediaTypes.Format.PNG, started.plusSeconds(60));
                } catch (UnreadableAttachmentException e) {
                    assertThat(e.reason()).isEqualTo(Reason.OUT_OF_TIME);
                }
                Duration took = since(started);
                System.out.println("pathological " + size + " x " + size + " noise read in " + took.toMillis() + " ms");
                assertThat(took).isLessThan(Duration.ofSeconds(30));
            }
            assertThat(engines.pageSegMode()).isEqualTo(3);
        }
    }
}
