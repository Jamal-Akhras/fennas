package io.github.jamalakhras.fennas.core.config;

import java.util.List;
import java.util.Objects;

public sealed interface AuditSettings {

    AuditSettings DISABLED = new Disabled();

    record Disabled() implements AuditSettings {}

    record Enabled(
            boolean synchronous,
            String directory,
            String publicKey,
            SecretRef signingKey,
            SecretRef hmacKey,
            List<String> trustedPreviousPublicKeys)
            implements AuditSettings {

        public Enabled(
                boolean synchronous, String directory, String publicKey, SecretRef signingKey, SecretRef hmacKey) {
            this(synchronous, directory, publicKey, signingKey, hmacKey, List.of());
        }

        public Enabled {
            Objects.requireNonNull(directory, "directory");
            Objects.requireNonNull(publicKey, "publicKey");
            Objects.requireNonNull(signingKey, "signingKey");
            Objects.requireNonNull(hmacKey, "hmacKey");
            trustedPreviousPublicKeys = List.copyOf(trustedPreviousPublicKeys);
        }
    }
}
