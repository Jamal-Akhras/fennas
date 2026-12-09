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
    private final Pdfs pdfs;

    Reader(Engines engines, Images images, Pdfs pdfs) {
        this.engines = engines;
        this.images = images;
        this.pdfs = pdfs;
    }

    @Override
    public AttachmentText read(Attachment attachment, Instant deadline) {
        byte[] bytes = MediaTypes.decode(attachment.data());
        MediaTypes.Format format = MediaTypes.format(attachment.mediaType(), bytes);
        List<Pdfs.Sourced> words = format == MediaTypes.Format.PDF
                ? readPdf(bytes, deadline)
                : images.read(bytes, format, deadline).stream()
                        .map(word -> new Pdfs.Sourced(word, Pdfs.Source.PIXELS))
                        .toList();
        return new AttachmentText(words.stream().map(Pdfs.Sourced::word).toList(), Candidates.of(words));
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

    private List<Pdfs.Sourced> readPdf(byte[] bytes, Instant deadline) {
        try {
            return pdfs.read(bytes, deadline);
        } catch (StackOverflowError e) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "it could not be parsed");
        }
    }

    @Override
    public void close() {
        engines.close();
    }
}
