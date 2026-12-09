package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

final class Images {

    private static final int OCR_EDGE = 2576;

    private final Engines engines;

    Images(Engines engines) {
        this.engines = engines;
    }

    List<AttachmentText.Word> read(byte[] bytes, Instant deadline) {
        BufferedImage decoded;
        try {
            decoded = ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException | RuntimeException e) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be decoded");
        }
        if (decoded == null) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be decoded");
        }
        return recognise(decoded, deadline);
    }

    List<AttachmentText.Word> recognise(BufferedImage decoded, Instant deadline) {
        int width = decoded.getWidth();
        int height = decoded.getHeight();
        double r = Math.min(1.0, (double) OCR_EDGE / Math.max(width, height));
        int copyWidth = Math.max(1, (int) Math.round(width * r));
        int copyHeight = Math.max(1, (int) Math.round(height * r));
        BufferedImage copy = new BufferedImage(copyWidth, copyHeight, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D graphics = copy.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, copyWidth, copyHeight);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(decoded, 0, 0, copyWidth, copyHeight, null);
        graphics.dispose();
        List<AttachmentText.Word> words = new ArrayList<>();
        for (Engines.OcrWord word : engines.read(copy, deadline)) {
            int x = Math.max(0, (int) Math.floor(word.left() / r));
            int y = Math.max(0, (int) Math.floor(word.top() / r));
            int right = Math.min(width, (int) Math.ceil(word.right() / r));
            int bottom = Math.min(height, (int) Math.ceil(word.bottom() / r));
            words.add(new AttachmentText.Word(
                    word.text(), word.line(), new AttachmentText.Box(0, x, y, right - x, bottom - y)));
        }
        return words;
    }
}
