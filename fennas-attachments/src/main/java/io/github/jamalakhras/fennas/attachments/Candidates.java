package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Candidates {

    enum Source {
        TYPED,
        PIXELS
    }

    record Sourced(Word word, Source source) {}

    private static final Map<Character, Character> LOOK_ALIKES = Map.ofEntries(
            Map.entry('@', '0'),
            Map.entry('O', '0'),
            Map.entry('o', '0'),
            Map.entry('Q', '0'),
            Map.entry('D', '0'),
            Map.entry('l', '1'),
            Map.entry('I', '1'),
            Map.entry('|', '1'),
            Map.entry('i', '1'),
            Map.entry('S', '5'),
            Map.entry('B', '8'),
            Map.entry('Z', '2'));
    private static final Pattern ELIGIBLE = Pattern.compile("\\+?[0-9\\-@OoQDlI|iSBZ]+");
    private static final Pattern TOKEN = Pattern.compile("[^ ]+");
    private static final Pattern BANK_CODE = Pattern.compile("(\\b[A-Z]{2}\\d{2} )([A-Z0-9]{4})(?= )");
    private static final Pattern KEY_PREFIX =
            Pattern.compile("(?<![A-Za-z0-9_-])(sk-|gh[pousr]_|github_pat_|glpat-|xox[abposr]-|AKIA|ASIA|AIza|fen_)");
    private static final Pattern KEY_CHARACTERS = Pattern.compile("[A-Za-z0-9_-]*");
    private static final List<String> PREFIXES = List.of(
            "sk-",
            "ghp_",
            "gho_",
            "ghu_",
            "ghs_",
            "ghr_",
            "github_pat_",
            "glpat-",
            "xoxa-",
            "xoxb-",
            "xoxp-",
            "xoxo-",
            "xoxs-",
            "xoxr-",
            "AKIA",
            "ASIA",
            "AIza",
            "fen_");
    private static final Map<Pattern, String> MISREAD_PREFIXES = misreadPrefixes();

    private record Reading(List<String> texts, List<String> separators) {

        List<String> parts() {
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < texts.size(); i++) {
                parts.add(texts.get(i) + separators.get(i));
            }
            return parts;
        }
    }

    private Candidates() {}

    static List<List<String>> of(List<Sourced> words) {
        List<String> texts = new ArrayList<>();
        List<String> separators = new ArrayList<>();
        boolean[] pixels = new boolean[words.size()];
        for (int i = 0; i < words.size(); i++) {
            Word word = words.get(i).word();
            texts.add(word.text());
            boolean last = i + 1 == words.size();
            separators.add(last ? "" : words.get(i + 1).word().line() == word.line() ? " " : "\n");
            pixels[i] = words.get(i).source() == Source.PIXELS;
        }
        Reading read = new Reading(texts, separators);
        List<int[]> lines = pixelLines(words, pixels);
        if (lines.isEmpty()) {
            return List.of(read.parts());
        }
        Reading base = forward(lines, reverse(lines, spaces(lines, misread(lines, read))));
        Set<List<String>> candidates = new LinkedHashSet<>();
        candidates.add(read.parts());
        candidates.add(forward(lines, read).parts());
        candidates.add(reverse(lines, read).parts());
        candidates.add(forward(lines, reverse(lines, read)).parts());
        candidates.add(joinLines(pixels, read, "").parts());
        candidates.add(joinLines(pixels, read, " ").parts());
        candidates.add(spaces(lines, read).parts());
        candidates.add(misread(lines, read).parts());
        candidates.add(base.parts());
        candidates.add(joinLines(pixels, base, "").parts());
        candidates.add(joinLines(pixels, base, " ").parts());
        candidates.add(joinIdentifierFragments(words, read).parts());
        return List.copyOf(candidates);
    }

    // OCR sometimes reports two words on opposite sides of punctuation inside one identifier.
    // Keep the original reading and its word indices: both boxes must be covered on a match.
    private static Reading joinIdentifierFragments(List<Sourced> words, Reading reading) {
        List<String> separators = new ArrayList<>(reading.separators());
        for (int i = 0; i + 1 < words.size(); i++) {
            Sourced left = words.get(i);
            Sourced right = words.get(i + 1);
            if (left.source() == Source.PIXELS
                    && right.source() == Source.PIXELS
                    && closeOnLine(left.word(), right.word())
                    && identifierBoundary(left.word().text(), right.word().text())) {
                separators.set(i, "");
            }
        }
        return new Reading(reading.texts(), separators);
    }

    private static boolean closeOnLine(Word left, Word right) {
        var a = left.box();
        var b = right.box();
        double gap = b.x() - (a.x() + a.width());
        return left.line() == right.line()
                && a.page() == b.page()
                && gap >= 0
                && gap <= Math.max(a.height(), b.height()) / 2
                && a.y() < b.y() + b.height()
                && b.y() < a.y() + a.height();
    }

    private static boolean identifierBoundary(String left, String right) {
        if (left.isEmpty() || right.isEmpty()) {
            return false;
        }
        char before = left.charAt(left.length() - 1);
        char after = right.charAt(0);
        if ((left.indexOf('@') >= 0) != (right.indexOf('@') >= 0)) {
            return "@.+-_".indexOf(before) >= 0 || "@.+-_".indexOf(after) >= 0;
        }
        if (after == '-' || after == '_') {
            for (String prefix : PREFIXES) {
                if (prefix.length() > left.length()
                        && prefix.startsWith(left)
                        && right.startsWith(prefix.substring(left.length()))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<int[]> pixelLines(List<Sourced> words, boolean[] pixels) {
        List<int[]> lines = new ArrayList<>();
        int from = 0;
        for (int i = 1; i <= words.size(); i++) {
            if (i == words.size()
                    || words.get(i).word().line() != words.get(from).word().line()) {
                if (pixels[from]) {
                    lines.add(new int[] {from, i});
                }
                from = i;
            }
        }
        return lines;
    }

    private static Reading forward(List<int[]> lines, Reading reading) {
        return mapLines(lines, reading, Candidates::lookAlikesAsDigits);
    }

    private static Reading reverse(List<int[]> lines, Reading reading) {
        return mapLines(lines, reading, Candidates::bankCodeZerosAsLetters);
    }

    private static Reading misread(List<int[]> lines, Reading reading) {
        return mapLines(lines, reading, Candidates::prefixLookAlikesAsPrefixes);
    }

    private static Reading mapLines(List<int[]> lines, Reading reading, UnaryOperator<String> repair) {
        List<String> texts = new ArrayList<>(reading.texts());
        for (int[] line : lines) {
            String before = lineText(reading, line);
            String after = repair.apply(before);
            int offset = 0;
            for (int i = line[0]; i < line[1]; i++) {
                int end = offset + texts.get(i).length();
                texts.set(i, after.substring(offset, end));
                offset = end + reading.separators().get(i).length();
            }
        }
        return new Reading(texts, reading.separators());
    }

    private static String lineText(Reading reading, int[] line) {
        StringBuilder text = new StringBuilder();
        for (int i = line[0]; i < line[1]; i++) {
            text.append(reading.texts().get(i));
            if (i + 1 < line[1]) {
                text.append(reading.separators().get(i));
            }
        }
        return text.toString();
    }

    private static Reading joinLines(boolean[] pixels, Reading reading, String replacement) {
        List<String> separators = new ArrayList<>(reading.separators());
        for (int i = 0; i + 1 < separators.size(); i++) {
            if (separators.get(i).equals("\n") && pixels[i] && pixels[i + 1]) {
                separators.set(i, replacement);
            }
        }
        return new Reading(reading.texts(), separators);
    }

    private static Reading spaces(List<int[]> lines, Reading reading) {
        List<String> separators = new ArrayList<>(reading.separators());
        for (int[] line : lines) {
            String text = lineText(reading, line);
            Set<Integer> removed = removedSpaces(text);
            int offset = 0;
            for (int i = line[0]; i < line[1] - 1; i++) {
                offset += reading.texts().get(i).length();
                if (removed.contains(offset)) {
                    separators.set(i, "");
                }
                offset += reading.separators().get(i).length();
            }
        }
        return new Reading(reading.texts(), separators);
    }

    private static Set<Integer> removedSpaces(String text) {
        Set<Integer> removed = new LinkedHashSet<>();
        Matcher prefix = KEY_PREFIX.matcher(text);
        int at = 0;
        while (at <= text.length() && prefix.find(at)) {
            int end = prefix.end();
            int spaces = 0;
            while (true) {
                Matcher characters = KEY_CHARACTERS.matcher(text);
                characters.region(end, text.length());
                characters.lookingAt();
                end = characters.end();
                if (spaces < 2 && continuesAfterSpace(text, end)) {
                    removed.add(end);
                    end++;
                    spaces++;
                } else {
                    break;
                }
            }
            at = end;
        }
        return removed;
    }

    private static boolean continuesAfterSpace(String text, int at) {
        return at + 1 < text.length() && text.charAt(at) == ' ' && isKeyCharacter(text.charAt(at + 1));
    }

    private static boolean isKeyCharacter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    private static String lookAlikesAsDigits(String line) {
        List<int[]> tokens = new ArrayList<>();
        Matcher matcher = TOKEN.matcher(line);
        while (matcher.find()) {
            tokens.add(new int[] {matcher.start(), matcher.end()});
        }
        StringBuilder repaired = new StringBuilder(line);
        int i = 0;
        while (i < tokens.size()) {
            if (!isEligible(line, tokens.get(i))) {
                i++;
                continue;
            }
            int j = i;
            while (j + 1 < tokens.size()
                    && isEligible(line, tokens.get(j + 1))
                    && tokens.get(j + 1)[0] == tokens.get(j)[1] + 1) {
                j++;
            }
            int from = tokens.get(i)[0];
            int to = tokens.get(j)[1];
            long looks = line.substring(from, to)
                    .chars()
                    .filter(c -> LOOK_ALIKES.containsKey((char) c))
                    .count();
            if (to - from >= 8 && looks >= 1 && looks <= 3) {
                for (int k = from; k < to; k++) {
                    repaired.setCharAt(k, LOOK_ALIKES.getOrDefault(line.charAt(k), line.charAt(k)));
                }
            }
            i = j + 1;
        }
        return repaired.toString();
    }

    private static boolean isEligible(String line, int[] token) {
        String text = line.substring(token[0], token[1]);
        return ELIGIBLE.matcher(text).matches() && text.chars().anyMatch(c -> c >= '0' && c <= '9');
    }

    private static String bankCodeZerosAsLetters(String line) {
        Matcher matcher = BANK_CODE.matcher(line);
        StringBuilder repaired = new StringBuilder();
        while (matcher.find()) {
            String code = matcher.group(2);
            StringBuilder fixed = new StringBuilder(code);
            for (int i = 1; i < code.length(); i++) {
                if (code.charAt(i) == '0' && code.charAt(i - 1) >= 'A' && code.charAt(i - 1) <= 'Z') {
                    fixed.setCharAt(i, 'O');
                }
            }
            matcher.appendReplacement(repaired, Matcher.quoteReplacement(matcher.group(1) + fixed));
        }
        matcher.appendTail(repaired);
        return repaired.toString();
    }

    private static String prefixLookAlikesAsPrefixes(String line) {
        String text = line;
        for (Map.Entry<Pattern, String> entry : MISREAD_PREFIXES.entrySet()) {
            text = entry.getKey().matcher(text).replaceAll(Matcher.quoteReplacement(entry.getValue()));
        }
        return text;
    }

    private static Map<Pattern, String> misreadPrefixes() {
        Map<String, String> variants = new LinkedHashMap<>();
        for (String prefix : PREFIXES) {
            Set<String> found = new LinkedHashSet<>();
            for (int i = 0; i < prefix.length(); i++) {
                if (prefix.charAt(i) == 'l') {
                    found.add(prefix.substring(0, i) + 'I' + prefix.substring(i + 1));
                }
                if (prefix.charAt(i) == 'I') {
                    found.add(prefix.substring(0, i) + 'l' + prefix.substring(i + 1));
                }
            }
            char first = prefix.charAt(0);
            if (Character.isLetter(first)) {
                char flipped =
                        Character.isUpperCase(first) ? Character.toLowerCase(first) : Character.toUpperCase(first);
                found.add(flipped + prefix.substring(1));
            }
            for (String variant : found) {
                if (!PREFIXES.contains(variant)) {
                    variants.put(variant, prefix);
                }
            }
        }
        Map<Pattern, String> patterns = new LinkedHashMap<>();
        variants.forEach((variant, prefix) ->
                patterns.put(Pattern.compile("(?<![A-Za-z0-9_-])" + Pattern.quote(variant)), prefix));
        return patterns;
    }
}
