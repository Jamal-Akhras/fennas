package io.github.jamalakhras.fennas.core.redact;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class GeneratedSecretRulesTest {

    private static final int LENGTH = 100_000;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=_-";

    @Test
    void scansHostileTextForEveryRuleQuickly() {
        Random random = new Random(1);
        for (SecretRules.Rule rule : SecretRules.bundled().rules()) {
            SecretRules alone = new SecretRules("test", List.of(rule));
            for (String keyword :
                    rule.keywords().subList(0, Math.min(3, rule.keywords().size()))) {
                for (String text : inputs(keyword, random)) {
                    assertTimeoutPreemptively(
                            Duration.ofSeconds(1),
                            () -> alone.find(text, new ArrayList<>(), ScanBudget.UNLIMITED),
                            () -> "The rule '" + rule.id() + "' took too long on a text of " + text.length()
                                    + " characters starting " + text.substring(0, Math.min(20, text.length())));
                }
            }
        }
    }

    private static List<String> inputs(String keyword, Random random) {
        StringBuilder noise = new StringBuilder();
        for (int i = 0; i < LENGTH; i++) {
            noise.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return List.of(keyword.repeat(LENGTH / keyword.length()), keyword + "a".repeat(LENGTH), keyword + noise);
    }
}
