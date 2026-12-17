package io.github.jamalakhras.fennas.providers;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ImageCoverMarginsTest {

    private static final Box VALUE = new Box(0, 10, 10, 20, 10);
    private static final Redactor.Match MATCH = new Redactor.Match(Detector.EMAIL, "a@example.test", 0, 0, false);

    private static Word word(Box box) {
        return new Word("synthetic", 0, box);
    }

    private static Box expanded(Box... neighbours) {
        var words = new ArrayList<Word>();
        words.add(word(VALUE));
        for (Box box : neighbours) {
            words.add(word(box));
        }
        return ImageCoverMargins.add(words, List.of(new Cover("[EMAIL_1]", List.of(VALUE))), List.of(MATCH))
                .getFirst()
                .boxes()
                .getFirst();
    }

    @Test
    void growsEachFreeVerticalEdgeAndKeepsTheHorizontalBounds() {
        assertThat(expanded()).isEqualTo(new Box(0, 10, 9, 20, 12));
        assertThat(ImageCoverMargins.add(
                        List.of(word(VALUE)), List.of(new Cover("[EMAIL_1]", List.of(VALUE))), List.of(MATCH)))
                .containsExactly(new Cover("[EMAIL_1]", List.of(new Box(0, 10, 9, 20, 12)), VALUE));
    }

    @Test
    void vetoesTheTopAndBottomIndependentlyUsingTheExistingRendererPadding() {
        assertThat(expanded(new Box(0, 10, 4, 20, 2))).isEqualTo(new Box(0, 10, 10, 20, 11));
        assertThat(expanded(new Box(0, 10, 24, 20, 2))).isEqualTo(new Box(0, 10, 9, 20, 11));
        assertThat(expanded(new Box(0, 10, 4, 20, 2), new Box(0, 10, 24, 20, 2)))
                .isEqualTo(VALUE);
    }

    @Test
    void includesTheTwoPixelHorizontalGuardButDoesNotBlockADistantWordOrAnotherPage() {
        assertThat(expanded(new Box(0, 33, 4, 2, 2))).isEqualTo(new Box(0, 10, 10, 20, 11));
        assertThat(expanded(new Box(0, 34, 4, 2, 2))).isEqualTo(new Box(0, 10, 9, 20, 12));
        assertThat(expanded(new Box(1, 10, 4, 20, 2))).isEqualTo(new Box(0, 10, 9, 20, 12));
    }

    @Test
    void doesNotIgnoreAnUnmatchedWordThatOverlapsTheMergedBox() {
        assertThat(expanded(new Box(0, 12, 9, 2, 2))).isEqualTo(new Box(0, 10, 10, 20, 11));
    }

    @Test
    void preservesLabelsAndMultipleCoversOfTheSameKind() {
        Box second = new Box(0, 10, 40, 20, 10);
        List<Cover> covers = List.of(new Cover("[EMAIL_1]", List.of(VALUE)), new Cover("[EMAIL_2]", List.of(second)));
        var other = new Redactor.Match(Detector.EMAIL, "b@example.test", 1, 1, false);
        assertThat(ImageCoverMargins.add(List.of(word(VALUE), word(second)), covers, List.of(MATCH, other)))
                .containsExactly(
                        new Cover("[EMAIL_1]", List.of(new Box(0, 10, 9, 20, 12)), VALUE),
                        new Cover("[EMAIL_2]", List.of(new Box(0, 10, 39, 20, 12)), second));
    }

    @Test
    void preservesAnExistingLabelAnchorWhetherOrNotTheMaskExpands() {
        Box anchor = new Box(0, 11, 11, 18, 8);
        Cover original = new Cover("[EMAIL_1]", List.of(VALUE), anchor);
        assertThat(ImageCoverMargins.add(List.of(word(VALUE)), List.of(original), List.of(MATCH)))
                .containsExactly(new Cover("[EMAIL_1]", List.of(new Box(0, 10, 9, 20, 12)), anchor));
        assertThat(ImageCoverMargins.add(
                        List.of(word(VALUE), word(new Box(0, 10, 4, 20, 2)), word(new Box(0, 10, 24, 20, 2))),
                        List.of(original),
                        List.of(MATCH)))
                .containsExactly(original);
    }

    @Test
    void keepsTheDefaultLabelLayoutWhenOnlyALaterMaskBoxExpands() {
        Box second = new Box(0, 10, 40, 20, 10);
        var spanning = new Redactor.Match(Detector.EMAIL, "a@example.test", 0, 1, false);
        Cover original = new Cover("[EMAIL_1]", List.of(VALUE, second));
        assertThat(ImageCoverMargins.add(
                        List.of(
                                word(VALUE),
                                word(second),
                                word(new Box(0, 10, 4, 20, 2)),
                                word(new Box(0, 10, 24, 20, 2))),
                        List.of(original),
                        List.of(spanning)))
                .containsExactly(new Cover("[EMAIL_1]", List.of(VALUE, new Box(0, 10, 39, 20, 12))));
    }

    @Test
    void keepsTheStockBoxesWithoutScanningWhenTheImageWouldExceedTheComparisonBudget() {
        List<Word> tooMany = new AbstractList<>() {
            @Override
            public Word get(int index) {
                throw new AssertionError("The fallback must not scan the word list");
            }

            @Override
            public int size() {
                return (1 << 18) + 1;
            }
        };
        List<Cover> covers = List.of(new Cover("[EMAIL_1]", List.of(VALUE), VALUE));
        assertThat(ImageCoverMargins.add(tooMany, covers, List.of(MATCH))).isSameAs(covers);
    }
}
