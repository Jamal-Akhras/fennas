package io.github.jamalakhras.fennas.core.redact;

import java.nio.file.Path;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record AttachmentSettings(
        int threads,
        int maxPages,
        boolean ocrEveryPage,
        List<String> languages,
        @Nullable Path languageData) {}
