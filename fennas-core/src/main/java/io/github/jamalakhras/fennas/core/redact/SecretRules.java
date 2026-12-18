package io.github.jamalakhras.fennas.core.redact;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

final class SecretRules {

    private static final String RESOURCE = "secret-rules.tsv";
    private static final String VERSION_PREFIX = "# ";
    private static final String DETECTOR = "secret";
    private static final String RULE = "rule";
    private static final String UNLESS = "unless";
    private static final int RULE_FIELDS = 5;
    private static final int UNLESS_FIELDS = 3;
    private static final double LOG_2 = Math.log(2);

    private final String version;
    private final List<Rule> rules;

    SecretRules(String version, List<Rule> rules) {
        this.version = version;
        this.rules = rules;
    }

    static SecretRules bundled() {
        return Bundled.RULES;
    }

    String version() {
        return version;
    }

    List<Rule> rules() {
        return rules;
    }

    void find(String text, List<Span> spans, ScanBudget budget) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (Rule rule : rules) {
            if (budget.spent()) {
                throw new ScanTimeoutException(DETECTOR);
            }
            for (String keyword : rule.keywords()) {
                if (lower.contains(keyword)) {
                    find(rule, text, spans, new TimedText(DETECTOR, text, budget));
                    break;
                }
            }
        }
    }

    private static void find(Rule rule, String text, List<Span> spans, CharSequence timed) {
        Matcher matcher = rule.pattern().matcher(timed);
        while (matcher.find()) {
            int group = secretGroup(matcher);
            if (rule.keeps(text.substring(matcher.start(group), matcher.end(group)))) {
                spans.add(new Span(matcher.start(group), matcher.end(group)));
            }
        }
    }

    private static int secretGroup(Matcher matcher) {
        for (int group = 1; group <= matcher.groupCount(); group++) {
            if (matcher.start(group) >= 0 && matcher.end(group) > matcher.start(group)) {
                return group;
            }
        }
        return 0;
    }

    static double entropy(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        int[] counts = new int[256];
        for (byte b : bytes) {
            counts[b & 0xFF]++;
        }
        double entropy = 0;
        for (int count : counts) {
            if (count > 0) {
                double share = (double) count / bytes.length;
                entropy -= share * Math.log(share) / LOG_2;
            }
        }
        return entropy;
    }

    static SecretRules read(BufferedReader reader) throws IOException {
        String first = reader.readLine();
        if (first == null || !first.startsWith(VERSION_PREFIX)) {
            throw new IllegalStateException("The secret rules have no version line");
        }
        List<Rule> rules = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        int number = 1;
        for (String line = reader.readLine(); line != null; line = reader.readLine()) {
            number++;
            String[] fields = line.split("\t", -1);
            if (fields[0].equals(RULE)) {
                requireFields(fields, RULE_FIELDS, number);
                if (!ids.add(fields[1])) {
                    throw new IllegalStateException(
                            "Line " + number + " of the secret rules repeats the rule '" + fields[1] + "'");
                }
                rules.add(rule(fields, number));
            } else if (fields[0].equals(UNLESS)) {
                requireFields(fields, UNLESS_FIELDS, number);
                if (rules.isEmpty() || !rules.getLast().id().equals(fields[1])) {
                    throw new IllegalStateException("Line " + number + " of the secret rules is an exception for '"
                            + fields[1] + "', which is not the rule before it");
                }
                rules.getLast().unless().add(compile(fields[2], number));
            } else {
                throw new IllegalStateException(
                        "Line " + number + " of the secret rules is neither a rule nor an exception");
            }
        }
        return new SecretRules(first.substring(VERSION_PREFIX.length()), List.copyOf(rules));
    }

    private static void requireFields(String[] fields, int expected, int number) {
        if (fields.length != expected) {
            throw new IllegalStateException(
                    "Line " + number + " of the secret rules has " + fields.length + " fields, not " + expected);
        }
    }

    private static Rule rule(String[] fields, int number) {
        if (fields[2].isEmpty()) {
            throw new IllegalStateException("Line " + number + " of the secret rules has no keywords");
        }
        String entropy = fields[3];
        boolean strictly = !entropy.startsWith(">=");
        double minimum = 0;
        if (!entropy.isEmpty()) {
            if (!entropy.startsWith(">")) {
                throw notAnEntropy(number);
            }
            try {
                minimum = Double.parseDouble(entropy.substring(strictly ? 1 : 2));
            } catch (NumberFormatException e) {
                throw notAnEntropy(number);
            }
        }
        return new Rule(
                fields[1],
                List.of(fields[2].split(",")),
                minimum,
                strictly,
                compile(fields[4], number),
                new ArrayList<>());
    }

    private static IllegalStateException notAnEntropy(int number) {
        return new IllegalStateException(
                "Line " + number + " of the secret rules has an entropy that is not >N or >=N");
    }

    private static Pattern compile(String regex, int number) {
        Pattern pattern;
        try {
            pattern = Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new IllegalStateException(
                    "Line " + number + " of the secret rules has a pattern that does not compile", e);
        }
        if (pattern.matcher("").find()) {
            throw new IllegalStateException(
                    "Line " + number + " of the secret rules has a pattern that matches empty text");
        }
        return pattern;
    }

    record Rule(
            String id,
            List<String> keywords,
            double minimumEntropy,
            boolean strictly,
            Pattern pattern,
            List<Pattern> unless) {

        boolean keeps(String value) {
            double entropy = entropy(value);
            boolean enough = strictly ? entropy > minimumEntropy : entropy >= minimumEntropy;
            return enough
                    && unless.stream()
                            .noneMatch(exception -> exception.matcher(value).find());
        }
    }

    private static final class Bundled {

        static final SecretRules RULES = load();

        private static SecretRules load() {
            try (InputStream stream = Objects.requireNonNull(
                            SecretRules.class.getResourceAsStream(RESOURCE), "The secret rules are missing");
                    BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                return read(reader);
            } catch (IOException e) {
                throw new UncheckedIOException("Could not read the secret rules", e);
            }
        }
    }
}
