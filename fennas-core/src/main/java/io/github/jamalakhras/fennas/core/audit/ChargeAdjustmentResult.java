package io.github.jamalakhras.fennas.core.audit;

import org.jspecify.annotations.Nullable;

public record ChargeAdjustmentResult(
        State state, @Nullable ChargeAdjustment adjustment, AttemptReceipt.@Nullable RecordReference reference) {

    public enum State {
        APPLIED,
        REPLAY,
        NOT_FOUND,
        CONFLICT,
        INELIGIBLE,
        CAPACITY
    }
}
