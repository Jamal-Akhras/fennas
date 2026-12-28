package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.Candidates.Source;
import io.github.jamalakhras.fennas.attachments.Candidates.Sourced;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CandidatesTest {

    private static List<String> joined(List<Sourced> words) {
        return Candidates.of(words).stream().map(Readings::joined).toList();
    }

    @Test
    void readsLookAlikesAsDigitsInADigitRun() {
        assertThat(joined(Readings.pixels("2223 @031 2200 3222"))).contains("2223 0031 2200 3222");
        assertThat(joined(Readings.pixels("4@00056655665556"))).contains("4000056655665556");
    }

    @Test
    void leavesARunWithMoreThanThreeLookAlikes() {
        assertThat(joined(Readings.pixels("2@@@ 12@4 5@78"))).containsExactly("2@@@ 12@4 5@78");
    }

    @Test
    void leavesAShortRun() {
        assertThat(joined(Readings.pixels("5@1"))).containsExactly("5@1");
    }

    @Test
    void neverTouchesAWordWithOtherLetters() {
        assertThat(joined(Readings.pixels("NL49 RABO @311 9284 75"))).contains("NL49 RABO 0311 9284 75");
        assertThat(joined(Readings.pixels("OK2O ab12 cd34 ef56"))).containsExactly("OK2O ab12 cd34 ef56");
    }

    @Test
    void readsAZeroInAnIbanBankCodeAsO() {
        assertThat(joined(Readings.pixels("NL49 RAB0 0311 9284 75"))).contains("NL49 RABO 0311 9284 75");
    }

    @Test
    void joinsBrokenLinesWithNothingAndWithASpace() {
        assertThat(joined(Readings.pixels("+44 20", "7946 0644")))
                .containsExactly("+44 20\n7946 0644", "+44 207946 0644", "+44 20 7946 0644");
    }

    @Test
    void removesUpToTwoSpacesInsideAKey() {
        List<List<String>> candidates = Candidates.of(Readings.pixels("xoxb-" + "6736 2195 -7Bw tail"));
        assertThat(candidates).contains(List.of("xoxb-6736", "2195", "-7Bw ", "tail"));
    }

    @Test
    void needsAKnownPrefixToRemoveSpaces() {
        assertThat(joined(Readings.pixels("hello world"))).containsExactly("hello world");
    }

    private static Sourced pixel(String text, double x, double width) {
        return new Sourced(new Word(text, 0, new Box(0, x, 10, width, 24)), Source.PIXELS);
    }

    @Test
    void coversBothOriginalWordsOfAnEmailSplitAtPunctuation() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.EMAIL));
        for (List<Sourced> words : List.of(
                List.of(pixel("desk@", 12, 54), pixel("example.org", 73, 120)),
                List.of(pixel("desk@example.", 12, 128), pixel("org", 149, 28)),
                List.of(pixel("qa.", 12, 26), pixel("desk@example.org", 48, 145)))) {
            assertThat(Candidates.of(words))
                    .anySatisfy(parts -> assertThat(redactor.matches(parts))
                            .singleElement()
                            .satisfies(match -> {
                                assertThat(match.first()).isZero();
                                assertThat(match.last()).isOne();
                            }));
        }
    }

    @Test
    void refusesAKeyWithASplitPrefixWithoutJoiningUnrelatedColumns() {
        Redactor redactor = new Redactor(Set.of(Detector.SECRET), Set.of());
        String tail = "_" + "z3F9".repeat(9);
        Sourced first = pixel("ghp", 10, 31);
        assertThat(joined(List.of(first, pixel(tail, 49, 350))))
                .anyMatch(candidate -> redactor.refuses(candidate).isPresent());
        assertThat(joined(List.of(first, pixel(tail, 94, 350))))
                .noneMatch(candidate -> redactor.refuses(candidate).isPresent());
    }

    @Test
    void onlyStitchesAdjacentWordsReadFromPixelsOnTheSameLineAndPage() {
        Sourced left = pixel("desk@", 5, 60);
        Word right = pixel("example.org", 69, 100).word();
        for (Sourced other : List.of(
                new Sourced(right, Source.TYPED),
                pixel("example.org", 98, 100),
                new Sourced(new Word(right.text(), 0, new Box(1, 69, 10, 100, 24)), Source.PIXELS),
                new Sourced(new Word(right.text(), 0, new Box(0, 69, 50, 100, 24)), Source.PIXELS))) {
            assertThat(joined(List.of(left, other))).doesNotContain("desk@example.org");
        }
        assertThat(joined(List.of(pixel("zone", 5, 40), pixel("desk@example.org", 50, 140))))
                .containsExactly("zone desk@example.org");
    }

    @Test
    void repairsAMisreadKeyPrefix() {
        assertThat(joined(Readings.pixels("Alza" + "x9Y2x9Y2"))).contains("AIza" + "x9Y2x9Y2");
        assertThat(joined(Readings.pixels("Xoxb-" + "1234abcd"))).contains("xoxb-" + "1234abcd");
        assertThat(joined(Readings.pixels("Sk-" + "1234abcd"))).contains("sk-" + "1234abcd");
        assertThat(joined(Readings.pixels("aSk-" + "1234abcd"))).containsExactly("aSk-" + "1234abcd");
        assertThat(joined(Readings.pixels("ask-12 34 56 78"))).containsExactly("ask-12 34 56 78");
    }

    @Test
    void composesAllFourInTheOrderOfTheStep() {
        assertThat(joined(Readings.pixels("Alza1234abcd 5678efgh", "tail")))
                .containsExactly(
                        "Alza1234abcd 5678efgh\ntail",
                        "Alza1234abcd 5678efghtail",
                        "Alza1234abcd 5678efgh tail",
                        "AIza1234abcd 5678efgh\ntail",
                        "AIza1234abcd5678efgh\ntail",
                        "AIza1234abcd5678efghtail",
                        "AIza1234abcd5678efgh tail");
    }

    @Test
    void dropsDuplicateCandidates() {
        assertThat(Candidates.of(Readings.pixels("plain text here"))).hasSize(1);
    }

    @Test
    void neverChangesTypedLines() {
        List<Sourced> words = Readings.then(
                Readings.typed("2223 @031 2200 3222", "Alza1234abcd 5678efgh"), Source.PIXELS, "2223 @031 2200 3222");
        List<List<String>> candidates = Candidates.of(words);
        assertThat(candidates).hasSizeGreaterThan(1);
        List<String> read = candidates.getFirst();
        for (List<String> candidate : candidates) {
            assertThat(candidate.subList(0, 6)).isEqualTo(read.subList(0, 6));
        }
        assertThat(read.get(3)).isEqualTo("3222\n");
    }

    @Test
    void keepsTypedLinesApartWhenOnlyTypedWordsExist() {
        assertThat(Candidates.of(Readings.typed("2223 @031", "2200 3222")))
                .containsExactly(List.of("2223 ", "@031\n", "2200 ", "3222"));
    }

    @Test
    void keepsOnePartPerWord() {
        List<Sourced> words = Readings.pixels("Alza1234abcd 5678efgh", "2223 @031 2200 3222", "tail");
        for (List<String> candidate : Candidates.of(words)) {
            assertThat(candidate).hasSize(words.size());
        }
    }

    @Test
    void boundsTheNumberOfCandidates() {
        List<Sourced> words = Readings.pixels(
                "Alza1234abcd 5678efgh", "NL49 RAB0 @311 9284 75", "2223 @031 2200 3222", "xoxb-1234 5678 tail");
        assertThat(Candidates.of(words)).hasSizeLessThanOrEqualTo(12).hasSizeGreaterThan(4);
    }

    @Test
    void readsNothingFromNoWords() {
        assertThat(Candidates.of(List.of())).containsExactly(List.of());
    }
}
