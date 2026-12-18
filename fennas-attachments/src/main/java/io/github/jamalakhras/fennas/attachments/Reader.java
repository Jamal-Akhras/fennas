package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.time.Instant;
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
        // The bundled PDFBox release cannot safely parse untrusted PDFs (PDFBOX-6265).
        if (attachment.mediaType().equals("application/pdf")) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "PDF inspection is unavailable");
        }
        byte[] bytes = MediaTypes.decode(attachment.data());
        MediaTypes.Format format = MediaTypes.format(attachment.mediaType(), bytes);
        List<AttachmentText.Word> words = images.read(bytes, format, deadline);
        List<Candidates.Sourced> sourced = words.stream()
                .map(word -> new Candidates.Sourced(word, Candidates.Source.PIXELS))
                .toList();
        return new AttachmentText(words, Candidates.of(sourced));
    }

    @Override
    public Attachment cover(Attachment attachment, List<Cover> covers, Instant deadline) {
        byte[] bytes = MediaTypes.decode(attachment.data());
        MediaTypes.Format format = MediaTypes.format(attachment.mediaType(), bytes);
        if (format == MediaTypes.Format.PDF) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be covered");
        }
        return Images.cover(attachment.path(), bytes, format, covers, deadline);
    }

    @Override
    public void close() {
        engines.close();
    }
}
