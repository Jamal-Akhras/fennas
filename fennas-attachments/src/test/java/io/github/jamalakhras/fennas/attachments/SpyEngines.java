package io.github.jamalakhras.fennas.attachments;

import java.awt.image.BufferedImage;
import java.time.Instant;
import java.util.List;

final class SpyEngines extends Engines {

    BufferedImage seen = new BufferedImage(1, 1, BufferedImage.TYPE_BYTE_GRAY);

    SpyEngines() {
        super(1, Fixtures.dataFolder(), List.of("eng"));
    }

    @Override
    List<OcrWord> read(BufferedImage gray, Instant deadline) {
        seen = gray;
        return super.read(gray, deadline);
    }
}
