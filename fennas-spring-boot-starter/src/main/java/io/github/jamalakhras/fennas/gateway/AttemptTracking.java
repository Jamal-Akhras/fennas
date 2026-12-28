package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.audit.Attempt;
import io.github.jamalakhras.fennas.core.audit.AttemptEvidence;
import io.github.jamalakhras.fennas.core.audit.AuditLog;
import io.github.jamalakhras.fennas.core.audit.AuditUnavailableException;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.budget.Reservation;
import io.github.jamalakhras.fennas.core.config.GatewayConfig.Route;
import io.github.jamalakhras.fennas.core.money.ModelPrice;
import io.github.jamalakhras.fennas.core.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Per-call evidence for an opted-in request. Only a durable claim can create this object. */
final class AttemptTracking {
    private static final Logger log = LoggerFactory.getLogger(AttemptTracking.class);
    private final AuditLog trail;
    private final Attempt attempt;
    private final boolean keyed;
    private boolean handedOff;
    private boolean preDispatchFailureRecorded;
    private boolean receivedResponse;
    private @Nullable AttemptEvidence settledOutcome;
    private @Nullable Money zero;
    private boolean free;
    private @Nullable Period period;
    private @Nullable Money estimate;
    private @Nullable Money reserved;
    private @Nullable Money totalReserved;
    private @Nullable Money totalReleased;
    private @Nullable Money totalCharged;
    private AttemptEvidence.Accounting basis = AttemptEvidence.Accounting.ZERO;

    AttemptTracking(AuditLog trail, Attempt attempt, boolean keyed) {
        this.trail = trail;
        this.attempt = attempt;
        this.keyed = keyed;
    }

    void route(Route route, @Nullable Budget budget) {
        ModelPrice price = route.definition().price();
        zero = new Money(0, price.currency());
        free = price.equals(ModelPrice.free(price.currency()));
        estimate = free ? zero : null;
        period = budget == null ? null : budget.period();
    }

    void estimate(@Nullable Money amount) {
        estimate = amount == null && free ? zero : amount;
    }

    boolean preventsRedispatch() {
        return keyed && handedOff;
    }

    void dispatchStarted() {
        // Any settled evidence applies only to the previous leg until this handoff finishes.
        settledOutcome = null;
    }

    void beforeDispatch(@Nullable Reservation hold, @Nullable Money maximum, Instant at) {
        reserved = hold == null ? null : hold.amount();
        estimate(maximum);
        totalReserved = add(totalReserved, reserved);
        try {
            // This checkpoint is durable BEFORE handing anything to the HTTP client.
            // Until an upstream response arrives we cannot know what the provider received.
            trail.recordAttempt(
                    attempt,
                    evidence(
                            AttemptEvidence.Admission.ADMITTED,
                            receivedResponse ? AttemptEvidence.Dispatch.DISPATCHED : AttemptEvidence.Dispatch.UNKNOWN,
                            AttemptEvidence.Result.PENDING,
                            AttemptEvidence.Accounting.PENDING,
                            null,
                            null,
                            at));
            handedOff = true;
        } catch (AuditUnavailableException e) {
            throw GatewayException.receiptUnavailable();
        }
    }

    void failedBeforeDispatch(String code, Instant at) {
        if (!handedOff && !preDispatchFailureRecorded) {
            preDispatchFailureRecorded = true;
            totalReleased = totalReserved;
            finish(evidence(
                    AttemptEvidence.Admission.REFUSED,
                    AttemptEvidence.Dispatch.NOT_DISPATCHED,
                    AttemptEvidence.Result.FAILURE,
                    AttemptEvidence.Accounting.ZERO,
                    code,
                    zero,
                    at));
        }
    }

    void abortedHandoff(String code, Instant at) {
        if (!receivedResponse && totalCharged == null) {
            handedOff = false;
            failedBeforeDispatch(code, at);
        }
    }

    void complete() {
        AttemptEvidence terminal = settledOutcome;
        if (terminal != null) {
            finish(terminal);
        }
    }

    void outcome(Outcome.Result result, @Nullable Integer status, boolean measured, Money charge, Instant at) {
        if (result == Outcome.Result.DRY_RUN) {
            finish(evidence(
                    AttemptEvidence.Admission.ESTIMATE,
                    AttemptEvidence.Dispatch.NOT_DISPATCHED,
                    AttemptEvidence.Result.ESTIMATE,
                    AttemptEvidence.Accounting.ZERO,
                    null,
                    zero,
                    at));
            return;
        }
        receivedResponse |= status != null;
        boolean notDispatched = result == Outcome.Result.UNREACHABLE && !receivedResponse;
        if (notDispatched) {
            handedOff = false;
            preDispatchFailureRecorded = true;
        }
        boolean success = result == Outcome.Result.RESPONDED && status != null && status >= 200 && status < 300;
        Money held = reserved;
        if (held != null) {
            totalReleased = add(totalReleased, new Money(Math.max(0L, held.nanos() - charge.nanos()), held.currency()));
        }
        AttemptEvidence.Accounting leg;
        if (success && measured) {
            leg = AttemptEvidence.Accounting.MEASURED;
        } else if (free || result == Outcome.Result.UNREACHABLE || (status != null && status >= 300)) {
            leg = AttemptEvidence.Accounting.ZERO;
        } else {
            leg = held == null ? AttemptEvidence.Accounting.UNKNOWN : AttemptEvidence.Accounting.CONSERVATIVE;
        }
        if (basis == AttemptEvidence.Accounting.UNKNOWN || leg == AttemptEvidence.Accounting.UNKNOWN) {
            basis = AttemptEvidence.Accounting.UNKNOWN;
            totalCharged = null;
        } else {
            totalCharged = add(totalCharged, charge);
            if (leg == AttemptEvidence.Accounting.CONSERVATIVE || basis == AttemptEvidence.Accounting.ZERO) {
                basis = leg;
            }
        }
        String failure = null;
        if (!success) {
            failure = result == Outcome.Result.RESPONDED
                    ? (Integer.valueOf(429).equals(status) ? "provider_rate_limited" : "provider_error")
                    : result.code();
        }
        AttemptEvidence.Dispatch dispatch =
                receivedResponse ? AttemptEvidence.Dispatch.DISPATCHED : AttemptEvidence.Dispatch.UNKNOWN;
        if (notDispatched) {
            dispatch = AttemptEvidence.Dispatch.NOT_DISPATCHED;
        }
        // A fallback could still run. Keep the durable request checkpoint pending
        // until the outer call finishes routing; ordinary outcomes still record each leg.
        settledOutcome = evidence(
                AttemptEvidence.Admission.ADMITTED,
                dispatch,
                success ? AttemptEvidence.Result.SUCCESS : AttemptEvidence.Result.FAILURE,
                basis,
                failure,
                totalCharged,
                at);
    }

    private AttemptEvidence evidence(
            AttemptEvidence.Admission admission,
            AttemptEvidence.Dispatch dispatch,
            AttemptEvidence.Result result,
            AttemptEvidence.Accounting accounting,
            @Nullable String failure,
            @Nullable Money charged,
            Instant at) {
        Period currentPeriod = period;
        LocalDate start = currentPeriod == null ? null : LocalDate.ofInstant(currentPeriod.start(at), ZoneOffset.UTC);
        return new AttemptEvidence(
                admission,
                dispatch,
                result,
                accounting,
                failure,
                estimate,
                totalReserved,
                totalReleased,
                charged,
                start,
                currentPeriod);
    }

    private static @Nullable Money add(@Nullable Money total, @Nullable Money amount) {
        return amount == null ? total : total == null ? amount : total.plus(amount);
    }

    private void finish(AttemptEvidence evidence) {
        try {
            trail.recordAttempt(attempt, evidence);
        } catch (AuditUnavailableException e) {
            // A failed final write must not imply that the already dispatched request can be repeated.
            log.error("Could not persist final receipt for gateway trace {}", GatewayLog.field(attempt.traceId()));
        }
    }
}
