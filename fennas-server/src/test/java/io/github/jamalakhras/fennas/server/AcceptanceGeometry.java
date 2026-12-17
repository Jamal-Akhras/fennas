package io.github.jamalakhras.fennas.server;

import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import java.awt.geom.Area;
import java.awt.geom.Rectangle2D;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Independent annotations for the opt-in acceptance measurement, never derived from OCR word boxes. */
final class AcceptanceGeometry {

    record Score(boolean detected, boolean fullyCovered, boolean partlyCovered) {}

    private AcceptanceGeometry() {}

    static String key(String file, String kind, String value) {
        return file + "\t" + kind + "\t" + value;
    }

    /**
     * Optional expected-boxes.tsv: file, kind, value, page, x, y, width, height. Coordinates use the decoded upright
     * canvas, after subsampling and orientation normalization; repeated keys describe one wrapped value. Missing
     * annotations are not measured geometry.
     */
    static Map<String, List<Box>> read(Path file, Set<String> expected) throws IOException {
        if (!Files.exists(file)) {
            return Map.of();
        }
        Map<String, List<Box>> boxes = new HashMap<>();
        int number = 0;
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            number++;
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] fields = line.split("\t", -1);
            if (fields.length != 8) {
                throw new IllegalArgumentException(file + ":" + number + ": expected eight tab-separated fields");
            }
            String key = key(fields[0].strip(), fields[1].strip(), fields[2].strip());
            if (!expected.contains(key)) {
                throw new IllegalArgumentException(file + ":" + number + ": no matching expected.tsv value");
            }
            Box box;
            try {
                box = new Box(
                        Integer.parseInt(fields[3]),
                        Double.parseDouble(fields[4]),
                        Double.parseDouble(fields[5]),
                        Double.parseDouble(fields[6]),
                        Double.parseDouble(fields[7]));
                validate(box, true);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException(file + ":" + number + ": invalid annotation geometry", e);
            }
            boxes.computeIfAbsent(key, ignored -> new ArrayList<>()).add(box);
        }
        Map<String, List<Box>> immutable = new HashMap<>();
        boxes.forEach((key, regions) -> immutable.put(key, List.copyOf(regions)));
        return Map.copyOf(immutable);
    }

    static Score measure(List<Box> expected, List<Box> covers) {
        if (expected.isEmpty()) {
            throw new IllegalArgumentException("Independent geometry must contain at least one region");
        }
        Map<Integer, Area> truth = regions(expected, true);
        Map<Integer, Area> painted = regions(covers, false);
        boolean detected = false;
        boolean complete = true;
        for (Map.Entry<Integer, Area> page : truth.entrySet()) {
            Area cover = painted.getOrDefault(page.getKey(), new Area());
            Area intersection = new Area(page.getValue());
            intersection.intersect(cover);
            detected |= !intersection.isEmpty();
            Area remainder = new Area(page.getValue());
            remainder.subtract(cover);
            complete &= remainder.isEmpty();
        }
        return new Score(detected, complete, detected && !complete);
    }

    private static Map<Integer, Area> regions(List<Box> boxes, boolean annotation) {
        Map<Integer, Area> regions = new HashMap<>();
        for (Box box : boxes) {
            validate(box, annotation);
            regions.computeIfAbsent(box.page(), ignored -> new Area())
                    .add(new Area(new Rectangle2D.Double(box.x(), box.y(), box.width(), box.height())));
        }
        return regions;
    }

    private static void validate(Box box, boolean annotation) {
        if (box.page() < 0
                || !Double.isFinite(box.x())
                || !Double.isFinite(box.y())
                || !Double.isFinite(box.width())
                || !Double.isFinite(box.height())
                || !Double.isFinite(box.x() + box.width())
                || !Double.isFinite(box.y() + box.height())
                || (annotation && (box.x() < 0 || box.y() < 0))
                || box.width() <= 0
                || box.height() <= 0) {
            throw new IllegalArgumentException(
                    "Geometry requires finite coordinates and positive sizes; annotations stay in the canvas");
        }
    }
}
