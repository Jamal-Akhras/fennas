package io.github.jamalakhras.fennas.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AcceptanceGeometryTest {

    @Test
    void detectionAndHalfAWordDoNotMeanTheWholeValueIsCovered() {
        assertThat(AcceptanceGeometry.measure(List.of(new Box(0, 0, 0, 10, 2)), List.of(new Box(0, 0, 0, 6, 2))))
                .isEqualTo(new AcceptanceGeometry.Score(true, false, true));
    }

    @Test
    void aUnionOfCoversCanHideAWrappedValueAndOverlapDoesNotInflateIt() {
        List<Box> expected = List.of(new Box(0, 0, 0, 10, 2), new Box(0, 0, 4, 6, 2));
        List<Box> firstLine = List.of(new Box(0, 0, 0, 6, 2), new Box(0, 4, 0, 6, 2));
        assertThat(AcceptanceGeometry.measure(expected, firstLine))
                .isEqualTo(new AcceptanceGeometry.Score(true, false, true));
        assertThat(AcceptanceGeometry.measure(
                        expected, List.of(firstLine.getFirst(), firstLine.getLast(), new Box(0, 0, 4, 6, 2))))
                .isEqualTo(new AcceptanceGeometry.Score(true, true, false));
    }

    @Test
    void aDuplicatePartialCoverOrTheRightCoordinatesOnAnotherPageCannotCompleteAValue() {
        Box partial = new Box(0, 0, 0, 6, 2);
        assertThat(AcceptanceGeometry.measure(
                        List.of(new Box(0, 0, 0, 10, 2)), List.of(partial, partial, new Box(1, 0, 0, 10, 2))))
                .isEqualTo(new AcceptanceGeometry.Score(true, false, true));
        assertThat(AcceptanceGeometry.measure(List.of(new Box(0, 0, 0, 10, 2)), List.of()))
                .isEqualTo(new AcceptanceGeometry.Score(false, false, false));
    }

    @Test
    void proposedCoversMayExtendBeyondTheCanvasWithoutInvalidatingTheMeasurement() {
        assertThat(AcceptanceGeometry.measure(List.of(new Box(0, 0, 0, 10, 2)), List.of(new Box(0, -2, -2, 14, 6))))
                .isEqualTo(new AcceptanceGeometry.Score(true, true, false));
    }

    @Test
    void readsIndependentRegionsOnlyForKnownValuesAndKeepsOldCorporaValid(@TempDir Path folder) throws Exception {
        Path file = folder.resolve("expected-boxes.tsv");
        String key = AcceptanceGeometry.key("development.png", "email", "synthetic@example.test");
        assertThat(AcceptanceGeometry.read(file, Set.of(key))).isEmpty();
        Files.writeString(file, key + "\t0\t10\t20\t12\t3\n" + key + "\t0\t10\t25\t6\t3\n");
        assertThat(AcceptanceGeometry.read(file, Set.of(key)).get(key))
                .containsExactly(new Box(0, 10, 20, 12, 3), new Box(0, 10, 25, 6, 3));
        assertThatThrownBy(() -> AcceptanceGeometry.read(file, Set.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no matching expected.tsv value");
    }

    @Test
    void invalidOrEmptyGeometryCannotProduceAVacuousSuccess() {
        assertThatThrownBy(() -> AcceptanceGeometry.measure(List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AcceptanceGeometry.measure(List.of(new Box(0, 0, 0, 0, 1)), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AcceptanceGeometry.measure(List.of(new Box(0, Double.NaN, 0, 1, 1)), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
