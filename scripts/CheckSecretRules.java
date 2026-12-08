import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class CheckSecretRules {

    private static final int LENGTH = 100_000;
    private static final long LIMIT = 60;
    private static final long NEAR = LIMIT * 8 / 10;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=_-.";
    private static final List<String> UNITS =
            List.of("a", "A", "0", "_", "-", ".", " ", "\n", "=", "a=", "\"a\"", "eyJ", "ey", "key=", "-----BEGIN ");

    private static final class TooManyReads extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }

    private static final class CountedText implements CharSequence {

        private final String text;
        private final long most;
        private long reads;

        CountedText(String text, long most) {
            this.text = text;
            this.most = most;
        }

        @Override
        public char charAt(int index) {
            if (++reads > most) {
                throw new TooManyReads();
            }
            return text.charAt(index);
        }

        @Override
        public int length() {
            return text.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return text.subSequence(start, end);
        }

        @Override
        public String toString() {
            return text;
        }
    }

    private record Weight(String id, long perCharacter) {}

    public static void main(String[] args) throws Exception {
        String random = randomText(new Random(1));
        List<String> common = new ArrayList<>();
        common.add(random);
        for (String unit : UNITS) {
            common.add(unit.repeat(LENGTH / unit.length()));
        }
        List<Weight> weights = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8)) {
            String[] fields = line.split("\t", -1);
            String id = fields[0];
            Pattern pattern;
            try {
                pattern = Pattern.compile(fields[1]);
            } catch (PatternSyntaxException e) {
                System.out.println(id + "\tdoes not compile: " + e.getDescription());
                continue;
            }
            if (pattern.matcher("").find()) {
                System.out.println(id + "\tmatches empty text");
                continue;
            }
            if (id.endsWith("!")) {
                continue;
            }
            List<String> inputs = new ArrayList<>(common);
            String[] starts = fields[2].split("\u0001");
            for (int i = 0; i < Math.min(3, starts.length); i++) {
                String start = starts[i];
                inputs.add(start.repeat(LENGTH / start.length()));
                inputs.add(start + "a".repeat(LENGTH));
                inputs.add(start + random);
                inputs.add((start + "a".repeat(40) + " ").repeat(LENGTH / (start.length() + 41)));
            }
            long worst = 0;
            for (String input : inputs) {
                worst = Math.max(worst, readsPerCharacter(pattern, input));
            }
            weights.add(new Weight(id, worst));
            if (worst > LIMIT) {
                System.out.println(id + "\tslow: over " + LIMIT + " reads per character on " + LENGTH + " characters");
            } else if (worst >= NEAR) {
                System.err.println(id + "\tnear the limit: " + worst + " reads per character");
            }
        }
        weights.sort(Comparator.comparingLong(Weight::perCharacter));
        Weight heaviest = weights.get(weights.size() - 1);
        System.err.println("rules measured " + weights.size() + ", median "
                + weights.get(weights.size() / 2).perCharacter() + " reads per character, 95th percentile "
                + weights.get(weights.size() * 95 / 100).perCharacter() + ", heaviest " + heaviest.id() + " "
                + heaviest.perCharacter());
    }

    private static long readsPerCharacter(Pattern pattern, String input) {
        CountedText text = new CountedText(input, LIMIT * input.length());
        try {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {}
        } catch (TooManyReads | StackOverflowError e) {
            return LIMIT + 1;
        }
        return text.reads / input.length();
    }

    private static String randomText(Random random) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < LENGTH; i++) {
            text.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return text.toString();
    }
}
