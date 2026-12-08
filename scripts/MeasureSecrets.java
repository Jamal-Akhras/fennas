import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;

public class MeasureSecrets {

    private static final int PROMPTS = 5000;
    private static final int SHOWN = 50;
    private static final String HEX = "0123456789abcdef";
    private static final String ALNUM = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
    private static final List<String> WORDS = List.of(
            "CONFIGURATION", "WINDOW", "LAYOUT", "SETTINGS", "REQUEST", "TIMEOUT", "DEFAULT", "MAXIMUM", "RETRY",
            "BUFFER", "HEADER", "CONTENT", "SESSION", "CLIENT", "SERVER", "CONNECTION", "POOL", "SIZE", "LIMIT",
            "KEYBOARD", "SHORTCUT", "MAIN", "PROVIDER", "ROUTE", "POLICY", "BUDGET", "TOKEN", "COUNT", "ENABLED");
    private static final List<String> KEY_WORDS = List.of(
            "sk-learn", "pk_id", "KEY_ID", "api_key_id", "sk-image", "pk_test", "key_name", "secret_name", "token_type",
            "sk-rest", "hf_model", "KEY_PREFIX", "ghp_token_name", "xoxb_client", "AKIA_REGION", "sk-lib", "pk_live_id");
    private static final List<String> SENTENCES = List.of(
            "Please look at %s and tell me what it means.",
            "The deploy log ends with %s, is that expected?",
            "I copied this from the dashboard: %s",
            "Summarise the change identified by %s in two lines.",
            "Here is the value that the test printed, %s, and the one after it was different.",
            "Why does the reference %s appear twice in the output?",
            "```\nid: %s\nstatus: ok\n```",
            "Compare %s with the previous run and list what moved.");
    private static final List<String> DOCUMENTATION_EXAMPLES = List.of(
            "AKIAIOSFODNN7EXAMPLE",
            "ASIAIOSFODNN7EXAMPLE",
            "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            "AIzaSyDaGmWKa4JsXZ-HjGw7ISLn_3namBGewQe",
            "ghp_16C7e42F292c6912E7710c838347Ae178B4a",
            "sk_test_" + "4eC39HqLyjWDarjtT1zdp7dc");

    private record Prompt(String family, String text) {}

    private record Refused(String source, String value) {}

    private static final class Score {
        int truePositives;
        int falsePositives;
        int falseNegatives;
        int trueNegatives;

        void add(boolean positive, boolean found) {
            if (positive && found) {
                truePositives++;
            } else if (positive) {
                falseNegatives++;
            } else if (found) {
                falsePositives++;
            } else {
                trueNegatives++;
            }
        }

        String row(String name) {
            int positives = truePositives + falseNegatives;
            double precision = truePositives + falsePositives == 0 ? 0 : (double) truePositives / (truePositives + falsePositives);
            double recall = positives == 0 ? 0 : (double) truePositives / positives;
            double f1 = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
            return "| %s | %d | %d | %d | %d | %d | %.3f | %.3f | %.3f |"
                    .formatted(name, positives, truePositives, falseNegatives, falsePositives, trueNegatives, precision, recall, f1);
        }
    }

    public static void main(String[] args) throws IOException {
        for (int i = 0; i + 1 < args.length; i += 2) {
            switch (args[i]) {
                case "credData" -> credData(Path.of(args[i + 1]));
                case "ordinary" -> ordinary(Path.of(args[i + 1]));
                default -> throw new IllegalArgumentException("unknown set " + args[i]);
            }
        }
    }

    private static boolean refuses(String text) {
        return new Redactor(Set.of(Detector.SECRET), Set.of()).check(text).isPresent();
    }

    private static String found(String text) {
        Redactor redactor = new Redactor(Set.of(), Set.of(Detector.SECRET));
        redactor.redact(text);
        String value = redactor.placeholders().restore("[SECRET_1]");
        return value.length() > 12 ? value.substring(0, 12) : value;
    }

    private static void credData(Path root) throws IOException {
        Score all = new Score();
        Map<String, Score> byCategory = new TreeMap<>();
        Map<Path, List<String>> files = new HashMap<>();
        int skipped = 0;
        try (Stream<Path> metas = Files.list(root.resolve("meta"))) {
            for (Path meta : metas.filter(path -> path.toString().endsWith(".csv")).sorted().toList()) {
                List<String> lines = Files.readAllLines(meta, StandardCharsets.UTF_8);
                List<String> header = fields(lines.getFirst());
                int path = header.indexOf("FilePath");
                int start = header.indexOf("LineStart");
                int end = header.indexOf("LineEnd");
                int truth = header.indexOf("GroundTruth");
                int category = header.indexOf("Category");
                for (String line : lines.subList(1, lines.size())) {
                    if (line.isBlank()) {
                        continue;
                    }
                    List<String> row = fields(line);
                    String label = row.get(truth);
                    if (!label.equals("T") && !label.equals("F")) {
                        skipped++;
                        continue;
                    }
                    List<String> content = files.computeIfAbsent(root.resolve(row.get(path)), MeasureSecrets::readLines);
                    int from = Integer.parseInt(row.get(start));
                    int to = Math.min(Integer.parseInt(row.get(end)), content.size());
                    if (content.isEmpty() || from < 1 || from > to) {
                        skipped++;
                        continue;
                    }
                    boolean found = refuses(String.join("\n", content.subList(from - 1, to)));
                    boolean positive = label.equals("T");
                    all.add(positive, found);
                    byCategory.computeIfAbsent(row.get(category), name -> new Score()).add(positive, found);
                }
            }
        }
        System.out.println("## CredData labelled lines");
        System.out.println();
        System.out.println("Rows skipped (label other than T or F, or file or line missing): " + skipped);
        System.out.println();
        System.out.println("| Category | Positives | Found | Missed | False positives | True negatives | Precision | Recall | F1 |");
        System.out.println("|---|---|---|---|---|---|---|---|---|");
        System.out.println(all.row("All"));
        byCategory.forEach((name, score) -> System.out.println(score.row(name)));
        System.out.println();
    }

    private static List<String> readLines(Path path) {
        try {
            return new ArrayList<>(Files.readAllLines(path, StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            return List.of();
        }
    }

    private static List<String> fields(String line) {
        List<String> fields = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    current.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (c == ',' && !quoted) {
                fields.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        fields.add(current.toString());
        return fields;
    }

    private static void ordinary(Path root) throws IOException {
        List<Prompt> prompts = prompts();
        List<Prompt> documents = documents(root);
        List<Prompt> examples = DOCUMENTATION_EXAMPLES.stream()
                .map(value -> new Prompt("example", "export KEY=" + value))
                .toList();
        System.out.println("## Must not refuse");
        System.out.println();
        report("Generated prompts", prompts, true);
        report("Fennas docs and code", documents, true);
        System.out.println("## Documentation examples");
        System.out.println();
        report("Examples vendors publish", examples, false);
    }

    private static void report(String name, List<Prompt> set, boolean byFamily) {
        List<Refused> refused = new ArrayList<>();
        Map<String, Integer> families = new TreeMap<>();
        for (Prompt prompt : set) {
            if (refuses(prompt.text())) {
                families.merge(prompt.family(), 1, Integer::sum);
                if (refused.size() < SHOWN) {
                    refused.add(new Refused(prompt.family(), found(prompt.text())));
                }
            }
        }
        int count = families.values().stream().mapToInt(Integer::intValue).sum();
        System.out.println("%s: %d texts, %d refused (%.3f%%)".formatted(name, set.size(), count, 100.0 * count / set.size()));
        System.out.println();
        if (byFamily && !families.isEmpty()) {
            families.forEach((family, n) -> System.out.println("- " + family + ": " + n));
            System.out.println();
        }
        refused.forEach(item -> System.out.println("- " + item.source() + " | " + item.value()));
        if (!refused.isEmpty()) {
            System.out.println();
        }
    }

    private static List<Prompt> documents(Path root) throws IOException {
        List<Prompt> documents = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                boolean wanted = relative.startsWith("docs/") || relative.matches("[^/]+/src/main/.*");
                boolean skipped = relative.contains("/node_modules/")
                        || relative.contains("/target/")
                        || relative.endsWith("secret-rules.tsv");
                if (!wanted || skipped) {
                    continue;
                }
                try {
                    documents.add(new Prompt(relative, Files.readString(file)));
                } catch (MalformedInputException e) {
                    continue;
                }
            }
        }
        return documents;
    }

    private static List<Prompt> prompts() {
        Random random = new Random(20261208L);
        Map<String, Function<Random, String>> families = new LinkedHashMap<>();
        families.put("git sha", r -> random(r, HEX, 40));
        families.put("sha256 digest", r -> random(r, HEX, 64));
        families.put("sha512 digest", r -> random(r, HEX, 128));
        families.put("uuid v4", MeasureSecrets::uuidV4);
        families.put("uuid v7", MeasureSecrets::uuidV7);
        families.put("base64", r -> Base64.getEncoder().encodeToString(bytes(r, 16 + r.nextInt(1009))));
        families.put("base64url", r -> Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(r, 16 + r.nextInt(1009))));
        families.put("image digest", r -> "sha256:" + random(r, HEX, 64));
        families.put("npm integrity", r -> "sha512-" + Base64.getEncoder().encodeToString(bytes(r, 64)));
        families.put("go sum", r -> "h1:" + Base64.getEncoder().encodeToString(bytes(r, 32)));
        families.put("msg id", r -> "msg_01" + random(r, ALNUM, 22));
        families.put("chatcmpl id", r -> "chatcmpl-" + random(r, ALNUM, 29));
        families.put("toolu id", r -> "toolu_01" + random(r, ALNUM, 22));
        families.put("call id", r -> "call_" + random(r, ALNUM, 24));
        families.put("file id", r -> "file-" + random(r, ALNUM, 22));
        families.put("cus id", r -> "cus_" + random(r, ALNUM, 14));
        families.put("pi id", r -> "pi_" + random(r, ALNUM, 24));
        families.put("checkout session", r -> "cs_test_" + random(r, ALNUM, 58));
        families.put("constant", MeasureSecrets::constant);
        families.put("key-like word", r -> KEY_WORDS.get(r.nextInt(KEY_WORDS.size())));
        List<Function<Random, String>> makers = new ArrayList<>(families.values());
        List<String> names = new ArrayList<>(families.keySet());
        List<Prompt> prompts = new ArrayList<>();
        for (int i = 0; i < PROMPTS; i++) {
            int family = i % makers.size();
            String value = makers.get(family).apply(random);
            String sentence = SENTENCES.get(random.nextInt(SENTENCES.size())).formatted(value);
            prompts.add(new Prompt(names.get(family), sentence));
        }
        return prompts;
    }

    private static String random(Random random, String alphabet, int length) {
        StringBuilder out = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            out.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return out.toString();
    }

    private static byte[] bytes(Random random, int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String uuidV4(Random random) {
        String hex = random(random, HEX, 32);
        return "%s-%s-4%s-%s%s-%s".formatted(
                hex.substring(0, 8), hex.substring(8, 12), hex.substring(13, 16),
                "89ab".charAt(random.nextInt(4)), hex.substring(17, 20), hex.substring(20));
    }

    private static String uuidV7(Random random) {
        String hex = random(random, HEX, 32);
        String time = "%012x".formatted(1_700_000_000_000L + random.nextInt(100_000_000));
        return "%s-%s-7%s-%s%s-%s".formatted(
                time.substring(0, 8), time.substring(8), hex.substring(13, 16),
                "89ab".charAt(random.nextInt(4)), hex.substring(17, 20), hex.substring(20));
    }

    private static String constant(Random random) {
        int words = 4 + random.nextInt(8);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < words; i++) {
            parts.add(WORDS.get(random.nextInt(WORDS.size())));
        }
        return String.join("_", parts);
    }
}
