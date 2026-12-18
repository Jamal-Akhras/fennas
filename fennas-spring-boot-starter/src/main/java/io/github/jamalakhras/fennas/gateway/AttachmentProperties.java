package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The {@code fennas.attachments.*} properties, for reading the images and PDFs inside a request. A value outside its
 * range fails startup with an {@link IllegalArgumentException}.
 *
 * @param enabled whether to enable the native image OCR beta on this gateway; for trusted inputs only
 * @param maxReadTime the longest all the images and PDFs of one request may take to read, more than 0 and at most 10
 *     minutes
 * @param threads how many files are read at once, from 1 to 256; half the processors, at least 1, when not set
 * @param maxPages the most pages a PDF may have, from 1 to 600
 * @param ocrEveryPage whether every page of a PDF is read as an image, not only the pages with little or no text
 * @param languages the requested OCR languages; the bundled Tesseract 5.5.3 reader accepts one language only
 * @param languageData a folder with one {@code .traineddata} file for each language; the English data that ships with
 *     the reader when not set
 */
@ConfigurationProperties("fennas.attachments")
public record AttachmentProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("30s") Duration maxReadTime,
        @Nullable Integer threads,
        @DefaultValue("100") int maxPages,
        boolean ocrEveryPage,
        @DefaultValue("eng") String languages,
        @Nullable Path languageData) {

    private static final Duration LONGEST_READ = Duration.ofMinutes(10);
    private static final Pattern LANGUAGES = Pattern.compile("[a-z_]+(\\+[a-z_]+)*");

    public AttachmentProperties {
        if (maxReadTime.isZero() || maxReadTime.isNegative() || maxReadTime.compareTo(LONGEST_READ) > 0) {
            throw new IllegalArgumentException(
                    "fennas.attachments.max-read-time must be positive and at most 10m, was " + maxReadTime);
        }
        if (threads != null && (threads < 1 || threads > 256)) {
            throw new IllegalArgumentException("fennas.attachments.threads must be between 1 and 256, was " + threads);
        }
        if (maxPages < 1 || maxPages > 600) {
            throw new IllegalArgumentException(
                    "fennas.attachments.max-pages must be between 1 and 600, was " + maxPages);
        }
        if (!LANGUAGES.matcher(languages).matches()) {
            throw new IllegalArgumentException(
                    "fennas.attachments.languages must be Tesseract language names joined by +, such as eng+deu, was "
                            + languages);
        }
    }

    int readers() {
        return threads != null ? threads : Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
    }

    AttachmentSettings settings() {
        return new AttachmentSettings(readers(), maxPages, ocrEveryPage, List.of(languages.split("\\+")), languageData);
    }
}
