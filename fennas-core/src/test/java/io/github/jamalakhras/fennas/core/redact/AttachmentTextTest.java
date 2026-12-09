package io.github.jamalakhras.fennas.core.redact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AttachmentTextTest {

    private static final AttachmentText.Box BOX = new AttachmentText.Box(0, 1, 2, 3, 4);

    private static List<AttachmentText.Word> words() {
        return new ArrayList<>(
                List.of(new AttachmentText.Word("4111", 0, BOX), new AttachmentText.Word("1111", 0, BOX)));
    }

    @Test
    void keepsOneCandidatePartPerWord() {
        var text = new AttachmentText(words(), List.of(List.of("4111 ", "1111"), List.of("4111", "1111")));

        assertThat(text.candidates()).hasSize(2);
        assertThat(text.words()).hasSize(2);
    }

    @Test
    void refusesACandidateOfAnotherLength() {
        assertThatThrownBy(() -> new AttachmentText(words(), List.of(List.of("4111 1111"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void copiesItsWordsAndCandidates() {
        List<AttachmentText.Word> words = words();
        List<String> candidate = new ArrayList<>(List.of("4111 ", "1111"));
        List<List<String>> candidates = new ArrayList<>(List.of(candidate));
        var text = new AttachmentText(words, candidates);

        words.clear();
        candidate.set(0, "changed");
        candidates.clear();

        assertThat(text.words()).hasSize(2);
        assertThat(text.candidates()).containsExactly(List.of("4111 ", "1111"));
    }

    @Test
    void namesItsKind() {
        assertThat(new Attachment("p", "application/pdf", "").kind()).isEqualTo("PDF");
        assertThat(new Attachment("p", "image/png", "").kind()).isEqualTo("image");
        assertThat(new Attachment("p", "text/plain", "").kind()).isEqualTo("file");
    }
}
