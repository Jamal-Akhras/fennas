package io.github.jamalakhras.tollgate.core.policy;

import org.jspecify.annotations.Nullable;

/**
 * What a {@link Guard} is asked about.
 *
 * @param tenant the calling tenant
 * @param model the model the request resolved to
 * @param provider the name of the provider that would serve it
 * @param region the provider's configured region
 * @param dataClass the request's data class: the tenant's own, or the one the caller asked for with
 *     {@code X-Tollgate-Data-Class}
 * @param sizeBytes the size of the request body in bytes
 * @param features what the request uses beyond text
 */
public record GuardRequest(
        String tenant,
        String model,
        String provider,
        @Nullable String region,
        @Nullable String dataClass,
        long sizeBytes,
        RequestFeatures features) {}
