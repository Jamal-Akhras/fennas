package io.github.jamalakhras.fennas.attachments;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

final class Orientation {

    private static final int APP1 = 0xE1;
    private static final int START_OF_SCAN = 0xDA;
    private static final int ORIENTATION_TAG = 0x0112;
    private static final byte[] EXIF = "Exif\0\0".getBytes(StandardCharsets.ISO_8859_1);

    private Orientation() {}

    static int of(byte[] jpeg) {
        try {
            return find(ByteBuffer.wrap(jpeg));
        } catch (IndexOutOfBoundsException e) {
            return 1;
        }
    }

    private static int find(ByteBuffer jpeg) {
        int at = 2;
        while (jpeg.get(at) == (byte) 0xFF) {
            int marker = jpeg.get(at + 1) & 0xFF;
            if (marker == START_OF_SCAN) {
                return 1;
            }
            int length = jpeg.getShort(at + 2) & 0xFFFF;
            if (marker == APP1 && hasExifHeader(jpeg, at + 4)) {
                return tiff(jpeg, at + 4 + EXIF.length);
            }
            at += 2 + length;
        }
        return 1;
    }

    private static boolean hasExifHeader(ByteBuffer jpeg, int at) {
        for (int i = 0; i < EXIF.length; i++) {
            if (jpeg.get(at + i) != EXIF[i]) {
                return false;
            }
        }
        return true;
    }

    private static int tiff(ByteBuffer jpeg, int start) {
        ByteOrder order = jpeg.get(start) == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
        ByteBuffer tiff = jpeg.duplicate().order(order);
        int directory = start + tiff.getInt(start + 4);
        int entries = tiff.getShort(directory) & 0xFFFF;
        for (int i = 0; i < entries; i++) {
            int entry = directory + 2 + i * 12;
            if ((tiff.getShort(entry) & 0xFFFF) == ORIENTATION_TAG) {
                int value = tiff.getShort(entry + 8) & 0xFFFF;
                return value >= 1 && value <= 8 ? value : 1;
            }
        }
        return 1;
    }
}
