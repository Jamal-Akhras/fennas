package io.github.jamalakhras.fennas.core.redact;

import java.util.List;

public record Cover(String label, List<AttachmentText.Box> boxes) {

    public Cover {
        boxes = List.copyOf(boxes);
    }
}
