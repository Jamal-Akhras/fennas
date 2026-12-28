package io.github.jamalakhras.fennas.providers;

import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.util.ArrayList;
import java.util.List;

/** Adds one vertical pixel only where the OCR word geometry leaves room for it. */
final class ImageCoverMargins {

    // Optional refinement: retain stock boxes rather than add unbounded box-by-word work.
    private static final long MAX_WORD_COMPARISONS = 1L << 18;
    private static final int RENDERER_PADDING = 2;
    private static final int NEIGHBOUR_GUARD = 2;

    private ImageCoverMargins() {}

    static List<Cover> add(List<Word> words, List<Cover> covers, List<Redactor.Match> matches) {
        long boxes = covers.stream().mapToLong(cover -> cover.boxes().size()).sum();
        if (boxes != 0 && words.size() > MAX_WORD_COMPARISONS / boxes) {
            return covers;
        }
        List<Cover> expanded = new ArrayList<>(covers.size());
        for (int i = 0; i < covers.size(); i++) {
            Cover cover = covers.get(i);
            Redactor.Match match = matches.get(i);
            List<Box> regions = new ArrayList<>(cover.boxes().size());
            for (Box box : cover.boxes()) {
                regions.add(expand(box, words, match.first(), match.last()));
            }
            var labelBox = cover.labelBox();
            if (labelBox == null
                    && !regions.isEmpty()
                    && !regions.getFirst().equals(cover.boxes().getFirst())) {
                labelBox = cover.boxes().getFirst();
            }
            expanded.add(new Cover(cover.label(), regions, labelBox));
        }
        return expanded;
    }

    private static Box expand(Box box, List<Word> words, int first, int last) {
        // Match the renderer's existing floor/ceil and two-pixel padding. Test only
        // the new bands, so this refinement cannot remove any existing coverage.
        double left = Math.floor(box.x()) - RENDERER_PADDING;
        double right = Math.ceil(box.x() + box.width()) + RENDERER_PADDING;
        double top = Math.floor(box.y()) - RENDERER_PADDING;
        double bottom = Math.ceil(box.y() + box.height()) + RENDERER_PADDING;
        boolean growTop = true;
        boolean growBottom = true;
        for (int i = 0; i < words.size(); i++) {
            if (i >= first && i <= last) {
                continue;
            }
            Box other = words.get(i).box();
            if (other.page() != box.page()
                    || other.x() - NEIGHBOUR_GUARD >= right
                    || other.x() + other.width() + NEIGHBOUR_GUARD <= left) {
                continue;
            }
            double otherTop = other.y() - NEIGHBOUR_GUARD;
            double otherBottom = other.y() + other.height() + NEIGHBOUR_GUARD;
            growTop &= otherTop >= top || otherBottom <= top - 1;
            growBottom &= otherTop >= bottom + 1 || otherBottom <= bottom;
            if (!growTop && !growBottom) {
                return box;
            }
        }
        int above = growTop ? 1 : 0;
        int below = growBottom ? 1 : 0;
        return new Box(box.page(), box.x(), box.y() - above, box.width(), box.height() + above + below);
    }
}
