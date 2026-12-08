package io.github.jamalakhras.fennas.core.redact;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class Secrets {

    private static final Comparator<Span> BY_START_THEN_LONGEST = Comparator.comparingInt(Span::start)
            .thenComparing(Comparator.comparingInt(Span::end).reversed());

    private Secrets() {}

    static void find(String text, List<Span> spans, ScanBudget budget) {
        List<Span> found = new ArrayList<>();
        Patterns.secrets(text, found);
        SecretRules.bundled().find(text, found, budget);
        found.sort(BY_START_THEN_LONGEST);
        int reach = 0;
        for (Span span : found) {
            if (span.end() > reach) {
                spans.add(span);
                reach = span.end();
            }
        }
    }
}
