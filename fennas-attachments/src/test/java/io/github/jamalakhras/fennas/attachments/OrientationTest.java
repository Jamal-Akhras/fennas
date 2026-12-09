package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrientationTest {

    private static final BufferedImage IMAGE = Fixtures.text(100, 60, 20, "x");

    @Test
    void readsEachOrientationInBothByteOrders() {
        for (ByteOrder order : List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            for (int orientation : new int[] {1, 3, 6, 8}) {
                assertThat(Orientation.of(Fixtures.jpegWithOrientation(IMAGE, orientation, order)))
                        .isEqualTo(orientation);
            }
        }
    }

    @Test
    void takesAJpegWithoutExifAsUpright() {
        assertThat(Orientation.of(Fixtures.encode(IMAGE, "jpeg"))).isEqualTo(1);
    }

    @Test
    void takesATruncatedExifSegmentAsUpright() {
        byte[] jpeg = Fixtures.jpegWithOrientation(IMAGE, 6, ByteOrder.BIG_ENDIAN);
        assertThat(Orientation.of(Arrays.copyOf(jpeg, 20))).isEqualTo(1);
    }

    @Test
    void takesAnOrientationOutsideOneToEightAsUpright() {
        assertThat(Orientation.of(Fixtures.jpegWithOrientation(IMAGE, 9, ByteOrder.BIG_ENDIAN)))
                .isEqualTo(1);
    }

    @Test
    void takesBytesThatAreNotAJpegAsUpright() {
        assertThat(Orientation.of(new byte[] {1, 2, 3})).isEqualTo(1);
    }
}
