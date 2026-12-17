package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.Cover;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.List;
import org.junit.jupiter.api.Test;

class LabelsTest {

    private static final int BACKGROUND = 0xC83C3C;

    @Test
    void shrinksAScreenshotTo1568OnItsLongSide() {
        assertThat(Labels.shrink(2796, 1290)).isCloseTo(0.5608, within(0.0001));
        assertThat(Labels.minimumHeight(2796, 1290)).isEqualTo(22);
    }

    @Test
    void shrinksAFullHdImageByItsShortSide() {
        assertThat(Labels.shrink(1920, 1080)).isCloseTo(0.7111, within(0.0001));
        assertThat(Labels.minimumHeight(1920, 1080)).isEqualTo(17);
    }

    @Test
    void doesNotShrinkASmallImage() {
        assertThat(Labels.shrink(800, 600)).isEqualTo(1.0);
        assertThat(Labels.minimumHeight(800, 600)).isEqualTo(12);
    }

    @Test
    void shrinksAHugeImageHard() {
        assertThat(Labels.shrink(8000, 8000)).isCloseTo(0.096, within(0.0001));
        assertThat(Labels.minimumHeight(8000, 8000)).isEqualTo(125);
    }

    @Test
    void drawsALabelBlackOnWhiteWithABorder() {
        BufferedImage image = background(800, 600);
        draw(image, new Cover("[EMAIL_1]", List.of(new Box(0, 100, 100, 200, 40))));
        assertThat(rgb(image, 98, 98)).isEqualTo(0x000000);
        assertThat(rgb(image, 99, 99)).isEqualTo(0x000000);
        assertThat(rgb(image, 301, 141)).isEqualTo(0x000000);
        assertThat(rgb(image, 100, 100)).isEqualTo(0xFFFFFF);
        assertThat(rgb(image, 299, 139)).isEqualTo(0xFFFFFF);
        assertThat(rgb(image, 97, 97)).isEqualTo(BACKGROUND);
        assertThat(rgb(image, 303, 143)).isEqualTo(BACKGROUND);
        assertThat(count(image, 102, 102, 297, 137, 0x000000)).isGreaterThan(100);
    }

    @Test
    void drawsASolidBlackBoxWhenTheLabelWouldBeTooSmall() {
        BufferedImage image = background(6000, 3000);
        assertThat(Labels.minimumHeight(6000, 3000)).isEqualTo(47);
        draw(image, new Cover("[EMAIL_1]", List.of(new Box(0, 100, 100, 200, 40))));
        assertThat(count(image, 98, 98, 302, 142, 0x000000)).isEqualTo(204 * 44);
        assertThat(rgb(image, 97, 97)).isEqualTo(BACKGROUND);
        assertThat(rgb(image, 302, 142)).isEqualTo(BACKGROUND);
    }

    @Test
    void fillsTheOtherBoxesOfACoverBlack() {
        BufferedImage image = background(800, 600);
        draw(image, new Cover("[EMAIL_1]", List.of(new Box(0, 100, 100, 200, 40), new Box(0, 100, 200, 200, 40))));
        assertThat(count(image, 98, 198, 302, 242, 0x000000)).isEqualTo(204 * 44);
    }

    @Test
    void addsAnOpaqueMarginWithoutChangingAnyPixelOfTheOriginalLabel() {
        Box value = new Box(0, 30, 40, 145, 23);
        BufferedImage original = background(240, 100);
        draw(original, new Cover("[EMAIL_1]", List.of(value)));
        BufferedImage expanded = background(240, 100);
        draw(expanded, new Cover("[EMAIL_1]", List.of(new Box(0, 30, 39, 145, 24)), value));

        assertThat(expanded.getRGB(28, 38, 149, 27, null, 0, 149))
                .isEqualTo(original.getRGB(28, 38, 149, 27, null, 0, 149));
        assertThat(count(expanded, 28, 37, 177, 38, 0xFFFFFF)).isEqualTo(149);
        assertThat(rgb(expanded, 30, 36)).isEqualTo(BACKGROUND);
        assertThat(rgb(expanded, 30, 65)).isEqualTo(BACKGROUND);
    }

    @Test
    void coversBothNewEdgesWithOpaqueWhiteAndKeepsTheOriginalTagRaster() {
        Box value = new Box(0, 30, 40, 145, 23);
        BufferedImage original = background(240, 100);
        draw(original, new Cover("[EMAIL_1]", List.of(value)));
        BufferedImage image = new BufferedImage(240, 100, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(200, 60, 60, 80));
        graphics.fillRect(0, 0, 240, 100);
        graphics.dispose();
        draw(image, new Cover("[EMAIL_1]", List.of(new Box(0, 30, 39, 145, 25)), value));

        assertThat(image.getRGB(28, 38, 149, 27, null, 0, 149))
                .isEqualTo(original.getRGB(28, 38, 149, 27, null, 0, 149));
        for (int x = 28; x < 177; x++) {
            assertThat(image.getRGB(x, 37)).isEqualTo(0xFFFFFFFF);
            assertThat(image.getRGB(x, 65)).isEqualTo(0xFFFFFFFF);
        }
        assertThat(image.getRGB(30, 36) >>> 24).isLessThan(255);
        assertThat(image.getRGB(30, 66) >>> 24).isLessThan(255);
    }

    @Test
    void aLightMarginOnTheFirstTagLeavesTheOtherMaskBoxesBlack() {
        BufferedImage image = background(240, 160);
        Box value = new Box(0, 30, 40, 145, 23);
        draw(image, new Cover("[EMAIL_1]", List.of(new Box(0, 30, 39, 145, 25), new Box(0, 30, 90, 145, 23)), value));
        assertThat(count(image, 28, 37, 177, 38, 0xFFFFFF)).isEqualTo(149);
        assertThat(count(image, 28, 88, 177, 115, 0x000000)).isEqualTo(149 * 27);
    }

    @Test
    void aLargerCoverDoesNotTurnATooSmallLabelIntoText() {
        BufferedImage image = background(240, 100);
        Box value = new Box(0, 30, 40, 145, 10);
        draw(image, new Cover("[EMAIL_1]", List.of(new Box(0, 30, 39, 145, 12)), value));
        assertThat(count(image, 28, 37, 177, 53, 0x000000)).isEqualTo(149 * 16);
    }

    @Test
    void clipsABoxToTheImage() {
        BufferedImage image = background(100, 100);
        draw(image, new Cover("[EMAIL_1]", List.of(new Box(0, -20, 80, 300, 40))));
        assertThat(rgb(image, 0, 99)).isEqualTo(0x000000);
        assertThat(rgb(image, 99, 99)).isEqualTo(0x000000);
        assertThat(rgb(image, 50, 77)).isEqualTo(BACKGROUND);
    }

    private static BufferedImage background(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(new Color(BACKGROUND));
        graphics.fillRect(0, 0, width, height);
        graphics.dispose();
        return image;
    }

    private static void draw(BufferedImage image, Cover cover) {
        Graphics2D graphics = image.createGraphics();
        Labels.draw(graphics, image.getWidth(), image.getHeight(), cover);
        graphics.dispose();
    }

    private static int rgb(BufferedImage image, int x, int y) {
        return image.getRGB(x, y) & 0xFFFFFF;
    }

    private static int count(BufferedImage image, int left, int top, int right, int bottom, int colour) {
        int count = 0;
        for (int x = left; x < right; x++) {
            for (int y = top; y < bottom; y++) {
                if (rgb(image, x, y) == colour) {
                    count++;
                }
            }
        }
        return count;
    }
}
