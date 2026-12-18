package io.github.jamalakhras.fennas.gateway;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.jamalakhras.fennas.core.audit.AttemptEvent;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AttemptReceipt;
import io.github.jamalakhras.fennas.core.audit.AttemptReceipt.RecordReference;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.InclusionProof;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.gateway.ReceiptAdjustmentView.ReceiptSealView;
import io.github.jamalakhras.fennas.gateway.audit.AuditJson;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
record ReceiptView(
        int schemaVersion,
        String auditStatus,
        boolean recovered,
        String retrySafety,
        Checkpoint intent,
        @Nullable Checkpoint latest,
        @Nullable ReferenceView auditIntent,
        @Nullable ReferenceView auditOutcome,
        @JsonInclude(JsonInclude.Include.NON_NULL) @Nullable ReceiptAdjustmentView adjustment) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    static ReceiptView of(AttemptReceipt receipt) {
        boolean healthy = receipt.auditHealthy();
        boolean maySeal = healthy && !receipt.recovered();
        boolean hasLaterCheckpoint = receipt.latest().sequence() > 0;
        Checkpoint intent = checkpoint(receipt.intent(), receipt.intentSeal(), receipt.intentProof(), maySeal);
        Checkpoint latest = hasLaterCheckpoint
                ? checkpoint(receipt.latest(), receipt.latestSeal(), receipt.latestProof(), maySeal)
                : intent;
        ChargeAdjustment adjustment = receipt.latestAdjustment();
        return new ReceiptView(
                1,
                healthy ? "available" : "unavailable",
                receipt.recovered(),
                retrySafety(receipt.latest().evidence(), latest),
                intent,
                hasLaterCheckpoint ? latest : null,
                reference(receipt.intentReference(), maySeal),
                reference(receipt.outcomeReference(), maySeal),
                adjustment == null ? null : ReceiptAdjustmentView.of(adjustment, receipt.adjustmentReference()));
    }

    private static String retrySafety(AttemptEvidence state, Checkpoint checkpoint) {
        if (state.dispatch() == AttemptEvidence.Dispatch.DISPATCHED) {
            return "do_not_redispatch";
        }
        boolean terminalNoSend =
                state.result() == AttemptEvidence.Result.ESTIMATE || state.result() == AttemptEvidence.Result.FAILURE;
        return state.dispatch() == AttemptEvidence.Dispatch.NOT_DISPATCHED
                        && terminalNoSend
                        && checkpoint.proof() != null
                ? "no_dispatch_attested"
                : "inconclusive";
    }

    private static Checkpoint checkpoint(
            AttemptEvent event, @Nullable Seal seal, @Nullable InclusionProof proof, boolean maySeal) {
        JsonNode record = JSON.readTree(AuditJson.writeReceiptEvent(event));
        if (seal != null
                && proof != null
                && seal.records() == proof.size()
                && seal.root().equals(proof.root())) {
            return new Checkpoint("sealed", record, ReceiptSealView.of(seal), proof);
        }
        return new Checkpoint(seal == null && maySeal ? "pending" : "unavailable", record, null, null);
    }

    private static @Nullable ReferenceView reference(@Nullable RecordReference reference, boolean maySeal) {
        if (reference == null) {
            return null;
        }
        Seal seal = reference.seal();
        InclusionProof proof = reference.proof();
        if (seal != null
                && proof != null
                && seal.root().equals(proof.root())
                && seal.records() == proof.size()
                && reference.leafHash().equals(proof.leafHash())) {
            // An ordinary audit record can include operator-only metadata; disclose only its signed hash.
            return new ReferenceView(
                    reference.leafHash(),
                    "sealed",
                    ReceiptSealView.of(seal),
                    new DigestPath(proof.index(), proof.size(), proof.path(), proof.root()));
        }
        return new ReferenceView(reference.leafHash(), seal == null && maySeal ? "pending" : "unavailable", null, null);
    }

    @Override
    public String toString() {
        return "Receipt[schemaVersion=" + schemaVersion + ", auditStatus=" + auditStatus + "]";
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Checkpoint(
            String sealState,
            JsonNode record,
            @Nullable ReceiptSealView seal,
            @Nullable InclusionProof proof) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record ReferenceView(
            String leafHash,
            String sealState,
            @Nullable ReceiptSealView seal,
            @Nullable DigestPath proof) {}

    record DigestPath(int index, int size, List<String> path, String root) {}
}
