package io.github.jamalakhras.fennas.core.audit;

import io.github.jamalakhras.fennas.core.money.Money;
import org.jspecify.annotations.Nullable;

public record AttemptReceipt(
        Attempt attempt,
        AttemptEvidence evidence,
        AttemptEvent intent,
        AttemptEvent latest,
        @Nullable Seal intentSeal,
        @Nullable Seal latestSeal,
        @Nullable InclusionProof intentProof,
        @Nullable InclusionProof latestProof,
        boolean auditHealthy,
        boolean recovered,
        @Nullable RecordReference intentReference,
        @Nullable RecordReference outcomeReference,
        @Nullable ChargeAdjustment latestAdjustment,
        @Nullable RecordReference adjustmentReference) {

    public @Nullable Money effectiveCharge() {
        return latestAdjustment == null ? evidence.charge() : latestAdjustment.correctedTotal();
    }

    public record RecordReference(
            String leafHash, @Nullable Seal seal, @Nullable InclusionProof proof) {}
}
