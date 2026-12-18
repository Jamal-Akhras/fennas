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
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bytedeco.javacpp.Loader;

public final class TesseractReaders implements AttachmentReaders {

    private static final System.Logger LOG = System.getLogger(TesseractReaders.class.getName());
    private static final int MAX_CAUSE_DEPTH = 16;
    private static final Pattern SINGLE_LANGUAGE = Pattern.compile("[a-z_]+");

    @Override
    public AttachmentReader open(AttachmentSettings settings) {
        if (settings.languages().size() != 1
                || !SINGLE_LANGUAGE.matcher(settings.languages().getFirst()).matches()) {
            throw new IllegalStateException("The bundled Tesseract reader requires one OCR language. "
                    + "Set fennas.attachments.languages to a single language such as eng; "
                    + "multilingual recognition is disabled with Tesseract 5.5.3.");
        }
        useFontCache(Path.of(System.getProperty("java.io.tmpdir")));
        URL bundled = Objects.requireNonNull(TesseractReaders.class.getResource("eng.traineddata"));
        Path folder = LanguageData.folder(settings, bundled);
        Engines engines = new Engines(settings.threads(), folder, settings.languages());
        Images images = new Images(engines);
        try {
            checkWarmUp(images, folder);
        } catch (LinkageError e) {
            engines.close();
            if (e instanceof UnsatisfiedLinkError || noExecCause(e)) {
                throw explain(e, cacheFolder());
            }
            throw e;
        } catch (RuntimeException e) {
            engines.close();
            if (noExecCause(e)) {
                throw explain(e, cacheFolder());
            }
            throw e;
        }
        LOG.log(Level.INFO, "The bundled reader inspects images only; PDF inspection is unavailable");
        return new Reader(engines, images);
    }

    static synchronized void useFontCache(Path base) {
        if (System.getProperty("pdfbox.fontcache") != null) {
            return;
        }
        try {
            Path folder = Files.createTempDirectory(base, "fennas-pdfbox-");
            folder.toFile().deleteOnExit();
            folder.resolve(".pdfbox.cache").toFile().deleteOnExit();
            System.setProperty("pdfbox.fontcache", folder.toString());
        } catch (IOException e) {
            LOG.log(Level.INFO, "Could not create a private PDFBox font cache folder in {0}", base);
        }
    }

    static IllegalStateException explain(Throwable error, String folder) {
        if (noExecCause(error)) {
            return new IllegalStateException("Fennas could not load its OCR engine from " + folder
                    + ", because that folder does not allow running code (it is probably mounted noexec)."
                    + " Start Java with -Dorg.bytedeco.javacpp.cachedir set to a folder that does");
        }
        return new IllegalStateException("Fennas could not load Tesseract on " + System.getProperty("os.name") + " "
                + System.getProperty("os.arch") + ": " + error.getMessage());
    }

    private static boolean noExecCause(Throwable error) {
        Throwable cause = error;
        for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++, cause = cause.getCause()) {
            String message = String.valueOf(cause.getMessage()).toLowerCase(Locale.ROOT);
            if (message.contains("failed to map segment") || message.contains("operation not permitted")) {
                return true;
            }
        }
        return false;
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
