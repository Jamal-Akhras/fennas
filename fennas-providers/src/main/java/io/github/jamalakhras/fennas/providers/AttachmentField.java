package io.github.jamalakhras.fennas.providers;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

enum AttachmentField {
    IMAGE_URL("image_url", "url"),
    FILE_DATA("file", "file_data"),
    SOURCE_DATA("source", "data");

    private final String container;
    private final String field;

    AttachmentField(String container, String field) {
        this.container = container;
        this.field = field;
    }

    static @Nullable AttachmentField of(JsonNode block) {
        return switch (block.path("type").asString("")) {
            case "image_url" -> IMAGE_URL;
            case "file" -> FILE_DATA;
            case "image", "document" -> SOURCE_DATA;
            default -> null;
        };
    }

    boolean conflicts(JsonNode block) {
        for (AttachmentField other : values()) {
            if (other != this && block.has(other.container)) {
                return true;
            }
        }
        JsonNode payload = block.path(container);
        return switch (this) {
            case IMAGE_URL -> false;
            case FILE_DATA -> payload.has("file_data") && payload.has("file_id");
            case SOURCE_DATA -> {
                String type = payload.path("type").asString("");
                yield (payload.has("data") && !type.equals("base64") && !type.equals("text"))
                        || (payload.has("url") && !type.equals("url"))
                        || (payload.has("file_id") && !type.equals("file"))
                        || (payload.has("content") && !type.equals("content"));
            }
        };
    }

    void replace(JsonNode block, Attachment attachment) {
        if (of(block) != this
                || conflicts(block)
                || !(block.path(container) instanceof ObjectNode payload)
                || !payload.path(field).isString()
                || (this == SOURCE_DATA && !payload.path("type").asString("").equals("base64"))
                || (this == IMAGE_URL && !payload.path(field).stringValue().startsWith("data:"))) {
            throw new IllegalArgumentException("There is no unambiguous inline attachment at " + attachment.path());
        }
        if (this == SOURCE_DATA) {
            payload.put("media_type", attachment.mediaType());
        }
        String data = attachment.data();
        if (this != SOURCE_DATA && payload.path(field).stringValue().startsWith("data:")) {
            data = "data:" + attachment.mediaType() + ";base64," + data;
        }
        payload.put(field, data);
    }
}
