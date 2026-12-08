package io.github.jamalakhras.fennas.core.redact;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.EdgeCasesMode;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.AlphaChars;
import net.jqwik.api.constraints.NumericChars;
import net.jqwik.api.constraints.StringLength;

class SecretCoverageTest {

    private static List<String> found(String text, List<Span> spans) {
        return spans.stream()
                .map(span -> text.substring(span.start(), span.end()))
                .toList();
    }

    private static void assertCovered(String value) {
        String text = "key=" + value + " end";
        List<Span> handWritten = new ArrayList<>();
        Patterns.secrets(text, handWritten);
        List<Span> generated = new ArrayList<>();
        SecretRules.bundled().find(text, generated, ScanBudget.UNLIMITED);

        assertThat(found(text, handWritten)).contains(value);
        assertThat(found(text, generated)).contains(value);
    }

    private static void assertNotCovered(String value) {
        String text = "key=" + value + " end";
        List<Span> handWritten = new ArrayList<>();
        Patterns.secrets(text, handWritten);
        List<Span> generated = new ArrayList<>();
        SecretRules.bundled().find(text, generated, ScanBudget.UNLIMITED);

        assertThat(found(text, handWritten)).anyMatch(secret -> secret.contains(value));
        assertThat(found(text, generated)).noneMatch(secret -> secret.contains(value));
    }

    @Provide
    Arbitrary<String> awsBody() {
        return Arbitraries.strings()
                .withCharRange('A', 'Z')
                .withCharRange('2', '7')
                .ofLength(16);
    }

    @Provide
    Arbitrary<String> slackNumber() {
        return Arbitraries.strings().numeric().ofMinLength(10).ofMaxLength(13);
    }

    @Property(tries = 200, seed = "1", edgeCases = EdgeCasesMode.NONE)
    void coversGithubTokens(
            @ForAll("githubPrefixes") String prefix, @ForAll @AlphaChars @NumericChars @StringLength(36) String body) {
        assertCovered(prefix + body);
    }

    @Provide
    Arbitrary<String> githubPrefixes() {
        return Arbitraries.of("ghp_", "gho_", "ghu_", "ghs_", "ghr_");
    }

    @Property(tries = 200, seed = "2", edgeCases = EdgeCasesMode.NONE)
    void coversFineGrainedGithubTokens(@ForAll @AlphaChars @NumericChars @StringLength(82) String body) {
        assertCovered("github_pat_" + body);
    }

    @Property(tries = 200, seed = "3", edgeCases = EdgeCasesMode.NONE)
    void coversGitlabTokens(@ForAll @AlphaChars @NumericChars @StringLength(20) String body) {
        assertCovered("glpat-" + body);
    }

    @Property(tries = 200, seed = "4", edgeCases = EdgeCasesMode.NONE)
    void coversAwsKeys(@ForAll("awsPrefixes") String prefix, @ForAll("awsBody") String body) {
        assertCovered(prefix + body);
    }

    @Provide
    Arbitrary<String> awsPrefixes() {
        return Arbitraries.of("AKIA", "ASIA");
    }

    @Property(tries = 200, seed = "5", edgeCases = EdgeCasesMode.NONE)
    void coversGoogleKeys(@ForAll @AlphaChars @NumericChars @StringLength(35) String body) {
        assertCovered("AIza" + body);
    }

    @Property(tries = 200, seed = "6", edgeCases = EdgeCasesMode.NONE)
    void coversAnthropicKeys(@ForAll @AlphaChars @NumericChars @StringLength(93) String body) {
        assertCovered("sk-ant-api03-" + body + "AA");
    }

    @Property(tries = 200, seed = "7", edgeCases = EdgeCasesMode.NONE)
    void coversOpenAiKeys(
            @ForAll @AlphaChars @NumericChars @StringLength(74) String first,
            @ForAll @AlphaChars @NumericChars @StringLength(74) String second) {
        assertCovered("sk-proj-" + first + "T3BlbkFJ" + second);
    }

    @Property(tries = 200, seed = "8", edgeCases = EdgeCasesMode.NONE)
    void coversSlackBotTokens(
            @ForAll("slackNumber") String first,
            @ForAll("slackNumber") String second,
            @ForAll @AlphaChars @NumericChars @StringLength(24) String body) {
        assertCovered("xoxb-" + first + "-" + second + "-" + body);
    }

    @Property(tries = 20, seed = "9", edgeCases = EdgeCasesMode.NONE)
    void doesNotCoverFennasKeys(
            @ForAll @AlphaChars @NumericChars @StringLength(12) String id,
            @ForAll @AlphaChars @NumericChars @StringLength(43) String body) {
        assertNotCovered("fen_" + id + "_" + body);
    }

    @Property(tries = 20, seed = "10", edgeCases = EdgeCasesMode.NONE)
    void doesNotCoverOtherVendorsKeysThatStartWithSk(@ForAll @AlphaChars @NumericChars @StringLength(20) String body) {
        assertNotCovered("sk-" + body);
    }

    @Property(tries = 1)
    void doesNotCoverACutOffPrivateKey() {
        assertNotCovered("-----BEGIN RSA PRIVATE KEY-----\nMIIEow");
    }
}
