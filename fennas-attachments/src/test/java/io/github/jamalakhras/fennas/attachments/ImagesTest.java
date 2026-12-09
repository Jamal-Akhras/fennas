package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.MediaTypes.Format;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteOrder;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ImagesTest {

    private static final String EMAIL = "jane@example.com";

    private static Engines engines;
    private static Images images;

    @BeforeAll
    static void open() {
        engines = new Engines(2, Fixtures.dataFolder(), List.of("eng"));
        images = new Images(engines);
        images.read(Fixtures.encode(Fixtures.text(300, 100, 30, "warm"), "png"), Format.PNG, soon());
    }

    @AfterAll
    static void close() {
        engines.close();
    }

    private static Instant soon() {
        return Instant.now().plusSeconds(60);
    }

    private static List<String> texts(List<Word> words) {
        return words.stream().map(Word::text).toList();
    }

    private static Word emailIn(List<Word> words) {
        return words.stream().filter(w -> w.text().equals(EMAIL)).findFirst().orElseThrow();
    }

    private static BufferedImage emailImage() {
        return Fixtures.text(800, 120, 44, EMAIL);
    }

    @Test
    void readsAnEmailInAPngScreenshot() {
        assertThat(texts(images.read(Fixtures.encode(emailImage(), "png"), Format.PNG, soon())))
                .contains(EMAIL);
    }

    @Test
    void readsAnEmailInAJpeg() {
        assertThat(texts(images.read(Fixtures.encode(emailImage(), "jpeg"), Format.JPEG, soon())))
                .contains(EMAIL);
    }

    @Test
    void readsAnEmailInAWebp() throws IOException {
        try (InputStream in = ImagesTest.class.getResourceAsStream("email.webp")) {
            byte[] webp = Objects.requireNonNull(in).readAllBytes();
            assertThat(texts(images.read(webp, Format.WEBP, soon()))).contains(EMAIL);
        }
    }

    @Test
    void readsAnEmailInTheFirstFrameOfAGif() {
        byte[] gif = Fixtures.gif(emailImage(), Fixtures.text(800, 120, 44, "other@example.org"));
        List<String> words = texts(images.read(gif, Format.GIF, soon()));
        assertThat(words).contains(EMAIL);
        assertThat(words).noneMatch(w -> w.contains("other"));
    }

    @Test
    void refusesAnImageWhoseHeaderClaimsTooManyPixels() {
        byte[] png = Fixtures.pngClaiming(100_000, 100_000, 150);
        assertThat(png.length).isLessThan(250);
        Instant started = Instant.now();
        Fixtures.assertUnreadable(
                () -> images.read(png, Format.PNG, soon()),
                Reason.TOO_LARGE,
                "is 100000 by 100000 pixels, more than the 64,000,000 Fennas reads");
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofMillis(200));
    }

    @Test
    void refusesAJpegClaiming65500By65500() {
        Fixtures.assertUnreadable(
                () -> images.read(Fixtures.jpegClaiming(65_500, 65_500), Format.JPEG, soon()),
                Reason.TOO_LARGE,
                "is 65500 by 65500 pixels, more than the 64,000,000 Fennas reads");
    }

    @Test
    void refusesAWebpWhoseCanvasIsTooLarge() {
        Fixtures.assertUnreadable(
                () -> images.read(Fixtures.webpCanvas(16_384, 16_384), Format.WEBP, soon()),
                Reason.TOO_LARGE,
                "is 16384 by 16384 pixels, more than the 64,000,000 Fennas reads");
    }

    @Test
    void readsOnlyTheRowsTheHeaderDeclares() {
        byte[] png = Fixtures.pngWithExtraData(64, 8 << 20);
        Instant started = Instant.now();
        assertThat(images.read(png, Format.PNG, soon())).isEmpty();
        assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void refusesATruncatedImage() {
        byte[] png = Fixtures.encode(emailImage(), "png");
        byte[] truncated = Arrays.copyOf(png, png.length / 2);
        Fixtures.assertUnreadable(
                () -> images.read(truncated, Format.PNG, soon()), Reason.UNREADABLE, "it could not be decoded");
    }

    @Test
    void readsTextOnATransparentPng() {
        byte[] png = Fixtures.encode(Fixtures.transparentText(800, 120, 44, EMAIL), "png");
        assertThat(texts(images.read(png, Format.PNG, soon()))).contains(EMAIL);
    }

    @Test
    void turnsAPictureUprightForEveryExifOrientation() {
        int[][] expected = {
            {1, 4, 2, 0, 0},
            {2, 4, 2, 3, 0},
            {3, 4, 2, 3, 1},
            {4, 4, 2, 0, 1},
            {5, 2, 4, 0, 0},
            {6, 2, 4, 1, 0},
            {7, 2, 4, 1, 3},
            {8, 2, 4, 0, 3}
        };
        for (int[] row : expected) {
            BufferedImage stored = new BufferedImage(4, 2, BufferedImage.TYPE_INT_RGB);
            for (int x = 0; x < 4; x++) {
                for (int y = 0; y < 2; y++) {
                    stored.setRGB(x, y, 0xFFFFFF);
                }
            }
            stored.setRGB(0, 0, 0xFF0000);
            BufferedImage upright = Images.upright(stored, row[0]);
            assertThat(upright.getWidth())
                    .as("width for orientation %d", row[0])
                    .isEqualTo(row[1]);
            assertThat(upright.getHeight())
                    .as("height for orientation %d", row[0])
                    .isEqualTo(row[2]);
            assertThat(upright.getRGB(row[3], row[4]) & 0xFFFFFF)
                    .as("red pixel for orientation %d", row[0])
                    .isEqualTo(0xFF0000);
        }
    }

    @Test
    void readsAPhotoTakenSideways() {
        BufferedImage upright = Fixtures.text(900, 150, 48, EMAIL);
        BufferedImage stored = Fixtures.turnedCounterClockwise(upright);
        assertThat(stored.getWidth()).isEqualTo(150);
        for (ByteOrder order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            byte[] jpeg = Fixtures.jpegWithOrientation(stored, 6, order);
            Box box = emailIn(images.read(jpeg, Format.JPEG, soon())).box();
            assertThat(box.width()).isGreaterThan(3 * box.height());
            assertThat(box.x() + box.width()).isLessThanOrEqualTo(900);
            assertThat(box.y() + box.height()).isLessThanOrEqualTo(150);
        }
    }

    @Test
    void decodesALargeImageAtHalfSizeAndReadsACopyOf2576() {
        BufferedImage large = Fixtures.text(6000, 1200, 100, EMAIL);
        try (SpyEngines spy = new SpyEngines()) {
            List<Word> words = new Images(spy).read(Fixtures.encode(large, "png"), Format.PNG, soon());
            assertThat(spy.seen.getWidth()).isEqualTo(2576);
            assertThat(spy.seen.getHeight()).isEqualTo(515);
            Box box = emailIn(words).box();
            assertThat(box.x() + box.width()).isLessThanOrEqualTo(3000);
            assertThat(box.y() + box.height()).isLessThanOrEqualTo(600);
        }
    }

    @Test
    void scalesBoxesBackToTheDecodedImage() {
        BufferedImage image = new BufferedImage(4000, 2000, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, 4000, 2000);
        graphics.setColor(Color.BLACK);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setFont(Fixtures.font(140));
        graphics.drawString(EMAIL, 600, 900);
        graphics.dispose();
        Rectangle drawn = Fixtures.font(140)
                .createGlyphVector(new FontRenderContext(null, true, false), EMAIL)
                .getPixelBounds(null, 600, 900);
        Box box = emailIn(images.read(Fixtures.encode(image, "png"), Format.PNG, soon()))
                .box();
        assertThat(box.x()).isLessThanOrEqualTo(drawn.x + 2).isGreaterThanOrEqualTo(drawn.x - 4);
        assertThat(box.y()).isLessThanOrEqualTo(drawn.y + 2).isGreaterThanOrEqualTo(drawn.y - 4);
        assertThat(box.x() + box.width())
                .isGreaterThanOrEqualTo(drawn.x + drawn.width - 2)
                .isLessThanOrEqualTo(drawn.x + drawn.width + 4);
        assertThat(box.y() + box.height())
                .isGreaterThanOrEqualTo(drawn.y + drawn.height - 2)
                .isLessThanOrEqualTo(drawn.y + drawn.height + 4);
    }

    @Test
    void readsASmallImageAtItsOwnSize() {
        try (SpyEngines spy = new SpyEngines()) {
            new Images(spy).read(Fixtures.encode(Fixtures.text(800, 600, 40, EMAIL), "png"), Format.PNG, soon());
            assertThat(spy.seen.getWidth()).isEqualTo(800);
            assertThat(spy.seen.getHeight()).isEqualTo(600);
        }
    }

    @Test
    void boundsAPathologicalImage() {
        for (int size : new int[] {5000, 2576}) {
            BufferedImage noise = Fixtures.noise(size, 7);
            Instant started = Instant.now();
            try {
                images.recognise(noise, started.plusMillis(100));
            } catch (UnreadableAttachmentException e) {
                assertThat(e.reason()).isEqualTo(Reason.OUT_OF_TIME);
            }
            Duration took = Duration.between(started, Instant.now());
            System.out.println("pathological " + size + " x " + size + " noise read in " + took.toMillis() + " ms");
            assertThat(took).isLessThan(Duration.ofSeconds(10));
        }
    }
}
