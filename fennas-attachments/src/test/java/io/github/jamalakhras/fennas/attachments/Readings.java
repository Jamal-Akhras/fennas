package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.attachments.Candidates.Source;
import io.github.jamalakhras.fennas.attachments.Candidates.Sourced;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Box;
import io.github.jamalakhras.fennas.core.redact.AttachmentText.Word;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

final class Readings {

    private Readings() {}

    static List<Sourced> pixels(String... lines) {
        return of(Source.PIXELS, 0, lines);
    }

    static List<Sourced> typed(String... lines) {
        return of(Source.TYPED, 0, lines);
    }

    static List<Sourced> then(List<Sourced> first, Source source, String... lines) {
        List<Sourced> all = new ArrayList<>(first);
        int next = first.isEmpty() ? 0 : first.getLast().word().line() + 1;
        all.addAll(of(source, next, lines));
        return all;
    }

    private static List<Sourced> of(Source source, int firstLine, String... lines) {
        List<Sourced> words = new ArrayList<>();
        int line = firstLine;
        for (String text : lines) {
            int number = line;
            Pattern.compile(" ")
                    .splitAsStream(text)
                    .forEach(word -> words.add(new Sourced(new Word(word, number, new Box(0, 0, 0, 1, 1)), source)));
            line++;
        }
        return words;
    }

    static String joined(List<String> candidate) {
        return String.join("", candidate);
    }
}
