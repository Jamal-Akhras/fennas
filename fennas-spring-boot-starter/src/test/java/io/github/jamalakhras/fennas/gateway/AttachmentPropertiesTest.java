package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class AttachmentPropertiesTest {

    private static AttachmentProperties properties(
            Duration time, @Nullable Integer threads, int pages, String languages) {
        return new AttachmentProperties(false, time, threads, pages, false, languages, null);
    }

    @Test
    void startsWithTheDocumentedDefaults() {
        AttachmentProperties defaults = new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("fennas.attachments", AttachmentProperties.class);

        assertThat(defaults.enabled()).isFalse();
        assertThat(defaults.maxReadTime()).isEqualTo(Duration.ofSeconds(30));
        assertThat(defaults.threads()).isNull();
        assertThat(defaults.maxPages()).isEqualTo(100);
        assertThat(defaults.ocrEveryPage()).isFalse();
        assertThat(defaults.languages()).isEqualTo("eng");
        assertThat(defaults.languageData()).isNull();
    }

    @Test
    void readsHalfTheProcessorsAtLeastOneWhenThreadsAreNotSet() {
        assertThat(properties(Duration.ofSeconds(30), null, 100, "eng").readers())
                .isEqualTo(Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
        assertThat(properties(Duration.ofSeconds(30), 7, 100, "eng").readers()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PT0S", "-PT1S", "PT10M1S"})
    void keepsTheReadTimeWithinBounds(String time) {
        assertThatThrownBy(() -> properties(Duration.parse(time), null, 100, "eng"))
                .hasMessage("fennas.attachments.max-read-time must be positive and at most 10m, was "
                        + Duration.parse(time));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 257})
    void keepsThreadsWithinBounds(int threads) {
        assertThatThrownBy(() -> properties(Duration.ofSeconds(30), threads, 100, "eng"))
                .hasMessage("fennas.attachments.threads must be between 1 and 256, was " + threads);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 601})
    void keepsPagesWithinBounds(int pages) {
        assertThatThrownBy(() -> properties(Duration.ofSeconds(30), null, pages, "eng"))
                .hasMessage("fennas.attachments.max-pages must be between 1 and 600, was " + pages);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ENG", "eng+", "eng deu", "eng,deu"})
    void requiresLanguageNamesJoinedByPlus(String languages) {
        assertThatThrownBy(() -> properties(Duration.ofSeconds(30), null, 100, languages))
                .hasMessage("fennas.attachments.languages must be Tesseract language names joined by +,"
                        + " such as eng+deu, was " + languages);
    }

    @Test
    void acceptsSeveralLanguages() {
        assertThat(properties(Duration.ofSeconds(30), null, 100, "eng+deu_frak")
                        .settings()
                        .languages())
                .containsExactly("eng", "deu_frak");
    }
}
