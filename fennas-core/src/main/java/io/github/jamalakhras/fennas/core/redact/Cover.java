package io.github.jamalakhras.fennas.core.redact;

import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Opaque regions for one value. A smaller labelBox preserves the label layout inside an expanded first region. */
public record Cover(String label, List<Box> boxes, @Nullable Box labelBox) {

    public Cover(String label, List<Box> boxes) {
        this(label, boxes, null);
    }

    public Cover {
        boxes = List.copyOf(boxes);
        if (labelBox != null && (boxes.isEmpty() || !contains(boxes.getFirst(), labelBox))) {
            throw new IllegalArgumentException("The label box must be inside the first cover box");
        }
    }

    private static boolean contains(Box outer, Box inner) {
        return inner.page() == outer.page()
                && inner.width() >= 0
                && inner.height() >= 0
                && inner.x() >= outer.x()
                && inner.y() >= outer.y()
                && inner.x() + inner.width() <= outer.x() + outer.width()
                && inner.y() + inner.height() <= outer.y() + outer.height();
    }
}
