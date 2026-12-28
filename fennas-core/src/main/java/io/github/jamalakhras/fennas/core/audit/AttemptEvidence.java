package io.github.jamalakhras.fennas.core.audit;

import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.money.Money;
import java.time.LocalDate;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

public record AttemptEvidence(
        Admission admission,
        Dispatch dispatch,
        Result result,
        Accounting accounting,
        @Nullable String failure,
        @Nullable Money estimate,
        @Nullable Money reserved,
        @Nullable Money released,
        @Nullable Money charge,
        @Nullable LocalDate window,
        @Nullable Period period) {

    static final AttemptEvidence CLAIMED = new AttemptEvidence(
            Admission.PENDING,
            Dispatch.UNKNOWN,
            Result.PENDING,
            Accounting.PENDING,
            null,
            null,
            null,
            null,
            null,
            null,
            null);

    public AttemptEvidence {
        Objects.requireNonNull(admission, "admission");
        Objects.requireNonNull(dispatch, "dispatch");
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(accounting, "accounting");
    }

    public enum Admission {
        PENDING,
        ADMITTED,
        REFUSED,
        ESTIMATE
    }

    public enum Dispatch {
        NOT_DISPATCHED,
        UNKNOWN,
        DISPATCHED
    }

    public enum Result {
        PENDING,
        SUCCESS,
        FAILURE,
        UNKNOWN,
        ESTIMATE
    }

    public enum Accounting {
        PENDING,
        ZERO,
        MEASURED,
        CONSERVATIVE,
        UNKNOWN
    }
}
