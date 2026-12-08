package io.github.jamalakhras.fennas.core.redact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class HostileInputTest {

    private static final int ONE_MEGABYTE = 1 << 20;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a",
                "1",
                "1 ",
                "1-",
                "a@",
                "a.",
                "a@b.",
                "+1 ",
                "+1(",
                "(1) ",
                "0 ",
                "1.",
                ":",
                "a:",
                "1::",
                "GB82",
                "AB 12 ",
                "sk-",
                "-----BEGIN PRIVATE KEY-----",
                "[",
                "[EMAIL_",
                "😀",
                "ghp_",
                "xoxb-",
                "glpat-",
                "AKIA",
                "eyJ",
                "sk-ant-api03-",
                "hooks.slack.com/",
                "-----BEGIN RSA PRIVATE KEY-----\n"
            })
    void redactsAMegabyteOfRepeatedPatternQuickly(String unit) {
        String text = unit.repeat(ONE_MEGABYTE / unit.length());
        Redactor redactor = new Redactor(Set.of(), Set.copyOf(Detector.BUILT_IN));

        String redacted = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> redactor.redact(text));

        assertThat(redactor.placeholders().restore(redacted)).isEqualTo(text);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a",
                "1",
                "1 ",
                "1-",
                "a@",
                "a.",
                "a@b.",
                "+1 ",
                "+1(",
                "(1) ",
                "0 ",
                "1.",
                ":",
                "a:",
                "1::",
                "GB82",
                "AB 12 ",
                "sk-",
                "-----BEGIN PRIVATE KEY-----",
                "[",
                "[EMAIL_",
                "😀",
                "ghp_",
                "xoxb-",
                "glpat-",
                "AKIA",
                "eyJ",
                "sk-ant-api03-",
                "hooks.slack.com/",
                "-----BEGIN RSA PRIVATE KEY-----\n"
            })
    void checksAMegabyteOfRepeatedPatternQuickly(String unit) {
        String text = unit.repeat(ONE_MEGABYTE / unit.length());
        Redactor redactor = new Redactor(Set.of(), Set.copyOf(Detector.BUILT_IN));

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> redactor.check(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a@", "a.", "a@b.c"})
    void handlesALongDomain(String start) {
        String text = start + "a.".repeat(ONE_MEGABYTE / 2) + "com";
        Redactor redactor = new Redactor(Set.of(), Set.copyOf(Detector.BUILT_IN));

        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> redactor.redact(text));
    }

    @Test
    void redactsAMegabyteSplitIntoManyPartsQuickly() {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < 50_000; i++) {
            parts.add("jane@");
            parts.add("example.com ");
        }
        Redactor redactor = new Redactor(Set.of(), Set.copyOf(Detector.BUILT_IN));

        List<String> redacted = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> redactor.redact(parts));

        assertThat(redacted).hasSameSizeAs(parts);
        assertThat(redactor.placeholders().restore(String.join("", redacted))).isEqualTo(String.join("", parts));
    }

    @Test
    void redactsManyPartsWithAValueInEachQuickly() {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < 100_000; i++) {
            parts.add("a jane@example.com");
        }
        Redactor redactor = new Redactor(Set.of(), Set.copyOf(Detector.BUILT_IN));

        List<String> redacted = assertTimeoutPreemptively(Duration.ofSeconds(10), () -> redactor.redact(parts));

        assertThat(redacted)
                .hasSameSizeAs(parts)
                .allMatch(part -> part.endsWith("[EMAIL_1]") || part.endsWith("[EMAIL_2]"));
        assertThat(redactor.values()).containsEntry("email", 2);
    }
}
