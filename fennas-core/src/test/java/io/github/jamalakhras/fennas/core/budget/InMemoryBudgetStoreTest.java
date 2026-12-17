package io.github.jamalakhras.fennas.core.budget;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.money.Prices;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class InMemoryBudgetStoreTest {

    private static final Budget TEN_DOLLARS_A_MONTH = new Budget(Prices.usd("10"), Period.MONTHLY);
    private static final Budget TEN_DOLLARS_A_DAY = new Budget(Prices.usd("10"), Period.DAILY);

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-10-29T12:00:00Z"));
    private final InMemoryBudgetStore store = new InMemoryBudgetStore(new Clock() {
        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    });

    private Reservation reserve(String amount) {
        return store.reserve("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd(amount))
                .orElseThrow();
    }

    private void recountTo(Budget budget, String spent) {
        store.recount("support-bot", budget, () -> store.restore("support-bot", budget, Prices.usd(spent), now.get()));
    }

    @Test
    void reservesUpToTheLimit() {
        reserve("6");
        reserve("4");

        assertThat(store.reserve(
                        "support-bot",
                        TEN_DOLLARS_A_MONTH,
                        new Money(1, Prices.usd("0").currency())))
                .isEmpty();
    }

    @Test
    void settlingReplacesTheReservationWithTheActualCost() {
        Reservation reservation = reserve("8");

        store.settle(reservation, Prices.usd("1.25"));

        assertThat(store.spent("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("1.25"));
        assertThat(store.reserve("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("8.75")))
                .isPresent();
    }

    @Test
    void releasingAReservationFreesItsAmount() {
        store.settle(reserve("10"), Prices.usd("0"));

        assertThat(store.reserve("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("10")))
                .isPresent();
    }

    @Test
    void invalidAmountsCannotChangeBalances() {
        Money pounds = new Money(1, Currency.getInstance("GBP"));
        Money negative = Prices.usd("-1");
        Reservation held = reserve("2");
        for (Money invalid : List.of(pounds, negative)) {
            assertThatThrownBy(() -> store.reserve("support-bot", TEN_DOLLARS_A_MONTH, invalid))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.settle(held, invalid)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.restore("support-bot", TEN_DOLLARS_A_MONTH, invalid, now.get()))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(store.reserved("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("2"));
        assertThat(store.spent("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("0"));
    }

    @Test
    void anOverflowingSettlementKeepsTheReservation() {
        Budget huge = new Budget(new Money(Long.MAX_VALUE, Prices.usd("0").currency()), Period.TOTAL);
        Reservation held = store.reserve("support-bot", huge, Prices.usd("1")).orElseThrow();
        store.restore("support-bot", huge, huge.limit(), now.get());

        assertThatThrownBy(() -> store.settle(held, new Money(1, huge.limit().currency())))
                .isInstanceOf(ArithmeticException.class);
        assertThat(store.reserved("support-bot", huge)).isEqualTo(Prices.usd("1"));
        assertThat(store.spent("support-bot", huge)).isEqualTo(huge.limit());
        assertThat(store.available("support-bot", huge)).isEqualTo(Prices.usd("0"));
    }

    @Test
    void preflightsAnAdjustmentWithoutChangingSpendOrReservations() {
        String tenant = "support-bot";
        Budget budget = TEN_DOLLARS_A_MONTH;
        Money previous = Prices.usd("2");
        Money lowered = Prices.usd("1");
        Money overflowing = new Money(Long.MAX_VALUE, previous.currency());
        Instant settledAt = now.get();
        store.restore(tenant, budget, Prices.usd("3"), settledAt);
        reserve("4");

        assertThat(store.canAdjust(tenant, budget, previous, overflowing, settledAt))
                .isFalse();
        assertThat(store.canAdjust(tenant, budget, previous, lowered, settledAt))
                .isTrue();
        assertThat(store.spent(tenant, budget)).isEqualTo(Prices.usd("3"));

        store.adjust(tenant, budget, previous, lowered, settledAt);
        assertThat(store.spent(tenant, budget)).isEqualTo(Prices.usd("2"));
        assertThat(store.reserved(tenant, budget)).isEqualTo(Prices.usd("4"));
    }

    @Test
    void aFailedRecountRestoresTheOldPeriodAndAllBalances() {
        Reservation held = reserve("2");
        store.restore("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("3"), now.get());
        assertThatThrownBy(() -> store.recount("support-bot", TEN_DOLLARS_A_DAY, () -> {
                    store.restore("support-bot", TEN_DOLLARS_A_DAY, Prices.usd("1"), now.get());
                    throw new IllegalStateException("incomplete replay");
                }))
                .hasMessage("incomplete replay");
        now.set(now.get().plusSeconds(86400));
        assertThat(store.spent("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("3"));
        assertThat(store.reserved("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("2"));
        store.settle(held, Prices.usd("1"));
        assertThatThrownBy(() -> store.settle(held, Prices.usd("0"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void keepsTenantsApart() {
        reserve("10");

        assertThat(store.reserve("billing", TEN_DOLLARS_A_MONTH, Prices.usd("10")))
                .isPresent();
        assertThat(store.spent("analytics", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("0"));
    }

    @Test
    void reportsWhatIsLeftAfterSpendAndReservations() {
        assertThat(store.available("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("10"));
        Reservation reservation = reserve("3");
        assertThat(store.available("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("7"));

        store.settle(reservation, Prices.usd("12"));

        assertThat(store.available("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("0"));
        now.set(Instant.parse("2026-11-01T00:00:00Z"));
        assertThat(store.available("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("10"));
    }

    @Test
    void restoresOnlyWhatWasSpentInTheCurrentPeriod() {
        store.restore("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("4"), Instant.parse("2026-10-02T09:00:00Z"));
        store.restore("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("3"), Instant.parse("2026-09-30T23:59:59Z"));

        assertThat(store.spent("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("4"));
        assertThat(store.available("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("6"));
    }

    @Test
    void restoresEverythingIntoATotalBudget() {
        var total = new Budget(Prices.usd("10"), Period.TOTAL);

        store.restore("support-bot", total, Prices.usd("4"), Instant.parse("2020-01-01T00:00:00Z"));
        store.restore("support-bot", total, Prices.usd("3"), Instant.parse("2026-10-29T11:00:00Z"));

        assertThat(store.spent("support-bot", total)).isEqualTo(Prices.usd("7"));
    }

    @Test
    void startsAgainEachPeriod() {
        store.settle(reserve("9"), Prices.usd("9"));

        now.set(Instant.parse("2026-11-01T00:00:00Z"));

        assertThat(store.spent("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("0"));
        assertThat(store.reserve("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("10")))
                .isPresent();
    }

    @Test
    void reservesAgainstTheNewPeriodWithoutBeingAskedForSpend() {
        store.settle(reserve("9"), Prices.usd("9"));

        now.set(Instant.parse("2026-11-01T00:00:00Z"));

        assertThat(store.reserve("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("10")))
                .isPresent();
    }

    @Test
    void chargesACallThatEndsInTheNextPeriodToThatPeriod() {
        Reservation reservation = reserve("5");

        now.set(Instant.parse("2026-11-01T00:00:01Z"));
        store.settle(reservation, Prices.usd("2"));

        assertThat(store.spent("support-bot", TEN_DOLLARS_A_MONTH)).isEqualTo(Prices.usd("2"));
    }

    @Test
    void neverReservesMoreThanTheLimitUnderContention() throws Exception {
        Budget oneDollar = new Budget(Prices.usd("1"), Period.TOTAL);
        List<Future<Optional<Reservation>>> attempts = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 1_000; i++) {
                attempts.add(threads.submit(() -> store.reserve("support-bot", oneDollar, Prices.usd("0.01"))));
            }
        }
        long granted = 0;
        for (Future<Optional<Reservation>> attempt : attempts) {
            granted += attempt.get().isPresent() ? 1 : 0;
        }

        assertThat(granted).isEqualTo(100);
    }

    @Test
    void refusesToSettleAnUnknownReservation() {
        var stranger = new Reservation("billing", TEN_DOLLARS_A_MONTH, Prices.usd("1"));

        assertThatThrownBy(() -> store.settle(stranger, Prices.usd("1"))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aCallReservedUnderTheOldPeriodKeepsTheRecountWhenItSettles() {
        Reservation old = reserve("1");
        recountTo(TEN_DOLLARS_A_DAY, "3");

        store.settle(old, Prices.usd("0.50"));

        assertThat(store.spent("support-bot", TEN_DOLLARS_A_DAY)).isEqualTo(Prices.usd("3.50"));
    }

    @Test
    void aCallReservedUnderTheOldPeriodAfterTheRecountDoesNotZeroIt() {
        recountTo(TEN_DOLLARS_A_DAY, "3");

        Reservation old = reserve("1");
        store.settle(old, Prices.usd("0.50"));

        assertThat(store.spent("support-bot", TEN_DOLLARS_A_DAY)).isEqualTo(Prices.usd("3.50"));
        assertThat(store.available("support-bot", TEN_DOLLARS_A_DAY)).isEqualTo(Prices.usd("6.50"));
    }

    @Test
    void aRecountThatFindsNothingStillMovesTheLedgerToTheNewPeriod() {
        reserve("1");
        recountTo(TEN_DOLLARS_A_DAY, "0");
        store.settle(new Reservation("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("1")), Prices.usd("2"));

        now.set(Instant.parse("2026-10-30T01:00:00Z"));

        assertThat(store.spent("support-bot", TEN_DOLLARS_A_DAY)).isEqualTo(Prices.usd("0"));
    }

    @Test
    void holdsOffReadsWhileARecountRuns() throws Exception {
        store.restore("support-bot", TEN_DOLLARS_A_MONTH, Prices.usd("4"), now.get());
        AtomicReference<Money> seen = new AtomicReference<>();
        Thread reader = new Thread(() -> seen.set(store.spent("support-bot", TEN_DOLLARS_A_DAY)));

        store.recount("support-bot", TEN_DOLLARS_A_DAY, () -> {
            reader.start();
            while (reader.getState() != Thread.State.BLOCKED) {
                Thread.onSpinWait();
            }
            store.restore("support-bot", TEN_DOLLARS_A_DAY, Prices.usd("3"), now.get());
        });
        reader.join();

        assertThat(seen.get()).isEqualTo(Prices.usd("3"));
    }
}
