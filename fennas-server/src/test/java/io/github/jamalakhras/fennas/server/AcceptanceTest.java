package io.github.jamalakhras.fennas.server;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.TesseractReaders;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import io.github.jamalakhras.fennas.providers.ChatRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "fennas.acceptance", matches = ".+")
class AcceptanceTest {

    private static final List<String> KINDS = List.of("email", "phone", "card", "iban", "key");
    private static final int LONGEST_RUN = 10;
    private static final double LEAST_SIMILAR = 0.5;

    private enum Outcome {
        COVERED,
        PARTLY,
        HIDDEN,
        MISSED,
        NOT_READ
    }

    private record Expected(String file, String kind, String value) {}

    private record Run(int from, int to, double similarity, int gap) {}

    private record Result(
            Expected expected,
            String group,
            String read,
            double similarity,
            Outcome outcome,
            String hiddenBy,
            boolean fired,
            boolean exact,
            Optional<AcceptanceGeometry.Score> geometry) {}

    private record Failed(String file, String cause) {}

    private record Timed(String file, long millis) {}

    private record Falsely(String file, String label, String text) {}

    @Test
    @Timeout(value = 60, unit = TimeUnit.MINUTES)
    void measuresCoveredValues() throws IOException {
        Path folder = Path.of(System.getProperty("fennas.acceptance"));
        Path imageFolder = folder.resolve("images");
        List<Expected> expected = readExpected(folder.resolve("expected.tsv"));
        Map<String, List<Box>> geometry = AcceptanceGeometry.read(
                folder.resolve("expected-boxes.tsv"),
                expected.stream().map(AcceptanceTest::geometryKey).collect(Collectors.toSet()));
        Set<String> noValue = readNames(folder.resolve("novalue.tsv"));
        List<Path> images;
        try (Stream<Path> listed = Files.list(imageFolder)) {
            images = listed.filter(
                            path -> name(path).endsWith(".png") || name(path).endsWith(".jpg"))
                    .sorted()
                    .toList();
        }
        assertThat(images).isNotEmpty();
        Set<String> imageNames = images.stream().map(AcceptanceTest::name).collect(Collectors.toSet());
        assertThat(expected).allSatisfy(value -> assertThat(imageNames).contains(value.file()));
        assertThat(noValue).allSatisfy(file -> assertThat(imageNames).contains(file));

        List<Result> results = new ArrayList<>();
        List<Falsely> falsely = new ArrayList<>();
        List<Timed> reads = new ArrayList<>();
        List<Timed> scans = new ArrayList<>();
        Set<String> refused = new TreeSet<>();
        List<Failed> failed = new ArrayList<>();
        try (AttachmentReader reader =
                new TesseractReaders().open(new AttachmentSettings(1, 100, false, List.of("eng"), null))) {
            // Opening the reader already recognized its neutral warm-up image.
            for (Path image : images) {
                String file = name(image);
                String group = noValue.contains(file) ? "novalue" : file.startsWith("s") ? "scan" : "screenshot";
                int firstResult = results.size();
                int firstFalse = falsely.size();
                try {
                    ChatRequest request = request(image);
                    long started = System.nanoTime();
                    Map<String, AttachmentText> readings = read(reader, request);
                    reads.add(new Timed(file, millisSince(started)));
                    List<Word> words = readings.values().stream()
                            .flatMap(reading -> reading.words().stream())
                            .toList();

                    Redactor refusing = new Redactor(Set.of(Detector.SECRET), Set.of());
                    if (request.redacted(WireFormat.OPENAI, refusing, readings)
                            .fixedMatch()
                            .isPresent()) {
                        refused.add(file);
                    }

                    started = System.nanoTime();
                    ChatRequest redacted = request.redacted(WireFormat.OPENAI, redactingAll(), readings);
                    scans.add(new Timed(file, millisSince(started)));
                    List<Cover> covers = redacted.coverings().stream()
                            .flatMap(covering -> covering.covers().stream())
                            .toList();

                    List<List<Word>> runs = new ArrayList<>();
                    for (Expected value : expected) {
                        if (value.file().equals(file)) {
                            Result result = measure(
                                    value, group, words, covers, geometry.getOrDefault(geometryKey(value), List.of()));
                            results.add(result);
                            bestRun(words, value.value())
                                    .filter(run -> run.similarity() >= LEAST_SIMILAR)
                                    .ifPresent(run -> runs.add(words.subList(run.from(), run.to())));
                        }
                    }
                    for (Cover cover : covers) {
                        boolean onValue = runs.stream().flatMap(List::stream).anyMatch(word -> under(cover, word));
                        if (!onValue) {
                            String text = words.stream()
                                    .filter(word -> under(cover, word))
                                    .map(Word::text)
                                    .collect(Collectors.joining(" "));
                            falsely.add(new Falsely(file, cover.label(), text));
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    results.subList(firstResult, results.size()).clear();
                    falsely.subList(firstFalse, falsely.size()).clear();
                    refused.remove(file);
                    failed.add(new Failed(file, e.getClass().getSimpleName()));
                    for (Expected value : expected) {
                        if (value.file().equals(file)) {
                            results.add(measure(
                                    value,
                                    group,
                                    List.of(),
                                    List.of(),
                                    geometry.getOrDefault(geometryKey(value), List.of())));
                        }
                    }
                }
            }
        }

        String report = report(folder, images, noValue, expected, results, falsely, reads, scans, refused, failed);
        System.out.println("=== acceptance ===");
        System.out.println(report);
        System.out.println("=== end ===");
        Path target = Path.of("target", "acceptance-report.txt");
        Files.createDirectories(target.getParent());
        Files.writeString(target, report, StandardCharsets.UTF_8);
        assertThat(target).exists();
        assertThat(failed)
                .as("Measurement errors are recorded in %s; an incomplete run cannot pass", target)
                .isEmpty();
    }

    private static String name(Path path) {
        return path.getFileName().toString();
    }

    private static String geometryKey(Expected value) {
        return AcceptanceGeometry.key(value.file(), value.kind(), value.value());
    }

    private static List<Expected> readExpected(Path file) throws IOException {
        List<Expected> expected = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                String[] columns = line.strip().split("\t", 3);
                assertThat(columns).hasSize(3);
                expected.add(new Expected(columns[0].strip(), columns[1].strip(), columns[2].strip()));
            }
        }
        return expected;
    }

    private static Set<String> readNames(Path file) throws IOException {
        if (!Files.exists(file)) {
            return Set.of();
        }
        return Files.readAllLines(file, StandardCharsets.UTF_8).stream()
                .map(String::strip)
                .filter(Predicate.not(String::isEmpty))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static ChatRequest request(Path image) throws IOException {
        String type = name(image).endsWith(".png") ? "image/png" : "image/jpeg";
        String data = Base64.getEncoder().encodeToString(Files.readAllBytes(image));
        String body = "{\"model\":\"m\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"image_url\","
                + "\"image_url\":{\"url\":\"data:" + type + ";base64," + data + "\"}}]}]}";
        return ChatRequest.parse(body.getBytes(StandardCharsets.UTF_8));
    }

    private static Map<String, AttachmentText> read(AttachmentReader reader, ChatRequest request) {
        Map<String, AttachmentText> readings = new HashMap<>();
        for (Attachment attachment : request.attachments(WireFormat.OPENAI)) {
            readings.put(
                    attachment.path(), reader.read(attachment, Instant.now().plusSeconds(120)));
        }
        return readings;
    }

    private static Redactor redactingAll() {
        return new Redactor(Set.of(), new HashSet<>(Detector.BUILT_IN), Duration.ofSeconds(30));
    }

    private static long millisSince(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private static String kindOfLabel(String label) {
        return kindOfName(label.substring(1, label.lastIndexOf('_')).toLowerCase(Locale.ROOT));
    }

    private static String kindOfName(String name) {
        return name.equals("secret") ? "key" : name;
    }

    private static String squash(String text) {
        return text.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static Result measure(
            Expected value, String group, List<Word> words, List<Cover> covers, List<Box> regions) {
        Optional<AcceptanceGeometry.Score> geometry = regions.isEmpty()
                ? Optional.empty()
                : Optional.of(AcceptanceGeometry.measure(
                        regions,
                        covers.stream()
                                .filter(cover -> kindOfLabel(cover.label()).equals(value.kind()))
                                .flatMap(cover -> cover.boxes().stream())
                                .toList()));
        boolean exact = redactingAll().matches(List.of(value.value())).stream()
                .anyMatch(match -> kindOfName(match.detector().configName()).equals(value.kind())
                        && squash(match.value()).equals(squash(value.value())));
        Optional<Run> best = bestRun(words, value.value());
        if (best.isEmpty()) {
            return new Result(value, group, "", 0, Outcome.NOT_READ, "", false, exact, geometry);
        }
        Run run = best.get();
        List<Word> held = words.subList(run.from(), run.to());
        String read = held.stream().map(Word::text).collect(Collectors.joining(" "));
        if (run.similarity() < LEAST_SIMILAR) {
            return new Result(value, group, read, run.similarity(), Outcome.NOT_READ, "", false, exact, geometry);
        }
        List<Cover> own = covers.stream()
                .filter(cover -> kindOfLabel(cover.label()).equals(value.kind()))
                .toList();
        boolean fired = own.stream().anyMatch(cover -> held.stream().anyMatch(word -> touches(cover.boxes(), word)));
        boolean allOwn = held.stream().allMatch(word -> own.stream().anyMatch(cover -> under(cover, word)));
        boolean someOwn = held.stream().anyMatch(word -> own.stream().anyMatch(cover -> under(cover, word)));
        boolean allAny = held.stream().allMatch(word -> covers.stream().anyMatch(cover -> under(cover, word)));
        String hiddenBy = covers.stream()
                .filter(cover -> held.stream().anyMatch(word -> under(cover, word)))
                .map(cover -> kindOfLabel(cover.label()))
                .filter(kind -> !kind.equals(value.kind()))
                .distinct()
                .collect(Collectors.joining("/"));
        Outcome outcome =
                allOwn ? Outcome.COVERED : allAny ? Outcome.HIDDEN : someOwn ? Outcome.PARTLY : Outcome.MISSED;
        return new Result(value, group, read, run.similarity(), outcome, hiddenBy, fired, exact, geometry);
    }

    private static Optional<Run> bestRun(List<Word> words, String value) {
        String wanted = squash(value);
        Run best = null;
        for (int from = 0; from < words.size(); from++) {
            StringBuilder joined = new StringBuilder();
            for (int to = from + 1; to <= Math.min(words.size(), from + LONGEST_RUN); to++) {
                joined.append(squash(words.get(to - 1).text()));
                double similarity = fitting(wanted, joined.toString());
                int gap = Math.abs(joined.length() - wanted.length());
                if (best == null
                        || similarity > best.similarity()
                        || (similarity == best.similarity() && to - from < best.to() - best.from())
                        || (similarity == best.similarity()
                                && to - from == best.to() - best.from()
                                && gap < best.gap())) {
                    best = new Run(from, to, similarity, gap);
                }
            }
        }
        return Optional.ofNullable(best);
    }

    private static double fitting(String value, String text) {
        if (value.isEmpty()) {
            return 1;
        }
        int[] previous = new int[text.length() + 1];
        int[] current = new int[text.length() + 1];
        for (int i = 1; i <= value.length(); i++) {
            current[0] = i;
            for (int j = 1; j <= text.length(); j++) {
                int swap = value.charAt(i - 1) == text.charAt(j - 1) ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1], previous[j]) + 1, previous[j - 1] + swap);
            }
            int[] next = previous;
            previous = current;
            current = next;
        }
        int distance = value.length();
        for (int j = 0; j <= text.length(); j++) {
            distance = Math.min(distance, previous[j]);
        }
        return 1.0 - (double) distance / value.length();
    }

    private static double overlap(Box box, Word word) {
        Box other = word.box();
        if (box.page() != other.page()) {
            return 0;
        }
        double width = Math.min(box.x() + box.width(), other.x() + other.width()) - Math.max(box.x(), other.x());
        double height = Math.min(box.y() + box.height(), other.y() + other.height()) - Math.max(box.y(), other.y());
        return width > 0 && height > 0 ? width * height : 0;
    }

    private static boolean under(Cover cover, Word word) {
        double area = word.box().width() * word.box().height();
        return area > 0 && cover.boxes().stream().anyMatch(box -> overlap(box, word) * 2 >= area);
    }

    private static boolean touches(List<Box> boxes, Word word) {
        return boxes.stream().anyMatch(box -> overlap(box, word) > 0);
    }

    private static String report(
            Path folder,
            List<Path> images,
            Set<String> noValue,
            List<Expected> expected,
            List<Result> results,
            List<Falsely> falsely,
            List<Timed> reads,
            List<Timed> scans,
            Set<String> refused,
            List<Failed> failed) {
        StringBuilder out = new StringBuilder();
        long scanImages = images.stream()
                .map(AcceptanceTest::name)
                .filter(file -> !noValue.contains(file) && file.startsWith("s"))
                .count();
        long noValueImages = images.stream()
                .map(AcceptanceTest::name)
                .filter(noValue::contains)
                .count();
        add(out, "Folder: %s", folder.toAbsolutePath());
        add(out, "Date: %s", LocalDateTime.now(ZoneId.systemDefault()).truncatedTo(ChronoUnit.SECONDS));
        add(
                out,
                "Images: %d (screenshots %d, scans %d, no value %d)",
                images.size(),
                images.size() - scanImages - noValueImages,
                scanImages,
                noValueImages);
        add(
                out,
                "Values: %d (%s)",
                expected.size(),
                kinds(results).stream()
                        .map(kind -> kind + " "
                                + results.stream()
                                        .filter(result ->
                                                result.expected().kind().equals(kind))
                                        .count())
                        .collect(Collectors.joining(", ")));

        add(out, "");
        add(out, "Failed images: %d; their annotated values remain in the totals as missed", failed.size());
        for (Failed failure : failed) {
            add(out, "  %s  %s", failure.file(), failure.cause());
        }
        add(out, "Legacy tables below measure >=50%% overlap of each OCR-selected word, not full value coverage.");
        List<AcceptanceGeometry.Score> independent =
                results.stream().flatMap(result -> result.geometry().stream()).toList();
        add(out, "Independent geometry annotations: %d of %d expected values", independent.size(), expected.size());
        add(
                out,
                "Same-kind proposed boxes: detected %d, fully covered %d, partly covered %d, uncovered %d of %d",
                independent.stream().filter(AcceptanceGeometry.Score::detected).count(),
                independent.stream()
                        .filter(AcceptanceGeometry.Score::fullyCovered)
                        .count(),
                independent.stream()
                        .filter(AcceptanceGeometry.Score::partlyCovered)
                        .count(),
                independent.stream().filter(score -> !score.detected()).count(),
                independent.size());
        add(out, "Independent geometry checks proposed box unions; it does not prove painted pixels or unreadability.");
        add(out, "");
        add(out, "All values");
        table(out, results, kinds(results));
        add(out, "");
        add(out, "Values accepted as exact text");
        table(out, results.stream().filter(Result::exact).toList(), kinds(results));
        add(out, "");
        add(out, "Scans only");
        table(
                out,
                results.stream().filter(result -> result.group().equals("scan")).toList(),
                kinds(results));
        add(out, "");
        add(out, "Screenshots only");
        table(
                out,
                results.stream()
                        .filter(result -> result.group().equals("screenshot"))
                        .toList(),
                kinds(results));

        Set<String> keyImages = results.stream()
                .filter(result -> result.expected().kind().equals("key"))
                .map(result -> result.expected().file())
                .collect(Collectors.toCollection(TreeSet::new));
        List<String> falseRefusals = refused.stream().filter(noValue::contains).toList();
        add(out, "");
        add(out, "Refusals");
        add(
                out,
                "Key images refused %d of %d",
                keyImages.stream().filter(refused::contains).count(),
                keyImages.size());
        add(out, "False refusals %d of %d: %s", falseRefusals.size(), noValueImages, String.join(", ", falseRefusals));
        add(
                out,
                "Other value images refused (no key in them): %s",
                refused.stream()
                        .filter(file -> !noValue.contains(file) && !keyImages.contains(file))
                        .collect(Collectors.joining(", ")));

        add(out, "");
        add(out, "False detections: %d", falsely.size());
        for (Falsely each : falsely) {
            add(out, "  %s  %s  over \"%s\"", each.file(), each.label(), each.text());
        }

        add(out, "");
        add(out, "Times");
        timing(out, "Read", reads);
        reads.stream()
                .filter(read -> noValue.contains(read.file()))
                .max(Comparator.comparingLong(Timed::millis))
                .ifPresentOrElse(
                        read -> add(out, "Slowest read of a no-value image: %d ms (%s)", read.millis(), read.file()),
                        () -> add(out, "Slowest read of a no-value image: none"));
        timing(out, "Scan", scans);

        add(out, "");
        add(out, "Values not covered");
        for (Result result : results) {
            if (result.outcome() != Outcome.COVERED) {
                add(
                        out,
                        "  %s  %s  %s  read \"%s\"  similarity %.2f  %s",
                        result.expected().file(),
                        result.expected().kind(),
                        result.expected().value(),
                        result.read(),
                        result.similarity(),
                        describe(result));
            }
        }
        return out.toString();
    }

    private static String describe(Result result) {
        return switch (result.outcome()) {
            case COVERED -> "covered";
            case PARTLY -> "partly";
            case HIDDEN -> "hidden by " + result.hiddenBy();
            case MISSED -> "missed";
            case NOT_READ -> "not read";
        };
    }

    private static List<String> kinds(List<Result> results) {
        Set<String> kinds = new LinkedHashSet<>(KINDS);
        results.forEach(result -> kinds.add(result.expected().kind()));
        return List.copyOf(kinds);
    }

    private static void table(StringBuilder out, List<Result> results, List<String> kinds) {
        add(
                out,
                "%-10s %7s %8s %7s %7s %7s %7s %7s",
                "kind",
                "values",
                "covered",
                "partly",
                "hidden",
                "missed",
                "fired",
                "exact");
        for (String kind : kinds) {
            row(
                    out,
                    kind,
                    results.stream()
                            .filter(result -> result.expected().kind().equals(kind))
                            .toList());
        }
        row(out, "total", results);
    }

    private static void row(StringBuilder out, String label, List<Result> results) {
        add(
                out,
                "%-10s %7d %8d %7d %7d %7d %7d %7d",
                label,
                results.size(),
                count(results, result -> result.outcome() == Outcome.COVERED),
                count(results, result -> result.outcome() == Outcome.PARTLY),
                count(results, result -> result.outcome() == Outcome.HIDDEN),
                count(results, result -> result.outcome() == Outcome.MISSED || result.outcome() == Outcome.NOT_READ),
                count(results, Result::fired),
                count(results, Result::exact));
    }

    private static long count(Collection<Result> results, Predicate<Result> test) {
        return results.stream().filter(test).count();
    }

    private static void timing(StringBuilder out, String what, List<Timed> times) {
        if (times.isEmpty()) {
            return;
        }
        List<Long> sorted = times.stream().map(Timed::millis).sorted().toList();
        int middle = sorted.size() / 2;
        long median = sorted.size() % 2 == 1 ? sorted.get(middle) : (sorted.get(middle - 1) + sorted.get(middle)) / 2;
        Timed slowest =
                times.stream().max(Comparator.comparingLong(Timed::millis)).orElseThrow();
        add(out, "%s time: median %d ms, slowest %d ms (%s)", what, median, slowest.millis(), slowest.file());
    }

    @SuppressWarnings("AnnotateFormatMethod")
    private static void add(StringBuilder out, String format, Object... args) {
        out.append(String.format(Locale.ROOT, format, args)).append('\n');
    }
}
