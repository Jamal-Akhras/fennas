package io.github.jamalakhras.fennas.core.redact;

import java.util.List;

public record AttachmentText(List<Word> words, List<List<String>> candidates) {

    public AttachmentText {
        words = List.copyOf(words);
        candidates = candidates.stream().map(List::copyOf).toList();
        for (List<String> candidate : candidates) {
            if (candidate.size() != words.size()) {
                throw new IllegalArgumentException("A candidate must have one part per word, " + words.size()
                        + ", but it has " + candidate.size());
            }
        }
    }

    public record Word(String text, int line, Box box) {}

    public record Box(int page, double x, double y, double width, double height) {}
}
