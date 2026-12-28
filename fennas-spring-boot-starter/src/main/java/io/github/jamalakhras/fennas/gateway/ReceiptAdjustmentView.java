package io.github.jamalakhras.fennas.gateway;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.jamalakhras.fennas.core.audit.AttemptReceipt.RecordReference;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.InclusionProof;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.gateway.audit.AuditJson;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fixed-schema, independently verifiable charge correction shared by the two HTTP surfaces. */
public record ReceiptAdjustmentView(
        @JsonProperty("seal_state") String sealState,
        JsonNode record,
        @Nullable ReceiptSealView seal,
        @Nullable InclusionProof proof) {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static ReceiptAdjustmentView of(ChargeAdjustment adjustment, @Nullable RecordReference reference) {
        JsonNode record = JSON.readTree(AuditJson.write(adjustment));
        if (reference != null) {
            Seal seal = reference.seal();
            InclusionProof proof = reference.proof();
            if (seal != null
                    && proof != null
                    && seal.records() == proof.size()
                    && seal.root().equals(proof.root())
                    && reference.leafHash().equals(proof.leafHash())) {
                return new ReceiptAdjustmentView("sealed", record, ReceiptSealView.of(seal), proof);
            }
        }
        return new ReceiptAdjustmentView("unavailable", record, null, null);
    }

    public record ReceiptSealView(
            long batch,
            int records,
            String time,
            String previous,
            String root,
            @JsonProperty("key_id") String keyId,
            @JsonProperty("hmac_key_id") String hmacKeyId,
            String signature) {

        static ReceiptSealView of(Seal seal) {
            return new ReceiptSealView(
                    seal.batch(),
                    seal.records(),
                    seal.time().toString(),
                    seal.previous(),
                    seal.root(),
                    seal.key(),
                    seal.hmacKey(),
                    seal.signature());
        }
    }
}
