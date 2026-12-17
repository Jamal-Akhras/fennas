package io.github.jamalakhras.fennas.core.policy;

import java.util.Arrays;
import java.util.stream.Collectors;

/** An optional policy feature scoped to named data classes. Its behavior when absent is feature-specific. */
public enum Feature {
    REMOTE_IMAGES("remote-images", "images by URL"),
    REMOTE_DOCUMENTS("remote-documents", "documents by URL"),
    PROVIDER_FILES("provider-files", "files held by the provider"),
    WEB_SEARCH("web-search", "web search"),
    UNREVIEWED_FIELDS("unreviewed-fields", "fields and betas Fennas has not reviewed"),
    UNREAD_ATTACHMENTS("unread-attachments", "images and PDFs sent without being read"),
    COVER_IMAGES("cover-images", "images with detected values sent with those values covered");

    private final String configName;
    private final String description;

    Feature(String configName, String description) {
        this.configName = configName;
        this.description = description;
    }

    public String configName() {
        return configName;
    }

    public String description() {
        return description;
    }

    public static Feature fromConfigName(String name) {
        return Arrays.stream(values())
                .filter(feature -> feature.configName.equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("feature must be one of "
                        + Arrays.stream(values()).map(Feature::configName).collect(Collectors.joining(", "))
                        + ", was " + name));
    }
}
