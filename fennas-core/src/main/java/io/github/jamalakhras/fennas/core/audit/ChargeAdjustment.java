package io.github.jamalakhras.fennas.core.audit;

import io.github.jamalakhras.fennas.core.money.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** An operator correction to an existing settlement; never replaces the original outcome. */
public record ChargeAdjustment(
        String tenant,
        String id,
        UUID adjustmentId,
        Instant timestamp,
        Instant settledAt,
        Money expectedCurrent,
        Money correctedTotal,
        String originalOutcomeHash,
        @Nullable String previousAdjustmentHash,
        Reason reason)
        implements AuditRecord {

    public static final int VERSION = 6;

    public ChargeAdjustment {
        Objects.requireNonNull(tenant);
        Objects.requireNonNull(id);
        Objects.requireNonNull(adjustmentId);
        Objects.requireNonNull(timestamp);
        Objects.requireNonNull(settledAt);
        Objects.requireNonNull(reason);
        if (!expectedCurrent.currency().equals(correctedTotal.currency())
                || expectedCurrent.nanos() < 0
                || correctedTotal.nanos() < 0
                || expectedCurrent.equals(correctedTotal)) {
            throw new IllegalArgumentException(
                    "A charge correction must change a nonnegative total in the same currency");
        }
        Digests.requireSha256("originalOutcomeHash", originalOutcomeHash);
        if (previousAdjustmentHash != null) {
            Digests.requireSha256("previousAdjustmentHash", previousAdjustmentHash);
        }
    }

    public enum Reason {
        RECONCILIATION
    }
}
