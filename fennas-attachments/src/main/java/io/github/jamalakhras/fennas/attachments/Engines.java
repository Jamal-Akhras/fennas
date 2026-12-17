package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.tesseract.ETEXT_DESC;
import org.bytedeco.tesseract.ResultIterator;
import org.bytedeco.tesseract.StringVector;
import org.bytedeco.tesseract.TessBaseAPI;
import org.bytedeco.tesseract.global.tesseract;
import org.jspecify.annotations.Nullable;

class Engines implements AutoCloseable {

    record OcrWord(String text, int line, int left, int top, int right, int bottom) {}

    private final int threads;
    private final Path folder;
    private final String languages;
    private final BlockingQueue<TessBaseAPI> idle;
    private final List<TessBaseAPI> created = new ArrayList<>();
    private boolean closed;

    Engines(int threads, Path folder, List<String> languages) {
        this.threads = threads;
        this.folder = folder;
        this.languages = String.join("+", languages);
        this.idle = new ArrayBlockingQueue<>(threads);
    }

    List<OcrWord> read(BufferedImage gray, Instant deadline) {
        TessBaseAPI engine = lease(deadline);
        try {
            return recognise(engine, gray, deadline);
        } finally {
            engine.Clear();
            giveBack(engine);
        }
    }

    synchronized int created() {
        return created.size();
    }

    int pageSegMode() {
        TessBaseAPI engine = lease(Instant.now().plusSeconds(10));
        try {
            return engine.GetPageSegMode();
        } finally {
            giveBack(engine);
        }
    }

    private TessBaseAPI lease(Instant deadline) {
        TessBaseAPI engine = idle.poll();
        if (engine == null) {
            engine = open();
        }
        if (engine == null) {
            engine = waitForIdle(deadline);
        }
        return engine;
    }

    private synchronized @Nullable TessBaseAPI open() {
        if (closed) {
            throw new IllegalStateException("The reader is closed");
        }
        if (created.size() >= threads) {
            return null;
        }
        TessBaseAPI engine = new TessBaseAPI();
        engine.SetVariable("debug_file", System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null");
        if (engine.Init(folder.toString(), languages) != 0) {
            engine.deallocate();
            throw new IllegalStateException("Tesseract could not load the language data in " + folder);
        }
        try (StringVector loaded = new StringVector()) {
            // A traineddata file can request other languages internally. Check before the first Recognize call.
            engine.GetLoadedLanguagesAsVector(loaded);
            if (loaded.size() != 1 || !languages.equals(loaded.get(0).getString(StandardCharsets.UTF_8))) {
                throw new IllegalStateException("The bundled Tesseract reader must load only the requested language. "
                        + "Use language data without additional languages.");
            }
            engine.SetPageSegMode(tesseract.PSM_AUTO);
        } catch (RuntimeException | LinkageError failure) {
            end(engine);
            throw failure;
        }
        created.add(engine);
        return engine;
    }

    private TessBaseAPI waitForIdle(Instant deadline) {
        try {
            TessBaseAPI engine = idle.poll(remaining(deadline), TimeUnit.MILLISECONDS);
            if (engine == null) {
                throw outOfTime();
            }
            return engine;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw outOfTime();
        }
    }

    private static List<OcrWord> recognise(TessBaseAPI engine, BufferedImage gray, Instant deadline) {
        if (remaining(deadline) <= 0) {
            throw outOfTime();
        }
        byte[] pixels = ((DataBufferByte) gray.getRaster().getDataBuffer()).getData();
        engine.SetImage(pixels, gray.getWidth(), gray.getHeight(), 1, gray.getWidth());
        ETEXT_DESC monitor = new ETEXT_DESC();
        try {
            long remaining = remaining(deadline);
            if (remaining <= 0) {
                throw outOfTime();
            }
            monitor.set_deadline_msecs((int) Math.min(remaining, Integer.MAX_VALUE));
            if (engine.Recognize(monitor) != 0) {
                if (monitor.deadline_exceeded()) {
                    throw outOfTime();
                }
                throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be read");
            }
            return words(engine);
        } finally {
            monitor.deallocate();
        }
    }

    private static List<OcrWord> words(TessBaseAPI engine) {
        List<OcrWord> words = new ArrayList<>();
        ResultIterator iterator = engine.GetIterator();
        if (iterator == null) {
            return words;
        }
        try {
            int[] left = new int[1];
            int[] top = new int[1];
            int[] right = new int[1];
            int[] bottom = new int[1];
            int line = -1;
            boolean newLine = true;
            do {
                if (iterator.IsAtBeginningOf(tesseract.RIL_TEXTLINE)) {
                    newLine = true;
                }
                BytePointer pointer = iterator.GetUTF8Text(tesseract.RIL_WORD);
                if (pointer == null) {
                    continue;
                }
                String text = pointer.getString(StandardCharsets.UTF_8).strip();
                pointer.deallocate();
                if (text.isEmpty()) {
                    continue;
                }
                if (newLine) {
                    line++;
                    newLine = false;
                }
                iterator.BoundingBox(tesseract.RIL_WORD, left, top, right, bottom);
                words.add(new OcrWord(text, line, left[0], top[0], right[0], bottom[0]));
            } while (iterator.Next(tesseract.RIL_WORD));
        } finally {
            iterator.deallocate();
        }
        return words;
    }

    private static long remaining(Instant deadline) {
        return Duration.between(Instant.now(), deadline).toMillis();
    }

    private static UnreadableAttachmentException outOfTime() {
        return new UnreadableAttachmentException(Reason.OUT_OF_TIME, "ran out of time");
    }

    private synchronized void giveBack(TessBaseAPI engine) {
        if (closed) {
            end(engine);
        } else {
            idle.add(engine);
        }
    }

    private static void end(TessBaseAPI engine) {
        engine.End();
        engine.deallocate();
    }

    @Override
    public synchronized void close() {
        closed = true;
        TessBaseAPI engine;
        while ((engine = idle.poll()) != null) {
            end(engine);
        }
        created.clear();
    }
}
