package io.github.jamalakhras.fennas.core.budget;

import io.github.jamalakhras.fennas.core.money.Money;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jspecify.annotations.Nullable;

public final class InMemoryBudgetStore implements BudgetStore {

    private final Clock clock;
    private final ConcurrentMap<String, Ledger> ledgers = new ConcurrentHashMap<>();

    public InMemoryBudgetStore(Clock clock) {
        this.clock = clock;
    }

    @Override
    public Optional<Reservation> reserve(String tenant, Budget budget, Money amount) {
        validate(budget, amount);
        Ledger ledger = ledgers.computeIfAbsent(tenant, name -> new Ledger());
        if (!ledger.reserve(budget, amount.nanos(), clock.instant())) {
            return Optional.empty();
        }
        return Optional.of(new Reservation(tenant, budget, amount));
    }

    @Override
    public void settle(Reservation reservation, Money cost) {
        settle(reservation, cost, clock.instant());
    }

    @Override
    public void settle(Reservation reservation, Money cost, Instant settledAt) {
        validate(reservation.budget(), reservation.amount());
        validate(reservation.budget(), cost);
        Ledger ledger = ledgers.get(reservation.tenant());
        if (ledger == null) {
            throw new IllegalStateException("No reservation was made for " + reservation.tenant());
        }
        ledger.settle(reservation, cost.nanos(), settledAt, clock);
    }

    @Override
    public Money available(String tenant, Budget budget) {
        Ledger ledger = ledgers.get(tenant);
        long nanos = ledger == null ? budget.limit().nanos() : ledger.available(budget, clock.instant());
        return new Money(nanos, budget.limit().currency());
    }

    @Override
    public void restore(String tenant, Budget budget, Money cost, Instant settledAt) {
        validate(budget, cost);
        ledgers.computeIfAbsent(tenant, name -> new Ledger()).restore(budget, cost.nanos(), settledAt, clock.instant());
    }

    @Override
    public boolean canAdjust(String tenant, Budget budget, Money previous, Money corrected, Instant settledAt) {
        validate(budget, previous);
        validate(budget, corrected);
        return ledger(tenant).adjust(budget, previous.nanos(), corrected.nanos(), settledAt, clock.instant(), false);
    }

    @Override
    public void adjust(String tenant, Budget budget, Money previous, Money corrected, Instant settledAt) {
        validate(budget, previous);
        validate(budget, corrected);
        if (!ledger(tenant).adjust(budget, previous.nanos(), corrected.nanos(), settledAt, clock.instant(), true)) {
            throw new IllegalStateException("A charge adjustment exceeds the budget ledger's representable balance");
        }
    }

    private Ledger ledger(String tenant) {
        return ledgers.computeIfAbsent(tenant, name -> new Ledger());
    }

    @Override
    public void recount(String tenant, Budget budget, Runnable replay) {
        ledgers.computeIfAbsent(tenant, name -> new Ledger()).recount(budget, clock.instant(), replay);
    }

    @Override
    public Money spent(String tenant, Budget budget) {
        Ledger ledger = ledgers.get(tenant);
        long nanos = ledger == null ? 0 : ledger.spent(budget, clock.instant());
        return new Money(nanos, budget.limit().currency());
    }

    @Override
    public Money reserved(String tenant, Budget budget) {
        Ledger ledger = ledgers.get(tenant);
        long nanos = ledger == null ? 0 : ledger.reserved();
        return new Money(nanos, budget.limit().currency());
    }

    private static void validate(Budget budget, Money amount) {
        if (amount.isNegative() || !budget.limit().currency().equals(amount.currency())) {
            throw new IllegalArgumentException("Budget amounts must be nonnegative and in the budget's currency");
        }
    }

    private static final class Ledger {

        private @Nullable Period period;
        private Instant periodStart = Instant.MIN;
        private long spent;
        private long reserved;

        synchronized boolean reserve(Budget budget, long amount, Instant now) {
            enterPeriod(budget, now);
            long afterSpend = budget.limit().nanos() - spent;
            if (reserved > afterSpend || amount > afterSpend - reserved) {
                return false;
            }
            reserved = Math.addExact(reserved, amount);
            return true;
        }

        synchronized void settle(Reservation reservation, long cost, Instant settledAt, Clock clock) {
            Instant now = clock.instant();
            long nextReserved =
                    Math.subtractExact(reserved, reservation.amount().nanos());
            if (nextReserved < 0) {
                throw new IllegalStateException("The reservation exceeds the amount held");
            }
            // A prior-period reservation can settle after a recount changed the ledger's calendar.
            Period calendar = period == null ? reservation.budget().period() : period;
            Instant sampled = calendar.start(now);
            Instant current = sampled.isAfter(periodStart) ? sampled : periodStart;
            long currentSpent = current.equals(periodStart) ? spent : 0;
            long nextSpent =
                    calendar.start(settledAt).equals(current) ? Math.addExact(currentSpent, cost) : currentSpent;
            periodStart = current;
            reserved = nextReserved;
            spent = nextSpent;
        }

        synchronized void restore(Budget budget, long cost, Instant settledAt, Instant now) {
            enterPeriod(budget, now);
            if (budget.period().start(settledAt).equals(periodStart)) {
                spent = Math.addExact(spent, cost);
            }
        }

        synchronized boolean adjust(
                Budget budget, long previous, long corrected, Instant settledAt, Instant now, boolean apply) {
            enterPeriod(budget, now);
            if (!budget.period().start(settledAt).equals(periodStart)) {
                return true;
            }
            long remaining = spent - previous;
            if (remaining < 0 || corrected > Long.MAX_VALUE - remaining) {
                return false;
            }
            if (apply) {
                spent = remaining + corrected;
            }
            return true;
        }

        synchronized long available(Budget budget, Instant now) {
            enterPeriod(budget, now);
            long afterSpend = Math.max(0, budget.limit().nanos() - spent);
            return Math.max(0, afterSpend - reserved);
        }

        synchronized void recount(Budget budget, Instant now, Runnable replay) {
            Period previousPeriod = period;
            Instant previousStart = periodStart;
            long previousSpent = spent;
            long previousReserved = reserved;
            period = budget.period();
            periodStart = period.start(now);
            spent = 0;
            try {
                replay.run();
            } catch (RuntimeException | Error e) {
                period = previousPeriod;
                periodStart = previousStart;
                spent = previousSpent;
                reserved = previousReserved;
                throw e;
            }
        }

        synchronized long reserved() {
            return reserved;
        }

        synchronized long spent(Budget budget, Instant now) {
            enterPeriod(budget, now);
            return spent;
        }

        private void enterPeriod(Budget budget, Instant now) {
            if (period == null) {
                period = budget.period();
            }
            rollOver(now);
        }

        private void rollOver(Instant now) {
            if (period == null) {
                return;
            }
            Instant start = period.start(now);
            if (start.isAfter(periodStart)) {
                periodStart = start;
                spent = 0;
            }
        }
    }
}
