package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jamalakhras.fennas.attachments.MediaTypes.Format;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MediaTypesTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};

    @Test
    void acceptsEachFormatWithItsFirstBytes() {
        assertThat(MediaTypes.format("image/png", PNG)).isEqualTo(Format.PNG);
        assertThat(MediaTypes.format("image/jpeg", JPEG)).isEqualTo(Format.JPEG);
        assertThat(MediaTypes.format("image/jpg", JPEG)).isEqualTo(Format.JPEG);
        assertThat(MediaTypes.format("image/gif", "GIF89a".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo(Format.GIF);
        assertThat(MediaTypes.format("image/gif", "GIF87a".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo(Format.GIF);
        assertThat(MediaTypes.format("image/webp", "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1)))
                .isEqualTo(Format.WEBP);
        assertThat(MediaTypes.format("application/pdf", "%PDF-1.7\n".getBytes(StandardCharsets.US_ASCII)))
                .isEqualTo(Format.PDF);
    }

    @Test
    void refusesBytesThatAreTooShortOrDifferentForTheirFormat() {
        assertNot("image/png", "PNG", new byte[] {(byte) 0x89, 'P'});
        assertNot("image/jpeg", "JPEG", new byte[] {(byte) 0xFF});
        assertNot("image/gif", "GIF", "GIF90a".getBytes(StandardCharsets.US_ASCII));
        assertNot("image/webp", "WebP", "RIFF\0\0\0\0WAVEfmt ".getBytes(StandardCharsets.ISO_8859_1));
        assertNot("image/webp", "WebP", "RIFF".getBytes(StandardCharsets.US_ASCII));
        assertNot("application/pdf", "PDF", "%PD".getBytes(StandardCharsets.US_ASCII));
    }

    private static void assertNot(String mediaType, String label, byte[] bytes) {
        Fixtures.assertUnreadable(
                () -> MediaTypes.format(mediaType, bytes),
                Reason.UNREADABLE,
                "it is not a " + label + ", as its media type says");
    }

    @Test
    void refusesPngBytesLabelledJpeg() {
        Fixtures.assertUnreadable(
                () -> MediaTypes.format("image/jpeg", PNG),
                Reason.UNREADABLE,
                "it is not a JPEG, as its media type says");
    }

    @Test
    void refusesAMediaTypeItDoesNotRead() {
        Fixtures.assertUnreadable(
                () -> MediaTypes.format("image/heic", PNG),
                Reason.UNREADABLE,
                "its media type is not one Fennas reads");
        Fixtures.assertUnreadable(
                () -> MediaTypes.format("image/svg+xml", PNG),
                Reason.UNREADABLE,
                "its media type is not one Fennas reads");
    }

    @Test
    void doesNotEchoAnUntrustedMediaType() {
        Fixtures.assertUnreadable(
                () -> MediaTypes.format("sk-proj-" + "a1B2".repeat(12), PNG),
                Reason.UNREADABLE,
                "its media type is not one Fennas reads");
    }

    @Test
    void refusesDataThatIsNotBase64() {
        Fixtures.assertUnreadable(
                () -> MediaTypes.decode("not base64!"), Reason.UNREADABLE, "its data is not valid base64");
    }

    @Test
    void decodesBase64() {
        assertThat(MediaTypes.decode("AQID")).containsExactly(1, 2, 3);
    }

    @Test
    void findsAPdfHeaderAfterLeadingBytes() {
        byte[] junk = new byte[100];
        byte[] header = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        byte[] bytes = Arrays.copyOf(junk, junk.length + header.length);
        System.arraycopy(header, 0, bytes, junk.length, header.length);
        assertThat(MediaTypes.format("application/pdf", bytes)).isEqualTo(Format.PDF);
    }

    @Test
    void refusesAPdfWhoseHeaderIsPastTheFirstKilobyte() {
        byte[] bytes = new byte[2000];
        byte[] header = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(header, 0, bytes, 1500, header.length);
        Fixtures.assertUnreadable(
                () -> MediaTypes.format("application/pdf", bytes),
                Reason.UNREADABLE,
                "it is not a PDF, as its media type says");
    }
}
