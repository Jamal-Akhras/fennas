package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

final class Images {

    static final long MAX_PIXELS = 64_000_000L;
    static final int OCR_EDGE = 2576;
    private static final double MAX_DECODED_EDGE = 5152;

    private final Engines engines;

    Images(Engines engines) {
        this.engines = engines;
    }

    List<AttachmentText.Word> read(byte[] bytes, MediaTypes.Format format, Instant deadline) {
        return recognise(decode(bytes, format), deadline);
    }

    static Attachment cover(String path, byte[] bytes, MediaTypes.Format format, List<Cover> covers, Instant deadline) {
        checkTime(deadline);
        BufferedImage decoded = decode(bytes, format);
        checkTime(deadline);
        int width = decoded.getWidth();
        int height = decoded.getHeight();
        BufferedImage canvas = canvas(decoded);
        Graphics2D graphics = canvas.createGraphics();
        for (Cover cover : covers) {
            Labels.draw(graphics, width, height, cover);
        }
        graphics.dispose();
        boolean jpeg = format == MediaTypes.Format.JPEG;
        return new Attachment(
                path, jpeg ? "image/jpeg" : "image/png", Base64.getEncoder().encodeToString(encode(canvas, jpeg)));
    }

    private static BufferedImage canvas(BufferedImage decoded) {
        return switch (decoded.getType()) {
            case BufferedImage.TYPE_INT_RGB,
                    BufferedImage.TYPE_INT_ARGB,
                    BufferedImage.TYPE_3BYTE_BGR,
                    BufferedImage.TYPE_4BYTE_ABGR,
                    BufferedImage.TYPE_BYTE_GRAY -> decoded;
            default -> copy(decoded);
        };
    }

    private static BufferedImage copy(BufferedImage decoded) {
        BufferedImage copy = new BufferedImage(
                decoded.getWidth(),
                decoded.getHeight(),
                decoded.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = copy.createGraphics();
        graphics.drawImage(decoded, 0, 0, null);
        graphics.dispose();
        return copy;
    }

    private static byte[] encode(BufferedImage image, boolean jpeg) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriter writer =
                ImageIO.getImageWritersByFormatName(jpeg ? "jpeg" : "png").next();
        try (ImageOutputStream output = new MemoryCacheImageOutputStream(out)) {
            ImageWriteParam parameters = writer.getDefaultWriteParam();
            if (jpeg) {
                parameters.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                parameters.setCompressionQuality(0.92f);
            }
            writer.setOutput(output);
            writer.write(null, new IIOImage(image, null, null), parameters);
        } catch (IOException | RuntimeException e) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be covered");
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static void checkTime(Instant deadline) {
        if (Thread.currentThread().isInterrupted() || Instant.now().isAfter(deadline)) {
            throw new UnreadableAttachmentException(Reason.OUT_OF_TIME, "ran out of time");
        }
    }

    private static BufferedImage decode(byte[] bytes, MediaTypes.Format format) {
        try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers =
                    ImageIO.getImageReadersByFormatName(format.name().toLowerCase(Locale.ROOT));
            if (!readers.hasNext()) {
                throw undecodable();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if ((long) width * height > MAX_PIXELS) {
                    throw new UnreadableAttachmentException(
                            Reason.TOO_LARGE,
                            "is " + width + " by " + height + " pixels, more than the 64,000,000 Fennas reads");
                }
                int step = subsampling(width, height);
                ImageReadParam parameters = reader.getDefaultReadParam();
                parameters.setSourceSubsampling(step, step, 0, 0);
                BufferedImage image = reader.read(0, parameters);
                return format == MediaTypes.Format.JPEG ? upright(image, Orientation.of(bytes)) : image;
            } finally {
                reader.dispose();
            }
        } catch (UnreadableAttachmentException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw undecodable();
        }
    }

    static int subsampling(int width, int height) {
        return (int) Math.ceil(Math.max(width, height) / MAX_DECODED_EDGE);
    }

    private static UnreadableAttachmentException undecodable() {
        return new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be decoded");
    }

    static BufferedImage upright(BufferedImage image, int orientation) {
        if (orientation == 1) {
            return image;
        }
        int width = image.getWidth();
        int height = image.getHeight();
        boolean turned = orientation >= 5;
        BufferedImage result =
                new BufferedImage(turned ? height : width, turned ? width : height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = result.createGraphics();
        graphics.drawImage(image, transform(orientation, width, height), null);
        graphics.dispose();
        return result;
    }

    private static AffineTransform transform(int orientation, int width, int height) {
        return switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, width, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, width, height);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, height);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, height, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, height, width);
            default -> new AffineTransform(0, -1, 1, 0, 0, width);
        };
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
