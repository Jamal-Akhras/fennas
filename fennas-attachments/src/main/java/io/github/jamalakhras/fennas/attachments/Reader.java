package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

final class Reader implements AttachmentReader {

    private final Engines engines;
    private final Images images;

    Reader(Engines engines, Images images) {
        this.engines = engines;
        this.images = images;
    }

    @Override
    public AttachmentText read(Attachment attachment, Instant deadline) {
        byte[] bytes = MediaTypes.decode(attachment.data());
        MediaTypes.Format format = MediaTypes.format(attachment.mediaType(), bytes);
        if (format == MediaTypes.Format.PDF) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be parsed");
        }
        List<AttachmentText.Word> words = images.read(bytes, format, deadline);
        return new AttachmentText(words, List.of(asRead(words)));
    }

    private static List<String> asRead(List<AttachmentText.Word> words) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < words.size(); i++) {
            AttachmentText.Word word = words.get(i);
            String separator = "";
            if (i + 1 < words.size()) {
                separator = words.get(i + 1).line() == word.line() ? " " : "\n";
            }
            parts.add(word.text() + separator);
        }
        return parts;
    }

    @Override
    public void close() {
        engines.close();
    }
}
