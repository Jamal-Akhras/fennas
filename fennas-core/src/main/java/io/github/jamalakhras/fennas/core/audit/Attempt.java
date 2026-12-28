package io.github.jamalakhras.fennas.core.audit;

import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record Attempt(String tenant, @Nullable UUID requestId, String endpoint, boolean dryRun, String traceId) {

    public Attempt {
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(traceId, "traceId");
    }
}
