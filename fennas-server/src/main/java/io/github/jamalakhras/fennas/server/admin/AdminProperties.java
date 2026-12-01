package io.github.jamalakhras.fennas.server.admin;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("fennas.admin")
public record AdminProperties(
        @DefaultValue("8081") int port,
        @DefaultValue("127.0.0.1") String address,
        @Nullable String token,
        @DefaultValue("off") String edits) {

    static final int SHORTEST_TOKEN = 32;

    @ConstructorBinding
    public AdminProperties {
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("fennas.admin.port must be between 1 and 65535, was " + port);
        }
        if (address.isBlank()) {
            throw new IllegalArgumentException("fennas.admin.address must not be blank");
        }
        if (!edits.equals("off") && !edits.equals("file")) {
            throw new IllegalArgumentException("fennas.admin.edits must be off or file, was " + edits);
        }
        if (token != null && token.isBlank()) {
            token = null;
        }
        if (token != null && token.length() < SHORTEST_TOKEN) {
            throw new IllegalArgumentException("FENNAS_ADMIN_TOKEN must be at least " + SHORTEST_TOKEN + " characters");
        }
    }
}
