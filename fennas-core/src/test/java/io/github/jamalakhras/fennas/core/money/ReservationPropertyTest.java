package io.github.jamalakhras.fennas.core.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Currency;
import java.util.List;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;

class ReservationPropertyTest {

    private static final Currency USD = Currency.getInstance("USD");

    @Property
    void boundsEverySplitAcrossReachableTariffs(
            @ForAll @Size(12) List<@LongRange(min = 0, max = 10_000_000) Long> prices,
            @ForAll @Size(6) List<@LongRange(min = 0, max = 100) Long> counts,
            @ForAll @LongRange(min = 0, max = 500) long extraInput,
            @ForAll @LongRange(min = 1, max = 500) long threshold) {
        ModelPrice price = new ModelPrice(
                rates(prices.subList(0, 6)), List.of(new ContextTier(threshold, rates(prices.subList(6, 12)))), null);
        Usage usage =
                new Usage(counts.get(0), counts.get(1) + counts.get(2), counts.get(3), counts.get(4) + counts.get(5));
        long input = usage.inputTokens() + usage.cacheReadTokens() + usage.cacheWriteTokens() + extraInput;
        Money bound = price.mostFor(input, usage.outputTokens(), 0);

        assertThat(bound).isGreaterThanOrEqualTo(price.costOf(usage, counts.get(2), 0, counts.get(5)));
        long fitted = Math.min(1_000_000, price.outputTokensWithin(bound, input, 0));
        assertThat(price.mostFor(input, fitted, 0)).isLessThanOrEqualTo(bound);
    }

    private static TokenRates rates(List<Long> prices) {
        List<TokenPrice> rates = prices.stream()
                .map(nanos -> new TokenPrice(new Money(nanos, USD)))
                .toList();
        return new TokenRates(rates.get(0), rates.get(1), rates.get(2), rates.get(3), rates.get(4), rates.get(5));
    }
}
