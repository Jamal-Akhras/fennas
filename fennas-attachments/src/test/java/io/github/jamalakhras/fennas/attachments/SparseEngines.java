package io.github.jamalakhras.fennas.attachments;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.tesseract.TessBaseAPI;
import org.bytedeco.tesseract.global.tesseract;

final class SparseEngines extends Engines {

    private final TessBaseAPI api = new TessBaseAPI();

    SparseEngines() {
        super(1, Fixtures.dataFolder(), List.of("eng"));
        api.SetVariable("debug_file", System.getProperty("os.name").startsWith("Windows") ? "NUL" : "/dev/null");
        if (api.Init(Fixtures.dataFolder().toString(), "eng") != 0) {
            throw new IllegalStateException("Tesseract could not load the language data");
        }
        api.SetPageSegMode(tesseract.PSM_SPARSE_TEXT);
    }

    @Override
    List<OcrWord> read(BufferedImage gray, Instant deadline) {
        byte[] pixels = ((DataBufferByte) gray.getRaster().getDataBuffer()).getData();
        api.SetImage(pixels, gray.getWidth(), gray.getHeight(), 1, gray.getWidth());
        BytePointer pointer = api.GetUTF8Text();
        String text = pointer.getString(StandardCharsets.UTF_8);
        pointer.deallocate();
        api.Clear();
        return Arrays.stream(text.split("\\s+"))
                .filter(word -> !word.isEmpty())
                .map(word -> new OcrWord(word, 0, 0, 0, 1, 1))
                .toList();
    }

    @Override
    public synchronized void close() {
        api.End();
        api.deallocate();
        super.close();
    }
}
