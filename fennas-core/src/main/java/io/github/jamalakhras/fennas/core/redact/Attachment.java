package io.github.jamalakhras.fennas.core.redact;

public record Attachment(String path, String mediaType, String data) {

    public String kind() {
        if (mediaType.equals("application/pdf")) {
            return "PDF";
        }
        return mediaType.startsWith("image/") ? "image" : "file";
    }
}
