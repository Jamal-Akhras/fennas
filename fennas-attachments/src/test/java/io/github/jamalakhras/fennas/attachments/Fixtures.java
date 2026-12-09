package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;

final class Fixtures {

    private static final String FONT = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";

    private Fixtures() {}

    static AttachmentSettings settings(int threads) {
        return new AttachmentSettings(threads, 100, false, List.of("eng"), null);
    }

    static Path dataFolder() {
        return LanguageData.folder(
                settings(1), Fixtures.class.getResource("/io/github/jamalakhras/fennas/attachments/eng.traineddata"));
    }

    static Font font(float size) {
        try (InputStream in = PDFont.class.getResourceAsStream(FONT)) {
            return Font.createFont(Font.TRUETYPE_FONT, in).deriveFont(size);
        } catch (IOException | FontFormatException e) {
            throw new IllegalStateException(e);
        }
    }

    static BufferedImage text(int width, int height, float size, String... lines) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, width, height);
        graphics.setColor(Color.BLACK);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setFont(font(size));
        int y = (int) (size * 1.5f);
        for (String line : lines) {
            graphics.drawString(line, size, y);
            y += (int) (size * 1.6f);
        }
        graphics.dispose();
        return image;
    }

    static BufferedImage gray(BufferedImage image) {
        BufferedImage gray = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = gray.createGraphics();
        graphics.drawImage(image, 0, 0, null);
        graphics.dispose();
        return gray;
    }

    static byte[] encode(BufferedImage image, String format) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, format, out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    static Attachment attachment(String mediaType, byte[] bytes) {
        return new Attachment(
                "messages[0].content[1]", mediaType, Base64.getEncoder().encodeToString(bytes));
    }

    static void assertUnreadable(ThrowingCallable call, UnreadableAttachmentException.Reason reason, String detail) {
        assertThatThrownBy(call).isInstanceOfSatisfying(UnreadableAttachmentException.class, e -> {
            assertThat(e.reason()).isEqualTo(reason);
            assertThat(e.getMessage()).isEqualTo(detail);
        });
    }
}
