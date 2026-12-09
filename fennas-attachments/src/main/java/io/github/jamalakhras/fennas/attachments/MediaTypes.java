package io.github.jamalakhras.fennas.attachments;

import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.util.Base64;

final class MediaTypes {

    private static final int PDF_HEADER_WINDOW = 1024;

    enum Format {
        PNG("PNG"),
        JPEG("JPEG"),
        GIF("GIF"),
        WEBP("WebP"),
        PDF("PDF");

        private final String label;

        Format(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }
    }

    private MediaTypes() {}

    static byte[] decode(String data) {
        try {
            return Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException e) {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "its data is not valid base64");
        }
    }

    static Format format(String mediaType, byte[] bytes) {
        Format format = switch (mediaType) {
            case "image/png" -> Format.PNG;
            case "image/jpeg", "image/jpg" -> Format.JPEG;
            case "image/gif" -> Format.GIF;
            case "image/webp" -> Format.WEBP;
            case "application/pdf" -> Format.PDF;
            default ->
                throw new UnreadableAttachmentException(
                        Reason.UNREADABLE,
                        "its media type '" + Decision.quote(mediaType) + "' is not one Fennas reads");
        };
        if (!startsLike(format, bytes)) {
            throw new UnreadableAttachmentException(
                    Reason.UNREADABLE, "it is not a " + format.label() + ", as its media type says");
        }
        return format;
    }

    private static boolean startsLike(Format format, byte[] bytes) {
        return switch (format) {
            case PNG -> startsWith(bytes, 0, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A);
            case JPEG -> startsWith(bytes, 0, 0xFF, 0xD8, 0xFF);
            case GIF ->
                startsWith(bytes, 0, 'G', 'I', 'F', '8', '7', 'a')
                        || startsWith(bytes, 0, 'G', 'I', 'F', '8', '9', 'a');
            case WEBP -> startsWith(bytes, 0, 'R', 'I', 'F', 'F') && startsWith(bytes, 8, 'W', 'E', 'B', 'P');
            case PDF -> findPdfHeader(bytes);
        };
    }

    private static boolean findPdfHeader(byte[] bytes) {
        int last = Math.min(bytes.length, PDF_HEADER_WINDOW) - 5;
        for (int i = 0; i <= last; i++) {
            if (startsWith(bytes, i, '%', 'P', 'D', 'F', '-')) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWith(byte[] bytes, int offset, int... expected) {
        if (bytes.length < offset + expected.length) {
            return false;
        }
        for (int i = 0; i < expected.length; i++) {
            if ((bytes[offset + i] & 0xFF) != expected[i]) {
                return false;
            }
        }
        return true;
    }
}
