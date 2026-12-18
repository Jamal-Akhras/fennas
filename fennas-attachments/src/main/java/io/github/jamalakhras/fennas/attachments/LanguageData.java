package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

final class LanguageData {

    private static final String BUNDLED = "eng";
    private static final String EXTENSION = ".traineddata";

    private LanguageData() {}

    static Path folder(AttachmentSettings settings, URL bundled) {
        Path folder = settings.languageData();
        if (folder == null) {
            List<String> others = settings.languages().stream()
                    .filter(l -> !l.equals(BUNDLED))
                    .toList();
            if (!others.isEmpty()) {
                throw new IllegalStateException("fennas.attachments.languages lists " + others
                        + ", so fennas.attachments.language-data must name a folder that holds their " + EXTENSION
                        + " files");
            }
            return bundledFolder(bundled);
        }
        for (String language : settings.languages()) {
            if (!Files.isReadable(folder.resolve(language + EXTENSION))) {
                throw new IllegalStateException(
                        "fennas.attachments.language-data has no " + language + EXTENSION + " in " + folder);
            }
        }
        return folder;
    }

    private static Path bundledFolder(URL bundled) {
        try {
            if (bundled.getProtocol().equals("file")) {
                return Objects.requireNonNull(Path.of(bundled.toURI()).getParent());
            }
            Path folder = Files.createTempDirectory("fennas-tessdata");
            URLConnection connection = bundled.openConnection();
            connection.setUseCaches(false);
            try (InputStream in = connection.getInputStream()) {
                Path file = folder.resolve(BUNDLED + EXTENSION);
                folder.toFile().deleteOnExit();
                file.toFile().deleteOnExit();
                Files.copy(in, file);
            }
            return folder;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }
}
