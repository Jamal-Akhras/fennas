package io.github.jamalakhras.tollgate.core.policy;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DecisionTest {

    @Test
    void quotesAShortValueAsItIs() {
        assertThat(Decision.quote("web_search")).isEqualTo("web_search");
        assertThat(Decision.quote("")).isEmpty();
        assertThat(Decision.quote("x".repeat(100))).isEqualTo("x".repeat(100));
    }

    @Test
    void cutsALongValueAndEndsItWithAnEllipsis() {
        String quoted = Decision.quote("x".repeat(5000));

        assertThat(quoted).isEqualTo("x".repeat(99) + "…");
    }

    @Test
    void replacesControlCharactersAndLineSeparators() {
        assertThat(Decision.quote("a\nb\r\tc\u0000d\u0085e\u2028f\u2029g")).isEqualTo("a b  c d e f g");
    }

    @Test
    void neverSplitsASurrogatePairWhenCutting() {
        String emoji = "\uD83D\uDE00";

        assertThat(Decision.quote("x".repeat(98) + emoji + emoji + emoji)).isEqualTo("x".repeat(98) + emoji + "…");
        assertThat(Decision.quote("x".repeat(99) + emoji + emoji)).isEqualTo("x".repeat(99) + "…");
        assertThat(Decision.quote(emoji.repeat(100))).isEqualTo(emoji.repeat(100));
    }

    @Test
    void capsTheMessageOfADenial() {
        Decision.Deny denial = (Decision.Deny) Decision.deny(Refusal.POLICY_DENIED, "x".repeat(2_000_000));

        assertThat(denial.message()).isEqualTo("x".repeat(999) + "…");
    }

    @Test
    void cleansTheMessageOfADenial() {
        Decision.Deny denial = new Decision.Deny(Refusal.POLICY_DENIED, "first\nsecond\u2028third");

        assertThat(denial.message()).isEqualTo("first second third");
    }

    @Test
    void leavesAShortMessageOfADenialAlone() {
        String message = "The field 'x' is not allowed: it changes the price";

        assertThat(((Decision.Deny) Decision.deny(Refusal.POLICY_DENIED, message)).message())
                .isEqualTo(message);
    }
}
