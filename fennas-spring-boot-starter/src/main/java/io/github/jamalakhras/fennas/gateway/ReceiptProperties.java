package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.audit.AuditLog;
import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fennas.receipts")
record ReceiptProperties(
        @Nullable Duration lookupRetention, @Nullable Integer maxIndexedAttempts) {

    ReceiptProperties {
        if (lookupRetention != null && (lookupRetention.isZero() || lookupRetention.isNegative())) {
            throw new IllegalArgumentException("fennas.receipts.lookup-retention must be positive");
        }
        if (maxIndexedAttempts != null && maxIndexedAttempts < 1) {
            throw new IllegalArgumentException("fennas.receipts.max-indexed-attempts must be positive");
        }
    }

    int attemptCapacity() {
        return maxIndexedAttempts == null ? AuditLog.DEFAULT_ATTEMPT_CAPACITY : maxIndexedAttempts;
    }

    boolean expired(Instant claimedAt, Instant now) {
        return lookupRetention != null && Duration.between(claimedAt, now).compareTo(lookupRetention) >= 0;
    }
}
