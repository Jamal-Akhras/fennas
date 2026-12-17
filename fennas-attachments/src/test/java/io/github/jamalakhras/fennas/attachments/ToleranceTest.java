package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.Candidates.Sourced;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ToleranceTest {

    private enum WordsTouched {
        ALL,
        PARTLY,
        NONE
    }

    private static final String SECRET_BODY = "a1B2".repeat(3);

    private static void pin(
            String name,
            Detector kind,
            List<Sourced> words,
            int firstValueWord,
            int lastValueWord,
            boolean fired,
            WordsTouched touched) {
        List<List<String>> candidates = Candidates.of(words);
        boolean didFire = candidates.stream()
                .anyMatch(candidate -> new Redactor(Set.of(kind), Set.of())
                        .check(Readings.joined(candidate))
                        .isPresent());
        int best = 0;
        for (List<String> candidate : candidates) {
            List<String> redacted = new Redactor(Set.of(), Set.of(kind)).redact(candidate);
            int count = 0;
            for (int i = firstValueWord; i <= lastValueWord; i++) {
                if (!redacted.get(i).equals(candidate.get(i))) {
                    count++;
                }
            }
            best = Math.max(best, count);
        }
        int total = lastValueWord - firstValueWord + 1;
        WordsTouched actual = best == total ? WordsTouched.ALL : best == 0 ? WordsTouched.NONE : WordsTouched.PARTLY;
        System.out.println("tolerance | " + name + " | candidates " + candidates.size() + " | fired " + didFire
                + " | words touched " + actual + " (" + best + " of " + total + ")");
        assertThat(didFire).as("fired: " + name).isEqualTo(fired);
        assertThat(actual).as("words touched: " + name).isEqualTo(touched);
    }

    @Test
    void readsACardWithASlashedZeroAsAt() {
        pin(
                "card with @ for a zero",
                Detector.CARD,
                Readings.pixels("2223 @031 2200 3222"),
                0,
                3,
                true,
                WordsTouched.ALL);
    }

    @Test
    void readsACardRunTogetherWithAnAt() {
        pin("card 4@00056655665556", Detector.CARD, Readings.pixels("4@00056655665556"), 0, 0, true, WordsTouched.ALL);
    }

    @Test
    void readsAnIbanWithAZeroForTheLetterO() {
        pin("IBAN with RAB0", Detector.IBAN, Readings.pixels("NL49 RAB0 0311 9284 75"), 0, 4, true, WordsTouched.ALL);
    }

    @Test
    void readsAPhoneNumberBrokenAcrossTwoLines() {
        pin(
                "phone across two lines",
                Detector.PHONE,
                Readings.pixels("+44 20", "7946 0644"),
                0,
                3,
                true,
                WordsTouched.ALL);
    }

    @Test
    void readsAKeyWhoseFirstLetterIsMisread() {
        String key = "Alza" + "x9Y2".repeat(8) + "abc";
        pin("Alza prefix", Detector.SECRET, Readings.pixels(key), 0, 0, true, WordsTouched.ALL);
        String slack = "Xoxb-" + "1234567890-" + "1234567890123-" + "aB3dE5fG7hJ9kL1mN3pQ5rS7";
        pin("Xoxb- prefix", Detector.SECRET, Readings.pixels(slack), 0, 0, true, WordsTouched.ALL);
    }

    @Test
    void readsAKeySplitBySpacesButLeavesTheEnd() {
        String line = "sk-proj-" + SECRET_BODY + " " + "c3D4".repeat(3) + " " + "e5F6".repeat(3) + " jN";
        pin(
                "key with spaces and jN left over",
                Detector.SECRET,
                Readings.pixels(line),
                0,
                3,
                true,
                WordsTouched.PARTLY);
    }

    @Test
    void readsAnEmailWithAStrayWordBeforeIt() {
        pin(
                "ines. moreau@example.org",
                Detector.EMAIL,
                Readings.pixels("ines. moreau@example.org"),
                0,
                1,
                true,
                WordsTouched.PARTLY);
    }

    @Test
    void missesAKeyWhoseZerosWereReadAsAt() {
        String wrapped = "sk-proj-" + "a1B2".repeat(2) + "@" + "c3D4".repeat(2);
        pin(
                "sk-proj key with @ inside",
                Detector.SECRET,
                Readings.pixels(wrapped, "tail"),
                0,
                0,
                false,
                WordsTouched.NONE);
        String fen = "fen_" + "aB3dE5fG7h" + "J@KQ" + "x9Y2".repeat(3);
        pin("fen_ key with @ inside", Detector.SECRET, Readings.pixels(fen), 0, 0, false, WordsTouched.NONE);
    }

    @Test
    void missesAnEmailWithASpaceAfterTheAt() {
        pin(
                "email with a space after @",
                Detector.EMAIL,
                Readings.pixels("accounts.payable@ example.net."),
                0,
                1,
                false,
                WordsTouched.NONE);
    }

    @Test
    void missesACardWhoseDigitsWereNotRead() {
        pin("card read as 5200 8", Detector.CARD, Readings.pixels("5200 8"), 0, 1, false, WordsTouched.NONE);
    }

    @Test
    void findsNoSecretInOrdinaryTextThatLooksRisky() {
        List<String> lines = List.of(
                "AKIA is the prefix of an access key ID",
                "ask-me-anything",
                "Sk-Line Pro 2026 settings",
                "XOXB-style tokens",
                "the sk- prefix is used by one vendor",
                "ghp_ is a prefix of a token",
                "Glpat- is not a token",
                "Fen_ is a name",
                "Alza is an online shop in Prague",
                "Tokens like AIza are shown in the docs",
                "Skip- ping lines is fine",
                "Order SK-2026 shipped",
                "Invoice 4B90 and 5O8 1l22 4B90",
                "Meeting at 10 o clock with Dana",
                "Version 5.2 1l 0O notes",
                "Section 12 of the Terms of Service",
                "Ask Me Anything session with the team",
                "Glpat is spelled with an I not an l",
                "Please remember to hydrate",
                "Totals are 1 200 300 and 4 500");
        for (String line : lines) {
            for (List<String> candidate : Candidates.of(Readings.pixels(line))) {
                assertThat(new Redactor(Set.of(Detector.SECRET), Set.of()).check(Readings.joined(candidate)))
                        .as(line)
                        .isEmpty();
            }
        }
    }

    @Test
    void checksAFiveKilobyteTextThroughEveryDetectorQuickly() {
        List<String> lines = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        while (text.length() < 5000) {
            String line = "Order " + text.length() + " shipped to the warehouse on Monday morning 2O26 l5 B2 contact";
            lines.add(line);
            text.append(line).append('\n');
        }
        List<Sourced> words = Readings.pixels(lines.toArray(String[]::new));
        Redactor redactor = new Redactor(Set.copyOf(Detector.BUILT_IN), Set.of());
        Instant started = Instant.now();
        List<List<String>> candidates = Candidates.of(words);
        Instant built = Instant.now();
        candidates.forEach(candidate -> redactor.check(Readings.joined(candidate)));
        Instant done = Instant.now();
        System.out.println("tolerance | 5 KB text | candidates " + candidates.size() + " | building "
                + Duration.between(started, built).toMillis() + " ms | detectors "
                + Duration.between(built, done).toMillis() + " ms");
        assertThat(Duration.between(started, done)).isLessThan(Duration.ofSeconds(2));
    }
}
