package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.Pdfs.Source;
import io.github.jamalakhras.fennas.attachments.Pdfs.Sourced;
import java.util.List;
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
    void makesNoMoreThanElevenCandidates() {
        List<Sourced> words = Readings.pixels(
                "Alza1234abcd 5678efgh", "NL49 RAB0 @311 9284 75", "2223 @031 2200 3222", "xoxb-1234 5678 tail");
        assertThat(Candidates.of(words)).hasSizeLessThanOrEqualTo(11).hasSizeGreaterThan(4);
    }

    @Test
    void readsNothingFromNoWords() {
        assertThat(Candidates.of(List.of())).containsExactly(List.of());
    }
}
