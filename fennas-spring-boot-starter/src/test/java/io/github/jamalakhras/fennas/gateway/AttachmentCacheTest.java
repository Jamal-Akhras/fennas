package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class AttachmentCacheTest {

    @Test
    void evictsOldReadingsByRetainedTextEvenWhenWordCountsAreEqual() {
        AttachmentText concise = reading("report", 1);
        AttachmentText extended = reading("an OCR candidate for the number on a previously validated form", 7);
        FakeReader reader = new FakeReader().on("short", concise);
        for (int i = 0; i < 11; i++) {
            reader.on("long" + i, extended);
        }

        try (AttachmentReading attachments = new AttachmentReading(reader, 1, Duration.ofSeconds(5))) {
            assertThat(read(attachments, "short")).isEqualTo(concise);
            for (int i = 0; i < 11; i++) {
                assertThat(read(attachments, "long" + i)).isEqualTo(extended);
                assertThat(read(attachments, "short")).isEqualTo(concise);
            }
            assertThat(reader.calls()).isEqualTo(12);

            assertThat(read(attachments, "long10")).isEqualTo(extended);
            assertThat(reader.calls()).isEqualTo(12);
            assertThat(read(attachments, "long0")).isEqualTo(extended);
            assertThat(reader.calls()).isEqualTo(13);
        }
    }

    @Test
    void returnsButDoesNotCacheAnOversizedReading() {
        AttachmentText extended = reading("an OCR candidate for the number on a previously validated form", 10);
        FakeReader reader = new FakeReader().on("long", extended);

        try (AttachmentReading attachments = new AttachmentReading(reader, 1, Duration.ofSeconds(5))) {
            assertThat(read(attachments, "long")).isEqualTo(extended);
            assertThat(read(attachments, "long")).isEqualTo(extended);
            assertThat(reader.calls()).isEqualTo(2);
        }
    }

    private static AttachmentText reading(String part, int candidates) {
        String[] words = new String[2_000];
        Arrays.fill(words, "report");
        return FakeReader.text(Collections.nCopies(candidates, Collections.nCopies(words.length, part)), words);
    }

    private static AttachmentText read(AttachmentReading reader, String data) {
        AttachmentReading.Read result =
                reader.read("tenant", List.of(new Attachment("image", "image/png", data)), null);
        assertThat(result.refusal()).isNull();
        return Objects.requireNonNull(result.texts().get("image"));
    }
}
