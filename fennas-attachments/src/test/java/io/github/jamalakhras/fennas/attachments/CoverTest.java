package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.MediaTypes.Format;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CoverTest {

    private static final String EMAIL = "jane@example.com";
    private static final String LABEL = "[EMAIL_1]";

    private static Engines engines;
    private static Images images;
    private static Reader reader;

    @BeforeAll
    static void open() {
        engines = new Engines(1, Fixtures.dataFolder(), List.of("eng"));
        images = new Images(engines);
        reader = new Reader(engines, images, new Pdfs(images, 100, false));
        images.read(Fixtures.encode(Fixtures.text(300, 100, 30, "warm"), "png"), Format.PNG, soon());
    }

    @AfterAll
    static void close() {
        engines.close();
    }

    private static Instant soon() {
        return Instant.now().plusSeconds(60);
    }

    private static Box emailBox(byte[] bytes, Format format) {
        return images.read(bytes, format, soon()).stream()
                .filter(word -> word.text().equals(EMAIL))
                .map(Word::box)
                .findFirst()
                .orElseThrow();
    }

    private static Attachment cover(String mediaType, byte[] bytes, Box box) {
        return reader.cover(Fixtures.attachment(mediaType, bytes), List.of(new Cover(LABEL, List.of(box))), soon());
    }

    private static byte[] bytes(Attachment attachment) {
        return Base64.getDecoder().decode(attachment.data());
    }

    private static BufferedImage decode(Attachment attachment) {
        try {
            return Objects.requireNonNull(ImageIO.read(new ByteArrayInputStream(bytes(attachment))));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int gray(BufferedImage image, int x, int y) {
        int rgb = image.getRGB(x, y);
        return (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF)) / 3;
    }

    @Test
    void coversTheValueSoItCannotBeReadAgain() {
        byte[] png = Fixtures.encode(Fixtures.text(800, 120, 44, EMAIL), "png");
        Attachment covered = cover("image/png", png, emailBox(png, Format.PNG));
        String again = images.read(bytes(covered), Format.PNG, soon()).stream()
                .map(Word::text)
                .reduce("", (all, word) -> all + " " + word);
        assertThat(again).doesNotContain(EMAIL).doesNotContain("jane").doesNotContain("example");
    }

    @Test
    void labelsABoxLegiblyAfterTheProviderShrinksTheImage() {
        double f = Labels.shrink(2796, 1290);
        int width = (int) Math.round(2796 * f);
        int height = (int) Math.round(1290 * f);
        try (SparseEngines sparse = new SparseEngines()) {
            Images sparseImages = new Images(sparse);
            for (int size : new int[] {32, 48, 72}) {
                byte[] png = Fixtures.encode(Fixtures.text(2796, 1290, size, EMAIL), "png");
                BufferedImage covered = decode(cover("image/png", png, emailBox(png, Format.PNG)));
                BufferedImage shrunk = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = shrunk.createGraphics();
                graphics.setRenderingHint(
                        RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(covered, 0, 0, width, height, null);
                graphics.dispose();
                List<String> read = sparseImages.recognise(shrunk, soon()).stream()
                        .map(Word::text)
                        .toList();
                assertThat(read).as("read at %d px", size).contains(LABEL);
            }
        }
    }

    @Test
    void writesJpegForJpegAndPngForTheRest() throws IOException {
        BufferedImage picture = Fixtures.text(400, 120, 30, EMAIL);
        byte[] webp;
        try (InputStream in = CoverTest.class.getResourceAsStream("email.webp")) {
            webp = Objects.requireNonNull(in).readAllBytes();
        }
        Box box = new Box(0, 20, 20, 150, 30);
        Object[][] cases = {
            {"image/jpeg", Fixtures.encode(picture, "jpeg"), "image/jpeg", Format.JPEG},
            {"image/png", Fixtures.encode(picture, "png"), "image/png", Format.PNG},
            {"image/gif", Fixtures.gif(picture), "image/png", Format.PNG},
            {"image/webp", webp, "image/png", Format.PNG}
        };
        for (Object[] row : cases) {
            Attachment covered = cover((String) row[0], (byte[]) row[1], box);
            assertThat(covered.mediaType()).as("media type for %s", row[0]).isEqualTo(row[2]);
            assertThat(MediaTypes.format(covered.mediaType(), bytes(covered))).isEqualTo(row[3]);
            assertThat(decode(covered).getWidth()).isPositive();
            assertThat(covered.path()).isEqualTo("messages[0].content[1]");
        }
    }

    @Test
    void keepsAGrayPictureGrayAndChangesNothingOutsideTheBox() {
        BufferedImage picture = Fixtures.gray(Fixtures.text(400, 120, 30, EMAIL));
        BufferedImage covered =
                decode(cover("image/png", Fixtures.encode(picture, "png"), new Box(0, 200, 60, 150, 40)));
        int changed = 0;
        for (int y = 0; y < 120; y++) {
            for (int x = 0; x < 400; x++) {
                boolean outside = x < 198 || x >= 352 || y < 58 || y >= 102;
                if (outside && covered.getRGB(x, y) != picture.getRGB(x, y)) {
                    changed++;
                }
            }
        }
        assertThat(covered.getType()).isEqualTo(BufferedImage.TYPE_BYTE_GRAY);
        assertThat(changed).isZero();
        assertThat(gray(covered, 198, 80)).isLessThan(40);
    }

    @Test
    void dropsMetadata() {
        BufferedImage picture = Fixtures.text(400, 120, 30, EMAIL);
        Box box = new Box(0, 20, 20, 150, 30);
        byte[] jpeg = Fixtures.jpegWithExifTag(picture, 0x8825, 1, ByteOrder.BIG_ENDIAN);
        assertThat(jpegMarkers(jpeg)).contains(0xE1);
        assertThat(jpegMarkers(bytes(cover("image/jpeg", jpeg, box)))).doesNotContain(0xE1);

        byte[] png = withTextChunk(Fixtures.encode(picture, "png"));
        assertThat(pngChunks(png)).contains("tEXt");
        assertThat(pngChunks(bytes(cover("image/png", png, box))))
                .doesNotContain("tEXt", "iTXt", "zTXt", "eXIf", "tIME");
    }

    @Test
    void drawsTheSameBytesTwice() {
        BufferedImage picture = Fixtures.text(400, 120, 30, EMAIL);
        Box box = new Box(0, 20, 20, 150, 30);
        for (String format : List.of("jpeg", "png")) {
            byte[] bytes = Fixtures.encode(picture, format);
            String mediaType = "image/" + format;
            assertThat(cover(mediaType, bytes, box)).isEqualTo(cover(mediaType, bytes, box));
        }
    }

    @Test
    void coversARotatedPhotoWhereItWasRead() {
        BufferedImage upright = Fixtures.text(900, 150, 48, EMAIL);
        byte[] jpeg = Fixtures.jpegWithOrientation(Fixtures.turnedCounterClockwise(upright), 6, ByteOrder.BIG_ENDIAN);
        Box box = emailBox(jpeg, Format.JPEG);
        Attachment covered = cover("image/jpeg", jpeg, box);
        BufferedImage image = decode(covered);
        assertThat(image.getWidth()).isEqualTo(900);
        assertThat(image.getHeight()).isEqualTo(150);
        int corner = (int) Math.floor(box.x()) - 2;
        int top = (int) Math.floor(box.y()) - 2;
        assertThat(gray(image, corner + 1, top + 1)).isLessThan(80);
        assertThat(gray(image, corner - 3, top - 3)).isGreaterThan(200);
        assertThat(images.read(bytes(covered), Format.JPEG, soon()).stream().map(Word::text))
                .doesNotContain(EMAIL);
    }

    @Test
    void drawsOnTheDecodedImageNotTheOcrCopy() {
        BufferedImage picture = Fixtures.text(4000, 2000, 60, EMAIL);
        byte[] png = Fixtures.encode(picture, "png");
        Box box = emailBox(png, Format.PNG);
        BufferedImage image = decode(cover("image/png", png, box));
        assertThat(image.getWidth()).isEqualTo(4000);
        assertThat(image.getHeight()).isEqualTo(2000);

        int minX = 4000;
        int minY = 2000;
        int maxX = 0;
        int maxY = 0;
        for (int x = 0; x < 4000; x++) {
            for (int y = 0; y < 2000; y++) {
                if (gray(picture, x, y) < 128) {
                    minX = Math.min(minX, x);
                    minY = Math.min(minY, y);
                    maxX = Math.max(maxX, x);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        assertThat(box.x()).isLessThanOrEqualTo(minX);
        assertThat(box.y()).isLessThanOrEqualTo(minY);
        assertThat(box.x() + box.width()).isGreaterThanOrEqualTo(maxX + 1);
        assertThat(box.y() + box.height()).isGreaterThanOrEqualTo(maxY + 1);

        int left = (int) Math.floor(box.x()) - 2;
        int top = (int) Math.floor(box.y()) - 2;
        int right = (int) Math.ceil(box.x() + box.width()) + 2;
        int bottom = (int) Math.ceil(box.y() + box.height()) + 2;
        assertThat(gray(image, left + 1, top + 1)).isZero();
        assertThat(gray(image, right - 2, bottom - 2)).isZero();
        assertThat(gray(image, left - 1, top - 1)).isEqualTo(255);
        assertThat(gray(image, right + 1, bottom + 1)).isEqualTo(255);
    }

    @Test
    void refusesAnImageTooLargeToDecode() {
        Attachment huge = Fixtures.attachment("image/png", Fixtures.pngClaiming(9000, 9000, 10));
        Fixtures.assertUnreadable(
                () -> reader.cover(huge, List.of(new Cover(LABEL, List.of(new Box(0, 1, 1, 5, 5)))), soon()),
                Reason.TOO_LARGE,
                "is 9000 by 9000 pixels, more than the 64,000,000 Fennas reads");
    }

    @Test
    void stopsWhenTheTimeIsUp() {
        Attachment picture =
                Fixtures.attachment("image/png", Fixtures.encode(Fixtures.text(400, 120, 30, EMAIL), "png"));
        Fixtures.assertUnreadable(
                () -> reader.cover(
                        picture,
                        List.of(new Cover(LABEL, List.of(new Box(0, 1, 1, 5, 5)))),
                        Instant.now().minusSeconds(1)),
                Reason.OUT_OF_TIME,
                "ran out of time");
    }

    @Test
    void cannotCoverAPdfYet() {
        Attachment pdf = Fixtures.attachment("application/pdf", "%PDF-1.4".getBytes(StandardCharsets.US_ASCII));
        Fixtures.assertUnreadable(
                () -> reader.cover(pdf, List.of(new Cover(LABEL, List.of(new Box(0, 1, 1, 5, 5)))), soon()),
                Reason.UNREADABLE,
                "it could not be covered");
    }

    private static List<Integer> jpegMarkers(byte[] jpeg) {
        List<Integer> markers = new ArrayList<>();
        ByteBuffer buffer = ByteBuffer.wrap(jpeg);
        int at = 2;
        while ((buffer.get(at) & 0xFF) == 0xFF) {
            int marker = buffer.get(at + 1) & 0xFF;
            markers.add(marker);
            if (marker == 0xDA) {
                break;
            }
            at += 2 + (buffer.getShort(at + 2) & 0xFFFF);
        }
        return markers;
    }

    private static List<String> pngChunks(byte[] png) {
        List<String> types = new ArrayList<>();
        ByteBuffer buffer = ByteBuffer.wrap(png);
        int at = 8;
        while (at < png.length) {
            int length = buffer.getInt(at);
            types.add(new String(png, at + 4, 4, StandardCharsets.US_ASCII));
            at += 12 + length;
        }
        return types;
    }

    private static byte[] withTextChunk(byte[] png) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int afterHeader = 8 + 12 + 13;
        out.write(png, 0, afterHeader);
        Fixtures.chunk(out, "tEXt", "Comment\0made at home".getBytes(StandardCharsets.ISO_8859_1));
        out.write(png, afterHeader, png.length - afterHeader);
        return out.toByteArray();
    }
}
