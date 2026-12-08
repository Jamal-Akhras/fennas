import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public class CheckSecretRules {

    private static final int LENGTH = 100_000;
    private static final ThreadMXBean THREAD = ManagementFactory.getThreadMXBean();
    private static final int RUNS = 7;
    private static final long CUT_OFF = 500_000_000L;
    private static final long LIMIT = 100_000_000L;
    private static final long NEAR_LOW = 60_000_000L;
    private static final long NEAR_HIGH = 140_000_000L;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/=_-.";
    private static final List<String> UNITS =
            List.of("a", "A", "0", "_", "-", ".", " ", "\n", "=", "a=", "\"a\"", "eyJ", "ey", "key=", "-----BEGIN ");

    private static final class OutOfTime extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }

    private static final class TimedText implements CharSequence {

        private final String text;
        private final long deadline;
        private int reads;

        TimedText(String text, long deadline) {
            this.text = text;
            this.deadline = deadline;
        }

        @Override
        public char charAt(int index) {
            if (++reads % 1024 == 0 && System.nanoTime() > deadline) {
                throw new OutOfTime();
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

    public static void main(String[] args) throws Exception {
        String random = randomText(new Random(1));
        List<String> common = new ArrayList<>();
        common.add(random);
        for (String unit : UNITS) {
            common.add(unit.repeat(LENGTH / unit.length()));
        }
        List<Long> times = new ArrayList<>();
        String slowestId = "";
        long slowest = 0;
        for (String line : Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8)) {
            String[] fields = line.split("\t", -1);
            String id = fields[0];
            boolean exception = id.endsWith("!");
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
            if (exception) {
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
                worst = Math.max(worst, fastest(pattern, input));
            }
            times.add(worst);
            if (worst > slowest) {
                slowest = worst;
                slowestId = id;
            }
            if (worst > LIMIT) {
                System.out.println(id + "\tslow: " + worst / 1_000_000 + " ms on " + LENGTH + " characters");
            }
            if (worst >= NEAR_LOW && worst <= NEAR_HIGH) {
                System.err.println(id + "\tnear the limit: " + millis(worst));
            }
        }
        times.sort(null);
        System.err.println("rules timed " + times.size() + ", median " + millis(times.get(times.size() / 2))
                + " ms, 95th percentile " + millis(times.get(times.size() * 95 / 100)) + " ms, slowest " + slowestId
                + " " + millis(slowest) + " ms");
    }

    private static long fastest(Pattern pattern, String input) {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < RUNS; i++) {
            best = Math.min(best, run(pattern, input));
        }
        return best;
    }

    private static long run(Pattern pattern, String input) {
        long started = THREAD.getCurrentThreadCpuTime();
        try {
            Matcher matcher = pattern.matcher(new TimedText(input, System.nanoTime() + CUT_OFF));
            while (matcher.find()) {}
        } catch (OutOfTime | StackOverflowError e) {
            return CUT_OFF;
        }
        return THREAD.getCurrentThreadCpuTime() - started;
    }

    private static String randomText(Random random) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < LENGTH; i++) {
            text.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return text.toString();
    }

    private static String millis(long nanos) {
        return String.valueOf(nanos / 1_000_000);
    }
}
