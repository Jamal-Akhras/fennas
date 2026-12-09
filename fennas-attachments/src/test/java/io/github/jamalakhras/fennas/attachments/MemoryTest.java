package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

@EnabledOnOs(OS.LINUX)
@EnabledIfSystemProperty(named = "fennas.measure", matches = "true")
@Timeout(600)
class MemoryTest {

    private static final int READERS = 4;

    private static long megabytes(String field) throws IOException {
        for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
            if (line.startsWith(field + ":")) {
                return Long.parseLong(line.replaceAll("\\D", "")) / 1024;
            }
        }
        throw new IllegalStateException(field + " is not in /proc/self/status");
    }

    private static void startPeakAgain() throws IOException {
        System.gc();
        Files.writeString(Path.of("/proc/self/clear_refs"), "5");
    }

    private static void report(String stage) throws IOException {
        System.out.println(
                "memory " + stage + ": VmHWM " + megabytes("VmHWM") + " MB, VmRSS " + megabytes("VmRSS") + " MB");
    }

    private static String[] lines() {
        String[] lines = new String[50];
        for (int i = 0; i < lines.length; i++) {
            lines[i] = "Contact jane@example.com about invoice " + (4500 + i);
        }
        return lines;
    }

    private static void readTogether(AttachmentReader reader, Attachment attachment, int count) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(count)) {
            List<Future<?>> reads = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                reads.add(
                        pool.submit(() -> reader.read(attachment, Instant.now().plusSeconds(120))));
            }
            for (Future<?> read : reads) {
                read.get();
            }
        }
    }

    @Test
    void measuresTheProcessWhileTheReaderIsBusy() throws Exception {
        Attachment largest =
                Fixtures.attachment("image/png", Fixtures.encode(Fixtures.text(5152, 5152, 60, lines()), "png"));
        Attachment page = Fixtures.attachment(
                "application/pdf", PdfFixtures.scannedPages(1, Fixtures.text(1240, 1754, 30, lines())));
        try (AttachmentReader reader = new TesseractReaders().open(Fixtures.settings(READERS))) {
            startPeakAgain();
            report("after warm-up");

            startPeakAgain();
            readTogether(reader, largest, 1);
            report("one reader on the 5152 x 5152 image");

            startPeakAgain();
            readTogether(reader, page, 1);
            report("one reader on an A4 page rendered for OCR");

            startPeakAgain();
            readTogether(reader, largest, READERS);
            report(READERS + " readers on the 5152 x 5152 image");

            startPeakAgain();
            readTogether(reader, page, READERS);
            report(READERS + " readers on an A4 page rendered for OCR");

            assertThat(megabytes("VmRSS")).isPositive();
        }
    }
}
