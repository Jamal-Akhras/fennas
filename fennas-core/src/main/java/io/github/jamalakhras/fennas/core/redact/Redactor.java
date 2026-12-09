package io.github.jamalakhras.fennas.core.redact;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class Redactor {

    public record Match(Detector detector, String value, int first, int last, boolean typed) {}

    private static final Comparator<Found> FIRST_THEN_LONGEST = Comparator.comparingInt(Found::start)
            .thenComparing(Comparator.comparingInt(Found::end).reversed());

    private final Set<Detector> refuse;
    private final Set<Detector> redact;
    private final Map<String, String> placeholders = new HashMap<>();
    private final Map<String, String> values = new HashMap<>();
    private final Map<String, Integer> issued = new TreeMap<>();
    private final Map<Detector, Integer> numbers = new HashMap<>();
    private final ScanBudget budget;
    private @Nullable Detector refused;

    public Redactor(Set<Detector> refuse, Set<Detector> redact) {
        this(refuse, redact, ScanBudget.UNLIMITED);
    }

    public Redactor(Set<Detector> refuse, Set<Detector> redact, Duration maxScanTime) {
        this(refuse, redact, ScanBudget.of(maxScanTime));
    }

    private Redactor(Set<Detector> refuse, Set<Detector> redact, ScanBudget budget) {
        this.refuse = new TreeSet<>(refuse);
        this.redact = new TreeSet<>(redact);
        this.budget = budget;
    }

    public String redact(String text) {
        return redact(List.of(text)).getFirst();
    }

    public List<String> redact(List<String> parts) {
        String text = String.join("", parts);
        if (refused == null) {
            refused = refuses(text).orElse(null);
        }
        List<Found> found = kept(text);
        if (found.isEmpty()) {
            return List.copyOf(parts);
        }
        int[] ends = partEnds(parts);
        List<StringBuilder> out = new ArrayList<>();
        parts.forEach(part -> out.add(new StringBuilder(part.length())));
        int part = 0;
        int at = 0;
        for (Found next : found) {
            part = copy(text, ends, out, part, at, next.start());
            while (ends[part] <= next.start()) {
                part++;
            }
            out.get(part)
                    .append(placeholder(next.detector(), text.substring(next.start(), next.end()), next.counted()));
            at = next.end();
        }
        copy(text, ends, out, part, at, text.length());
        return out.stream().map(StringBuilder::toString).toList();
    }

    public Optional<Detector> check(String text) {
        return Stream.concat(refuse.stream(), redact.stream())
                .filter(detector -> !spans(detector, text).isEmpty())
                .findFirst();
    }

    public Optional<Detector> refuses(String text) {
        return refuse.stream()
                .filter(detector -> !spans(detector, text).isEmpty())
                .findFirst();
    }

    public List<Match> matches(List<String> parts) {
        String text = String.join("", parts);
        int[] ends = partEnds(parts);
        List<Match> matches = new ArrayList<>();
        int first = 0;
        int last = 0;
        for (Found next : kept(text)) {
            while (ends[first] <= next.start()) {
                first++;
            }
            last = Math.max(last, first);
            while (ends[last] < next.end()) {
                last++;
            }
            matches.add(
                    new Match(next.detector(), text.substring(next.start(), next.end()), first, last, !next.counted()));
        }
        return matches;
    }

    public String placeholder(Match match) {
        return placeholder(match.detector(), match.value(), !match.typed());
    }

    public Optional<Detector> refused() {
        return Optional.ofNullable(refused);
    }

    public Map<String, Integer> values() {
        return Collections.unmodifiableMap(new TreeMap<>(issued));
    }

    public Placeholders placeholders() {
        return new Placeholders(values);
    }

    private String placeholder(Detector detector, String value, boolean counted) {
        String existing = placeholders.get(value);
        if (existing != null) {
            return existing;
        }
        if (counted) {
            issued.merge(detector.configName(), 1, Integer::sum);
        }
        int number = numbers.merge(detector, 1, Integer::sum);
        String placeholder = "[" + detector.label() + "_" + number + "]";
        placeholders.put(value, placeholder);
        values.put(placeholder, value);
        return placeholder;
    }

    private List<Found> kept(String text) {
        List<Found> found = new ArrayList<>();
        for (Detector detector : redact) {
            for (Span span : spans(detector, text)) {
                found.add(new Found(detector, span.start(), span.end(), true));
            }
        }
        if (!redact.isEmpty() && text.indexOf('[') >= 0) {
            Matcher written = Placeholders.PLACEHOLDER.matcher(text);
            while (written.find()) {
                String label = written.group().substring(1, written.group().lastIndexOf('_'));
                redact.stream()
                        .filter(detector -> detector.label().equals(label))
                        .findFirst()
                        .ifPresent(detector -> found.add(new Found(detector, written.start(), written.end(), false)));
            }
        }
        found.sort(FIRST_THEN_LONGEST);
        List<Found> kept = new ArrayList<>();
        int at = 0;
        for (Found next : found) {
            if (next.start() >= at) {
                kept.add(next);
                at = next.end();
            }
        }
        return kept;
    }

    private static int[] partEnds(List<String> parts) {
        int[] ends = new int[parts.size()];
        int total = 0;
        for (int i = 0; i < ends.length; i++) {
            total += parts.get(i).length();
            ends[i] = total;
        }
        return ends;
    }

    private static int copy(String text, int[] ends, List<StringBuilder> out, int part, int from, int to) {
        int at = from;
        int current = part;
        while (at < to) {
            while (ends[current] <= at) {
                current++;
            }
            int stop = Math.min(to, ends[current]);
            out.get(current).append(text, at, stop);
            at = stop;
        }
        return current;
    }

    private List<Span> spans(Detector detector, String text) {
        List<Span> spans = new ArrayList<>();
        detector.find(text, spans, budget);
        return spans;
    }

    private record Found(Detector detector, int start, int end, boolean counted) {}
}
