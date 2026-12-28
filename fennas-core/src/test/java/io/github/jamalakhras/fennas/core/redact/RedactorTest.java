package io.github.jamalakhras.fennas.core.redact;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RedactorTest {

    private static final Set<Detector> ALL = Set.copyOf(Detector.BUILT_IN);

    @Test
    void replacesEachValueWithANumberedPlaceholder() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        String redacted = redactor.redact("Mail jane@example.com or bob@example.org, card 4111 1111 1111 1111.");

        assertThat(redacted).isEqualTo("Mail [EMAIL_1] or [EMAIL_2], card [CARD_1].");
        assertThat(redactor.values()).isEqualTo(Map.of("email", 2, "card", 1));
        assertThat(redactor.refused()).isEmpty();
    }

    @Test
    void givesTheSameValueTheSamePlaceholderAcrossTexts() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact("From jane@example.com")).isEqualTo("From [EMAIL_1]");
        assertThat(redactor.redact("To bob@example.org, cc jane@example.com")).isEqualTo("To [EMAIL_2], cc [EMAIL_1]");
        assertThat(redactor.redact("jane@example.com")).isEqualTo("[EMAIL_1]");
        assertThat(redactor.values()).isEqualTo(Map.of("email", 2));
    }

    @Test
    void numbersByFirstAppearanceSoAConversationRedactsTheSameWayEachTurn() {
        String first = "I am jane@example.com, call +44 20 7946 0958";
        String reply = "Thanks, I will write to jane@example.com";
        String second = "Also cc bob@example.org";

        Redactor turnOne = new Redactor(Set.of(), ALL);
        String firstRedacted = turnOne.redact(first);
        Redactor turnTwo = new Redactor(Set.of(), ALL);

        assertThat(turnTwo.redact(first)).isEqualTo(firstRedacted);
        assertThat(turnTwo.redact(reply)).isEqualTo("Thanks, I will write to [EMAIL_1]");
        assertThat(turnTwo.redact(second)).isEqualTo("Also cc [EMAIL_2]");
    }

    @Test
    void onlyRedactsWithTheDetectorsItWasGiven() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.CARD));

        assertThat(redactor.redact("jane@example.com paid with 4111111111111111"))
                .isEqualTo("jane@example.com paid with [CARD_1]");
    }

    @Test
    void returnsTextWithNothingToRedactUnchanged() {
        String text = "Nothing personal here.";

        assertThat(new Redactor(Set.of(), ALL).redact(text)).isSameAs(text);
        assertThat(new Redactor(Set.of(), Set.of()).redact("jane@example.com")).isEqualTo("jane@example.com");
    }

    @Test
    void prefersTheLongerOfTwoValuesThatStartTogether() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact("Write to 4111111111111111@example.com")).isEqualTo("Write to [EMAIL_1]");
        assertThat(redactor.redact("Or +4420794609581@example.com")).isEqualTo("Or [EMAIL_2]");
        assertThat(redactor.values()).isEqualTo(Map.of("email", 2));
    }

    @Test
    void notesTheFirstRefusedDetectorItFinds() {
        Redactor redactor = new Redactor(Set.of(Detector.CARD, Detector.SECRET), Set.of(Detector.EMAIL));

        assertThat(redactor.redact("jane@example.com")).isEqualTo("[EMAIL_1]");
        assertThat(redactor.refused()).isEmpty();
        assertThat(redactor.redact("card 4111111111111111 and key " + DetectorTest.OPENAI_KEY))
                .isEqualTo("card 4111111111111111 and key " + DetectorTest.OPENAI_KEY);
        assertThat(redactor.refused()).contains(Detector.SECRET);
        redactor.redact("only 4111111111111111");
        assertThat(redactor.refused()).contains(Detector.SECRET);
    }

    @Test
    void refusesEvenWhenARedactedValueOverlapsTheRefusedOne() {
        Redactor redactor = new Redactor(Set.of(Detector.CARD), Set.of(Detector.EMAIL));

        assertThat(redactor.redact("4111111111111111@example.com")).isEqualTo("[EMAIL_1]");
        assertThat(redactor.refused()).contains(Detector.CARD);
    }

    @Test
    void restoresWhatItReplaced() {
        Redactor redactor = new Redactor(Set.of(), ALL);
        String text = "jane@example.com, 8.8.8.8, GB82 WEST 1234 5698 7654 32, AB 12 34 56 C, +44 20 7946 0958, "
                + DetectorTest.ANTHROPIC_KEY + "\n" + DetectorTest.PRIVATE_KEY;

        String redacted = redactor.redact(text);

        assertThat(redacted)
                .isEqualTo("[EMAIL_1], [IP_1], [IBAN_1], [NATIONAL_ID_1], [PHONE_1], [SECRET_1]\n[SECRET_2]");
        assertThat(redactor.placeholders().restore(redacted)).isEqualTo(text);
    }

    @Test
    void replacesPlaceholdersTheUserWroteSoTheyComeBackAsWritten() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.EMAIL));
        String text = "Template says [EMAIL_1], mine is jane@example.com, [CARD_1] and [EMAIL_9] stay";

        String redacted = redactor.redact(text);

        assertThat(redacted).isEqualTo("Template says [EMAIL_1], mine is [EMAIL_2], [CARD_1] and [EMAIL_3] stay");
        assertThat(redactor.values()).isEqualTo(Map.of("email", 1));
        assertThat(redactor.placeholders().restore("Reply to [EMAIL_2] about [EMAIL_1] and [EMAIL_3]"))
                .isEqualTo("Reply to jane@example.com about [EMAIL_1] and [EMAIL_9]");
    }

    @Test
    void redactsPartsAsOneTextAndPutsThePlaceholderWhereTheValueStarts() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact(List.of("Write to jane@exa", "mple.com today")))
                .containsExactly("Write to [EMAIL_1]", " today");
    }

    @Test
    void leavesAPartEmptyWhenTheValueCoversIt() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact(List.of("jane@", "example", ".com!"))).containsExactly("[EMAIL_1]", "", "!");
    }

    @Test
    void putsThePlaceholderInThePartWhereAValueStartsExactlyAtABoundary() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact(List.of("Write to ", "jane@exa", "mple.com")))
                .containsExactly("Write to ", "[EMAIL_1]", "");
    }

    @Test
    void keepsTheTextThatFollowsAValueThatEndsExactlyAtABoundary() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact(List.of("jane@exa", "mple.com", " today", "!")))
                .containsExactly("[EMAIL_1]", "", " today", "!");
        assertThat(redactor.redact(List.of("jane@example.com", " today"))).containsExactly("[EMAIL_1]", " today");
    }

    @Test
    void keepsEmptyPartsWhereTheyWere() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact(List.of("", "jane@example.com", ""))).containsExactly("", "[EMAIL_1]", "");
        assertThat(redactor.redact(List.of("Hi ", "", "jane@exa", "", "mple.com", "")))
                .containsExactly("Hi ", "", "[EMAIL_1]", "", "", "");
        assertThat(redactor.redact(List.of("", "", "bob@example.org"))).containsExactly("", "", "[EMAIL_2]");
    }

    @Test
    void returnsTheSamePartsWhenNothingIsFound() {
        Redactor redactor = new Redactor(Set.of(), ALL);
        String first = new String("Nothing ");
        String second = new String("personal");
        String third = new String(" here");

        List<String> result = redactor.redact(List.of(first, second, third));

        assertThat(result).hasSize(3);
        assertThat(result.get(0)).isSameAs(first);
        assertThat(result.get(1)).isSameAs(second);
        assertThat(result.get(2)).isSameAs(third);
        assertThat(redactor.redact(List.of())).isEmpty();
    }

    @Test
    void redactsASingleTextInAListLikeAString() {
        String text = "Mail jane@example.com or bob@example.org, card 4111 1111 1111 1111.";

        assertThat(new Redactor(Set.of(), ALL).redact(List.of(text)))
                .containsExactly(new Redactor(Set.of(), ALL).redact(text));
    }

    @Test
    void redactsSeveralValuesAcrossManyParts() {
        List<String> parts =
                List.of("Mail jane@ex", "ample.com and bo", "b@example.org, car", "d 4111 11", "11 11", "11 1111.", "");

        List<String> redacted = new Redactor(Set.of(), ALL).redact(parts);

        assertThat(redacted).hasSize(parts.size());
        assertThat(String.join("", redacted))
                .isEqualTo("Mail [EMAIL_1] and [EMAIL_2], card [CARD_1].")
                .isEqualTo(new Redactor(Set.of(), ALL).redact(String.join("", parts)));
    }

    @Test
    void givesAValueInPartsTheSamePlaceholderAsElsewhere() {
        Redactor redactor = new Redactor(Set.of(), ALL);

        assertThat(redactor.redact("jane@example.com")).isEqualTo("[EMAIL_1]");
        assertThat(redactor.redact(List.of("jane@", "example.com"))).containsExactly("[EMAIL_1]", "");
    }

    @Test
    void refusesASecretSplitAcrossParts() {
        Redactor redactor = new Redactor(Set.of(Detector.SECRET), Set.of());
        String key = DetectorTest.OPENAI_KEY;

        redactor.redact(List.of("key " + key.substring(0, 12), key.substring(12)));

        assertThat(redactor.refused()).contains(Detector.SECRET);
    }

    @Test
    void renumbersAPlaceholderTheUserTypedAcrossParts() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.EMAIL));
        List<String> parts = List.of("[EMA", "IL_1] and jane@example.com");

        List<String> redacted = redactor.redact(parts);

        assertThat(String.join("", redacted)).isEqualTo("[EMAIL_1] and [EMAIL_2]");
        assertThat(redactor.placeholders().restore(String.join("", redacted))).isEqualTo(String.join("", parts));
    }

    @Test
    void restoresWhatItReplacedInParts() {
        Redactor redactor = new Redactor(Set.of(), ALL);
        List<String> parts = List.of("jane@exa", "mple.com, 8.8", ".8.8 and +44 20 ", "7946 0958");

        List<String> redacted = redactor.redact(parts);

        assertThat(String.join("", redacted)).isEqualTo("[EMAIL_1], [IP_1] and [PHONE_1]");
        assertThat(redactor.placeholders().restore(String.join("", redacted))).isEqualTo(String.join("", parts));
    }

    @Test
    void checksWithTheRefuseDetectorsFirst() {
        Redactor redactor = new Redactor(Set.of(Detector.CARD), Set.of(Detector.EMAIL));

        assertThat(redactor.check("4111111111111111 jane@example.com")).contains(Detector.CARD);
    }

    @Test
    void checksWithTheRedactDetectorsToo() {
        Redactor redactor = new Redactor(Set.of(Detector.CARD), Set.of(Detector.EMAIL));

        assertThat(redactor.check("mail jane@example.com")).contains(Detector.EMAIL);
        assertThat(redactor.check("nothing here")).isEmpty();
    }

    @Test
    void findsMatchesAcrossPartsAndSaysWhichPartsEachTouches() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.CARD));

        List<Redactor.Match> matches = redactor.matches(List.of("Card ", "4111 ", "1111 ", "1111 ", "1111"));

        assertThat(matches).containsExactly(new Redactor.Match(Detector.CARD, "4111 1111 1111 1111", 1, 4, false));
    }

    @Test
    void findingChangesNothing() {
        Redactor redactor = new Redactor(Set.of(Detector.SECRET), Set.of(Detector.EMAIL));

        List<Redactor.Match> matches = redactor.matches(List.of("mail ", "jane@example.com ", DetectorTest.OPENAI_KEY));

        assertThat(matches).hasSize(1);
        assertThat(redactor.values()).isEmpty();
        assertThat(redactor.placeholders().isEmpty()).isTrue();
        assertThat(redactor.refused()).isEmpty();
        assertThat(redactor.redact("jane@example.com")).isEqualTo("[EMAIL_1]");
    }

    @Test
    void givesAMatchThePlaceholderItsValueHasInText() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.EMAIL));
        assertThat(redactor.redact("jane@example.com")).isEqualTo("[EMAIL_1]");
        Redactor.Match match = redactor.matches(List.of("jane@example.com")).getFirst();

        assertThat(redactor.placeholder(match)).isEqualTo("[EMAIL_1]");
        assertThat(redactor.values()).isEqualTo(Map.of("email", 1));
    }

    @Test
    void countsAPlaceholderOnce() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.EMAIL));
        Redactor.Match match = redactor.matches(List.of("jane@example.com")).getFirst();

        assertThat(redactor.placeholder(match)).isEqualTo("[EMAIL_1]");
        assertThat(redactor.placeholder(match)).isEqualTo("[EMAIL_1]");

        assertThat(redactor.values()).isEqualTo(Map.of("email", 1));
    }

    @Test
    void doesNotCountATypedPlaceholder() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.EMAIL));

        List<Redactor.Match> matches = redactor.matches(List.of("mail ", "[EMAIL_1]"));

        assertThat(matches).hasSize(1);
        assertThat(matches.getFirst().typed()).isTrue();
        assertThat(redactor.placeholder(matches.getFirst())).isEqualTo("[EMAIL_1]");
        assertThat(redactor.values()).isEmpty();
    }

    @Test
    void dropsOverlappingMatchesAsRedactDoes() {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.EMAIL, Detector.CARD));

        List<Redactor.Match> matches = redactor.matches(List.of("Write to ", "4111111111111111@example.com"));

        assertThat(matches)
                .containsExactly(new Redactor.Match(Detector.EMAIL, "4111111111111111@example.com", 1, 1, false));
    }

    @Test
    void refusesOnlyWithRefuseDetectors() {
        Redactor redactor = new Redactor(Set.of(Detector.SECRET), Set.of(Detector.EMAIL));

        assertThat(redactor.refuses("jane@example.com")).isEmpty();
        assertThat(redactor.refuses("key " + DetectorTest.OPENAI_KEY)).contains(Detector.SECRET);
        assertThat(redactor.values()).isEmpty();
        assertThat(redactor.placeholders().isEmpty()).isTrue();
        assertThat(redactor.refused()).isEmpty();
    }

    @Test
    void checksWithoutReplacingCountingOrRefusing() {
        Redactor redactor = new Redactor(Set.of(Detector.CARD), Set.of(Detector.EMAIL));

        assertThat(redactor.check("jane@example.com and 4111111111111111")).contains(Detector.CARD);

        assertThat(redactor.values()).isEmpty();
        assertThat(redactor.placeholders().isEmpty()).isTrue();
        assertThat(redactor.refused()).isEmpty();
        assertThat(redactor.redact("jane@example.com")).isEqualTo("[EMAIL_1]");
    }
}
