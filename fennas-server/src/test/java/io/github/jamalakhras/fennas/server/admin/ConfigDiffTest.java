package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ConfigDiffTest {

    private static final Pattern HEADER = Pattern.compile("@@ -(\\d+),(\\d+) ");

    private static String numbered(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(n -> "line " + n + "\n").collect(Collectors.joining());
    }

    private static String replaced(String text, int number, String with) {
        return text.replace("line " + number + "\n", with + "\n");
    }

    private static String apply(String before, String diff) {
        List<String> old = before.lines().toList();
        List<String> result = new ArrayList<>();
        int position = 0;
        for (String line : diff.lines().toList()) {
            Matcher header = HEADER.matcher(line);
            if (header.lookingAt()) {
                int start = Integer.parseInt(header.group(1));
                int target = header.group(2).equals("0") ? start : start - 1;
                while (position < target) {
                    result.add(old.get(position++));
                }
            } else if (line.startsWith("+")) {
                result.add(line.substring(1));
            } else {
                position++;
                if (line.startsWith(" ")) {
                    result.add(line.substring(1));
                }
            }
        }
        while (position < old.size()) {
            result.add(old.get(position++));
        }
        return result.stream().map(line -> line + "\n").collect(Collectors.joining());
    }

    @Test
    void givesNothingForEqualTexts() {
        assertThat(ConfigDiff.of(numbered(10), numbered(10))).isEmpty();
    }

    @Test
    void showsOneChangedLineWithThreeLinesAroundIt() {
        String before = numbered(20);

        assertThat(ConfigDiff.of(before, replaced(before, 10, "ten"))).isEqualTo("""
                        @@ -7,7 +7,7 @@
                         line 7
                         line 8
                         line 9
                        -line 10
                        +ten
                         line 11
                         line 12
                         line 13
                        """);
    }

    @Test
    void showsALineAddedAtTheEnd() {
        assertThat(ConfigDiff.of(numbered(6), numbered(6) + "line 7\n")).isEqualTo("""
                        @@ -4,3 +4,4 @@
                         line 4
                         line 5
                         line 6
                        +line 7
                        """);
    }

    @Test
    void showsALineRemovedAtTheStart() {
        assertThat(ConfigDiff.of(numbered(4), numbered(4).replace("line 1\n", "")))
                .isEqualTo("""
                        @@ -1,4 +1,3 @@
                        -line 1
                         line 2
                         line 3
                         line 4
                        """);
    }

    @Test
    void cutsTwoHunksForChangesTwentyLinesApart() {
        String before = numbered(40);
        String after = replaced(replaced(before, 5, "five"), 25, "twenty-five");

        assertThat(ConfigDiff.of(before, after)).isEqualTo("""
                        @@ -2,7 +2,7 @@
                         line 2
                         line 3
                         line 4
                        -line 5
                        +five
                         line 6
                         line 7
                         line 8
                        @@ -22,7 +22,7 @@
                         line 22
                         line 23
                         line 24
                        -line 25
                        +twenty-five
                         line 26
                         line 27
                         line 28
                        """);
    }

    @Test
    void joinsChangesFourLinesApartIntoOneHunk() {
        String before = numbered(20);
        String after = replaced(replaced(before, 8, "eight"), 13, "thirteen");

        assertThat(ConfigDiff.of(before, after)).isEqualTo("""
                        @@ -5,12 +5,12 @@
                         line 5
                         line 6
                         line 7
                        -line 8
                        +eight
                         line 9
                         line 10
                         line 11
                         line 12
                        -line 13
                        +thirteen
                         line 14
                         line 15
                         line 16
                        """);
    }

    @Test
    void showsTextsOfOneLine() {
        assertThat(ConfigDiff.of("a\n", "b\n")).isEqualTo("""
                @@ -1,1 +1,1 @@
                -a
                +b
                """);
    }

    @Test
    void showsAWholeTextAddedToAnEmptyOne() {
        assertThat(ConfigDiff.of("", "a\nb\n")).isEqualTo("""
                @@ -0,0 +1,2 @@
                +a
                +b
                """);
    }

    @Test
    void treatsAHugeRemainderAsRemovedThenAdded() {
        String before =
                IntStream.range(0, 2100).mapToObj(n -> "old " + n + "\n").collect(Collectors.joining());
        String after = IntStream.range(0, 2100).mapToObj(n -> "new " + n + "\n").collect(Collectors.joining());

        String diff = ConfigDiff.of(before, after);

        assertThat(diff).startsWith("@@ -1,2100 +1,2100 @@\n-old 0\n-old 1\n");
        assertThat(diff.lines().filter(line -> line.startsWith("-")).count()).isEqualTo(2100);
        assertThat(apply(before, diff)).isEqualTo(after);
    }

    @Test
    void givesADiffThatTurnsBeforeIntoAfter() {
        String twelve = numbered(12);
        List<String[]> pairs = List.of(
                new String[] {"a\n", "b\n"},
                new String[] {"a\nb\nc\n", "a\nc\n"},
                new String[] {"a\nc\n", "a\nb\nc\n"},
                new String[] {"a\nb\nc\nd\ne\nf\ng\nh\n", "a\nb\nc\nd\nE\nf\ng\nh\n"},
                new String[] {twelve, replaced(twelve, 1, "one")},
                new String[] {twelve, replaced(twelve, 12, "twelve")},
                new String[] {twelve, twelve.replace("line 6\n", "").replace("line 7\n", "")},
                new String[] {twelve, twelve + "line 13\nline 14\n"},
                new String[] {"x\nx\nx\nx\n", "x\nx\n"},
                new String[] {"", "a\nb\nc\n"},
                new String[] {"a\nb\nc\n", ""},
                new String[] {"a\nb\nc\nd\n", "d\nc\nb\na\n"});

        for (String[] pair : pairs) {
            assertThat(apply(pair[0], ConfigDiff.of(pair[0], pair[1])))
                    .as(pair[0] + " -> " + pair[1])
                    .isEqualTo(pair[1]);
        }
    }
}
