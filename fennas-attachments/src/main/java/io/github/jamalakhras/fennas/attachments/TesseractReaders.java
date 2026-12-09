package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentReaders;
import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import org.bytedeco.javacpp.Loader;

public final class TesseractReaders implements AttachmentReaders {

    private static final System.Logger LOG = System.getLogger(TesseractReaders.class.getName());

    @Override
    public AttachmentReader open(AttachmentSettings settings) {
        useFontCache(Path.of(System.getProperty("java.io.tmpdir")));
        URL bundled = Objects.requireNonNull(TesseractReaders.class.getResource("eng.traineddata"));
        Path folder = LanguageData.folder(settings, bundled);
        Engines engines = new Engines(settings.threads(), folder, settings.languages());
        Images images = new Images(engines);
        try {
            checkWarmUp(images, folder);
        } catch (UnsatisfiedLinkError e) {
            engines.close();
            throw explain(e, cacheFolder());
        } catch (RuntimeException e) {
            engines.close();
            throw e;
        }
        return new Reader(engines, images, new Pdfs(images, settings.maxPages(), settings.ocrEveryPage()));
    }

    static void useFontCache(Path base) {
        if (System.getProperty("pdfbox.fontcache") != null) {
            return;
        }
        Path folder = base.resolve("fennas-pdfbox");
        try {
            Files.createDirectories(folder);
            System.setProperty("pdfbox.fontcache", folder.toString());
        } catch (IOException e) {
            LOG.log(Level.INFO, "PDFBox keeps no font cache, because {0} cannot be created", folder);
        }
    }

    static IllegalStateException explain(UnsatisfiedLinkError error, String folder) {
        String message = String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT);
        if (message.contains("failed to map segment") || message.contains("operation not permitted")) {
            return new IllegalStateException("Fennas could not load its OCR engine from " + folder
                    + ", because that folder does not allow running code (it is probably mounted noexec)."
                    + " Start Java with -Dorg.bytedeco.javacpp.cachedir set to a folder that does");
        }
        return new IllegalStateException("Fennas could not load Tesseract on " + System.getProperty("os.name") + " "
                + System.getProperty("os.arch") + ": " + error.getMessage());
    }

    private static String cacheFolder() {
        try {
            return Loader.getCacheDir().toString();
        } catch (IOException e) {
            return "the JavaCPP cache folder";
        }
    }

    private static void checkWarmUp(Images images, Path folder) {
        byte[] bytes;
        try (InputStream in = TesseractReaders.class.getResourceAsStream("warm-up.png")) {
            bytes = Objects.requireNonNull(in).readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String text = images.read(bytes, MediaTypes.Format.PNG, Instant.now().plusSeconds(60)).stream()
                .map(AttachmentText.Word::text)
                .collect(Collectors.joining(" "));
        if (!text.contains("Fennas")) {
            throw new IllegalStateException("Tesseract read its test image as '" + text + "', so the language data in "
                    + folder + " is not usable");
        }
    }
}
