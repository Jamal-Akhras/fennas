package io.github.jamalakhras.tollgate.core.budget;

import io.github.jamalakhras.tollgate.core.money.Money;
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

    /** Replaces a reservation with what the call cost. A cost above the amount reserved is still counted as spent. */
    void settle(Reservation reservation, Money cost);

    /** What can still be reserved: the limit less what is spent and reserved, and never below zero. */
    Money available(String tenant, Budget budget);

    /** What has been settled in the current period. */
    Money spent(String tenant, Budget budget);

    /** What reservations hold that have not been settled yet. */
    Money reserved(String tenant, Budget budget);

    /**
     * Sets the tenant's spend in the current period to zero, then runs {@code replay}, which calls {@link #restore} for
     * what was already spent. The gateway calls it when a reloaded config gives a tenant a budget or changes its
     * period.
     */
    void recount(String tenant, Budget budget, Runnable replay);

    /**
     * Adds a cost that was settled at {@code settledAt} to the spend, if that moment falls in the budget's current
     * period. The gateway uses it to rebuild spend from the audit trail.
     */
    void restore(String tenant, Budget budget, Money cost, Instant settledAt);
}
