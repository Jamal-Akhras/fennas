package io.github.jamalakhras.fennas.core.budget;

import io.github.jamalakhras.fennas.core.money.Money;
import java.time.Instant;
import java.util.Optional;

/**
 * Keeps what each tenant has spent against its budget. A call first reserves the most it can cost, then settles with
 * what it did cost. {@link InMemoryBudgetStore} is the one the gateway uses.
 *
 * <p>Implementations must be safe to call from many threads at once.
 */
public interface BudgetStore {

    /**
     * Holds {@code amount} for the tenant in the budget's current period, or returns empty if what is spent and
     * reserved plus {@code amount} would be over the limit. The check and the hold are one step.
     */
    Optional<Reservation> reserve(String tenant, Budget budget, Money amount);

    /**
     * Replaces a reservation with what the call cost. A cost above the amount reserved is still counted as spent. The
     * caller owns the reservation and must settle it exactly once. Amounts must be nonnegative and use the budget's
     * currency; this store does not track reservation identities.
     */
    void settle(Reservation reservation, Money cost);

    /** Settle at the instant recorded in the audit outcome. Period-aware stores should override this overload. */
    default void settle(Reservation reservation, Money cost, Instant settledAt) {
        settle(reservation, cost);
    }

    /** What can still be reserved: the limit less what is spent and reserved, and never below zero. */
    Money available(String tenant, Budget budget);

    /** What has been settled in the current period. */
    Money spent(String tenant, Budget budget);

    /** What reservations hold that have not been settled yet. */
    Money reserved(String tenant, Budget budget);

    /**
     * Sets the tenant's spend in the current period to zero, then runs {@code replay}, which calls {@link #restore} for
     * what was already spent. The gateway calls it when a reloaded config gives a tenant a budget or changes its
     * period. If replay fails, the previous balances and period must remain intact. Replay must only call
     * {@link #restore} for this tenant.
     */
    void recount(String tenant, Budget budget, Runnable replay);

    /**
     * Adds a cost that was settled at {@code settledAt} to the spend, if that moment falls in the budget's current
     * period. The gateway uses it to rebuild spend from the audit trail.
     */
    void restore(String tenant, Budget budget, Money cost, Instant settledAt);

    /** Checks whether this store can replace a settled charge without underflowing or overflowing its balance. */
    default boolean canAdjust(String tenant, Budget budget, Money previous, Money corrected, Instant settledAt) {
        return false;
    }

    /**
     * Replaces a charge settled in the current period without changing reservations. The caller must serialize the
     * preflight, durable audit append and update against admissions, settlements and reconfiguration.
     */
    default void adjust(String tenant, Budget budget, Money previous, Money corrected, Instant settledAt) {
        throw new UnsupportedOperationException("This budget store does not support charge adjustments");
    }
}
