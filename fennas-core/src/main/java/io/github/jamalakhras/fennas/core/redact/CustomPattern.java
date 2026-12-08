package io.github.jamalakhras.fennas.core.redact;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class CustomPattern implements Detector.Finder {

    private static final String VALUE = "value";

    private final String detector;
    private final Pattern pattern;
    private final boolean valued;

    CustomPattern(String detector, Pattern pattern) {
        this.detector = detector;
        this.pattern = pattern;
        this.valued = pattern.namedGroups().containsKey(VALUE);
    }

    @Override
    public void find(String text, List<Span> spans, ScanBudget budget) {
        if (budget.spent()) {
            throw new ScanTimeoutException(detector);
        }
        Matcher matcher = pattern.matcher(new TimedText(detector, text, budget));
        while (matcher.find()) {
            int start = valued ? matcher.start(VALUE) : matcher.start();
            int end = valued ? matcher.end(VALUE) : matcher.end();
            if (end > start) {
                spans.add(new Span(start, end));
            }
        }
    }
}
