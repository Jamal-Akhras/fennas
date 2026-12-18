package io.github.jamalakhras.fennas.core.redact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.junit.jupiter.api.Test;

class SecretRulesTest {

    private static final String DIGITS = "(?d)ab[0-9]{4}";

    private static SecretRules read(String text) throws IOException {
        return SecretRules.read(new BufferedReader(new StringReader(text)));
    }

    private static List<String> found(SecretRules rules, String text) {
        List<Span> spans = new ArrayList<>();
        rules.find(text, spans, ScanBudget.UNLIMITED);
        return spans.stream()
                .map(span -> text.substring(span.start(), span.end()))
                .toList();
    }

    private static List<String> found(String rule, String text) throws IOException {
        return found(read("# v\n" + rule + "\n"), text);
    }

    @Test
    void readsRulesAndTheirExceptions() throws IOException {
        SecretRules rules = read("""
                # betterleaks 2026-12-08 abc123
                rule\talpha\tzz,yy\t>3.0\t(?d)zz[0-9]{4}
                rule\tbeta\tkk\t>=2.5\t(?d)kk[a-z]{6}
                unless\tbeta\t(?d)^kkaaa
                unless\tbeta\t(?d)bbb\\z
                rule\tgamma\txx\t\t(?d)xx[0-9]{4}
                """);

        assertThat(rules.version()).isEqualTo("betterleaks 2026-12-08 abc123");
        assertThat(rules.rules()).extracting(SecretRules.Rule::id).containsExactly("alpha", "beta", "gamma");
        SecretRules.Rule alpha = rules.rules().get(0);
        assertThat(alpha.keywords()).containsExactly("zz", "yy");
        assertThat(alpha.minimumEntropy()).isEqualTo(3.0);
        assertThat(alpha.strictly()).isTrue();
        assertThat(alpha.unless()).isEmpty();
        SecretRules.Rule beta = rules.rules().get(1);
        assertThat(beta.minimumEntropy()).isEqualTo(2.5);
        assertThat(beta.strictly()).isFalse();
        assertThat(beta.unless()).hasSize(2);
        assertThat(rules.rules().get(2).minimumEntropy()).isZero();
    }

    @Test
    void bundledExceptionsDoNotContainLiteralGoogleKeys() {
        Pattern key = Pattern.compile("AIza[A-Za-z0-9_-]{35}");
        for (SecretRules.Rule rule : SecretRules.bundled().rules()) {
            boolean containsKey = rule.unless().stream()
                    .anyMatch(exception -> key.matcher(exception.pattern()).find());
            assertThat(containsKey)
                    .as("Literal key in exceptions for %s", rule.id())
                    .isFalse();
        }
    }

    @Test
    void rejectsARuleFileItCannotTrust() {
        assertThatThrownBy(() -> read("rule\ta\tzz\t\t" + DIGITS + "\n"))
                .hasMessage("The secret rules have no version line");
        assertThatThrownBy(() -> read("")).hasMessage("The secret rules have no version line");
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t\n"))
                .hasMessage("Line 2 of the secret rules has 4 fields, not 5");
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t\t" + DIGITS + "\nunless\ta\n"))
                .hasMessage("Line 3 of the secret rules has 2 fields, not 3");
        assertThatThrownBy(() -> read("# v\nwhat\ta\tzz\t\t" + DIGITS + "\n"))
                .hasMessage("Line 2 of the secret rules is neither a rule nor an exception");
        assertThatThrownBy(() -> read("# v\nunless\ta\t(?d)x\n"))
                .hasMessage("Line 2 of the secret rules is an exception for 'a', which is not the rule before it");
        assertThatThrownBy(() ->
                        read("# v\nrule\ta\tzz\t\t" + DIGITS + "\nrule\tb\tzz\t\t" + DIGITS + "\nunless\ta\t(?d)x\n"))
                .hasMessage("Line 4 of the secret rules is an exception for 'a', which is not the rule before it");
        assertThatThrownBy(() -> read("# v\nrule\ta\t\t\t" + DIGITS + "\n"))
                .hasMessage("Line 2 of the secret rules has no keywords");
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t<3.0\t" + DIGITS + "\n"))
                .hasMessage("Line 2 of the secret rules has an entropy that is not >N or >=N");
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t>high\t" + DIGITS + "\n"))
                .hasMessage("Line 2 of the secret rules has an entropy that is not >N or >=N");
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t\t" + DIGITS + "\nrule\ta\tzz\t\t" + DIGITS + "\n"))
                .hasMessage("Line 3 of the secret rules repeats the rule 'a'");
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t\t(?d)ab[0-9\n"))
                .hasMessage("Line 2 of the secret rules has a pattern that does not compile")
                .hasCauseInstanceOf(PatternSyntaxException.class);
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t\t(?d)[0-9]*\n"))
                .hasMessage("Line 2 of the secret rules has a pattern that matches empty text");
        assertThatThrownBy(() -> read("# v\nrule\ta\tzz\t\t" + DIGITS + "\nunless\ta\t(?d)x*\n"))
                .hasMessage("Line 3 of the secret rules has a pattern that matches empty text");
    }

    @Test
    void runsARuleOnlyWhereOneOfItsKeywordsAppears() throws IOException {
        String rule = "rule\ta\tzz\t\t" + DIGITS;

        assertThat(found(rule, "ab1234")).isEmpty();
        assertThat(found(rule, "ZZ ab1234")).containsExactly("ab1234");
    }

    @Test
    void enforcesAnExpiredBudgetEvenWhenNoKeywordMatches() {
        ScanBudget expired = new ScanBudget(System.nanoTime() - 1_000_000, 1);
        assertThatThrownBy(() -> SecretRules.bundled().find("x1", new ArrayList<>(), expired))
                .isInstanceOf(ScanTimeoutException.class);
    }

    @Test
    void takesTheFirstGroupThatMatchedAsTheSecret() throws IOException {
        String grouped = "rule\ta\tkey\t\t(?d)key=(?:(a[0-9]{6})|(b[0-9]{6}))";
        String plain = "rule\ta\tkey\t\t(?d)key=b[0-9]{6}";

        assertThat(found(grouped, "key=b123456")).containsExactly("b123456");
        assertThat(found(plain, "key=b123456")).containsExactly("key=b123456");
    }

    @Test
    void keepsAValueOnlyAboveItsEntropy() throws IOException {
        String pattern = "(?d)zz=([a-d]{12})";
        String text = "zz=" + "abcd".repeat(3);

        assertThat(found("rule\ta\tzz\t>2.0\t" + pattern, text)).isEmpty();
        assertThat(found("rule\ta\tzz\t>=2.0\t" + pattern, text)).containsExactly("abcd".repeat(3));
        assertThat(found("rule\ta\tzz\t\t" + pattern, text)).containsExactly("abcd".repeat(3));
    }

    @Test
    void dropsAValueAnExceptionMatches() throws IOException {
        SecretRules rules = read("""
                # v
                rule\taws\takia\t>3.0\t(?d)\\b(AKIA[A-Z0-9]{16})\\b
                unless\taws\t(?d).+EXAMPLE\\z
                """);

        assertThat(found(rules, "AKIAIOSFODNN7EXAMPLE")).isEmpty();
        assertThat(found(rules, "AKIAZ5UQGMXPQRW7TLOB")).containsExactly("AKIAZ5UQGMXPQRW7TLOB");
    }

    @Test
    void measuresEntropyOverTheBytesOfTheValue() {
        assertThat(SecretRules.entropy("")).isCloseTo(0, within(1e-9));
        assertThat(SecretRules.entropy("a")).isCloseTo(0, within(1e-9));
        assertThat(SecretRules.entropy("ab")).isCloseTo(1, within(1e-9));
        assertThat(SecretRules.entropy("abcd")).isCloseTo(2, within(1e-9));
        assertThat(SecretRules.entropy("é")).isCloseTo(1, within(1e-9));
    }

    @Test
    void stopsARuleThatRunsOutOfTime() throws IOException {
        SecretRules rules = read("# v\nrule\ta\tzz\t\t" + DIGITS + "\n");
        ScanBudget spent = new ScanBudget(System.nanoTime() - 1_000_000, 1);

        assertThatThrownBy(() -> rules.find("zz ab1234", new ArrayList<>(), spent))
                .isInstanceOfSatisfying(
                        ScanTimeoutException.class,
                        e -> assertThat(e.detector()).isEqualTo("secret"));
        List<Span> spans = new ArrayList<>();
        assertThatThrownBy(() -> rules.find("ab1234", spans, spent)).isInstanceOf(ScanTimeoutException.class);
        assertThat(spans).isEmpty();
    }

    @Test
    void shipsTheRulesInsideTheJar() {
        SecretRules rules = SecretRules.bundled();

        assertThat(rules.version()).startsWith("betterleaks ");
        assertThat(rules.rules()).hasSizeGreaterThan(200);
        assertThat(rules.rules().stream().map(SecretRules.Rule::id).toList()).doesNotHaveDuplicates();
    }

    @Test
    void findsARealKeyWithTheShippedRules() {
        String key = "ghp_5fbbd6p84oe7ut4qrttebiwar77s63donnl8";
        String text = "githubToken = \"" + key + "\"";

        List<Span> spans = new ArrayList<>();
        SecretRules.bundled().find(text, spans, ScanBudget.UNLIMITED);

        assertThat(spans).containsExactly(new Span(text.indexOf(key), text.indexOf(key) + key.length()));
    }
}
