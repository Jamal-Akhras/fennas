package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;
import org.apache.pdfbox.pdmodel.font.PDFont;

final class Labels {

    private static final String FONT = "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf";
    private static final FontRenderContext MEASURE = new FontRenderContext(null, true, true);
    private static final int PADDING = 2;
    private static final int BORDER = 2;
    private static final Font LIBERATION = load();

    private Labels() {}

    static double shrink(int width, int height) {
        double longSide = Math.max(width, height);
        double shortSide = Math.min(width, height);
        return Math.min(
                Math.min(1.0, 1568 / longSide),
                Math.min(768 / shortSide, Math.sqrt(2_560_000.0 / ((double) width * height))));
    }

    static int minimumHeight(int width, int height) {
        return (int) Math.ceil(12 / shrink(width, height));
    }

    static void draw(Graphics2D graphics, int width, int height, Cover cover) {
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
        int minimum = minimumHeight(width, height);
        List<AttachmentText.Box> boxes = cover.boxes();
        for (int i = 0; i < boxes.size(); i++) {
            Rectangle area = padded(boxes.get(i), width, height);
            fill(graphics, area, Color.BLACK);
            if (i == 0) {
                AttachmentText.Box labelBox = cover.labelBox();
                Rectangle layout = labelBox == null ? area : padded(labelBox, width, height);
                float size = size(cover.label(), layout);
                if (size >= minimum) {
                    if (!area.equals(layout)) {
                        fill(graphics, area, Color.WHITE);
                        fill(graphics, layout, Color.BLACK);
                    }
                    drawLabelled(graphics, layout, cover.label(), size);
                }
            }
        }
    }

    private static float size(String label, Rectangle area) {
        double labelWidth = LIBERATION.getStringBounds(label, MEASURE).getWidth();
        return (float) Math.min(0.8 * area.height, 0.95 * area.width / labelWidth);
    }

    private static void drawLabelled(Graphics2D graphics, Rectangle area, String label, float size) {
        fill(
                graphics,
                new Rectangle(area.x + BORDER, area.y + BORDER, area.width - 2 * BORDER, area.height - 2 * BORDER),
                Color.WHITE);
        graphics.setColor(Color.BLACK);
        graphics.setFont(LIBERATION.deriveFont(size));
        FontMetrics metrics = graphics.getFontMetrics();
        int x = area.x + (area.width - metrics.stringWidth(label)) / 2;
        int baseline = area.y + (area.height - metrics.getHeight()) / 2 + metrics.getAscent();
        graphics.drawString(label, x, baseline);
    }

    private static void fill(Graphics2D graphics, Rectangle area, Color color) {
        graphics.setColor(color);
        graphics.fillRect(area.x, area.y, area.width, area.height);
    }

    private static Rectangle padded(AttachmentText.Box box, int width, int height) {
        int left = Math.max(0, (int) Math.floor(box.x()) - PADDING);
        int top = Math.max(0, (int) Math.floor(box.y()) - PADDING);
        int right = Math.min(width, (int) Math.ceil(box.x() + box.width()) + PADDING);
        int bottom = Math.min(height, (int) Math.ceil(box.y() + box.height()) + PADDING);
        return new Rectangle(left, top, Math.max(0, right - left), Math.max(0, bottom - top));
    }

    private static Font load() {
        try (InputStream in = PDFont.class.getResourceAsStream(FONT)) {
            return Font.createFont(Font.TRUETYPE_FONT, Objects.requireNonNull(in));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (FontFormatException e) {
            throw new IllegalStateException(e);
        }
    }
}
