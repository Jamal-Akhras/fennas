package io.github.jamalakhras.fennas.core.money;

import java.util.Currency;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record ModelPrice(
        TokenRates rates,
        List<ContextTier> longContext,
        @Nullable SearchPrice webSearch) {

    public ModelPrice {
        longContext = List.copyOf(longContext);
        Currency currency = rates.currency();
        long previous = 0;
        for (ContextTier tier : longContext) {
            if (!tier.rates().currency().equals(currency)) {
                throw new IllegalArgumentException("All prices of a model must be in one currency");
            }
            if (tier.fromTokens() <= previous) {
                throw new IllegalArgumentException("longContext tiers must be in increasing order of fromTokens");
            }
            previous = tier.fromTokens();
        }
        if (webSearch != null && !webSearch.perThousandSearches().currency().equals(currency)) {
            throw new IllegalArgumentException("All prices of a model must be in one currency");
        }
    }

    public static ModelPrice free(Currency currency) {
        TokenPrice nothing = new TokenPrice(new Money(0, currency));
        return new ModelPrice(new TokenRates(nothing, nothing, nothing, nothing, nothing), List.of(), null);
    }

    public Currency currency() {
        return rates.currency();
    }

    public TokenRates ratesFor(long promptTokens) {
        TokenRates applies = rates;
        for (ContextTier tier : longContext) {
            if (promptTokens >= tier.fromTokens()) {
                applies = tier.rates();
            }
        }
        return applies;
    }

    public Money costOf(Usage usage) {
        return costOf(usage, 0, 0, 0);
    }

    public Money costOf(Usage usage, long reasoningTokens, long webSearches, long cacheWrite1hTokens) {
        long prompt =
                Math.addExact(Math.addExact(usage.inputTokens(), usage.cacheReadTokens()), usage.cacheWriteTokens());
        return ratesFor(prompt)
                .costOf(usage, reasoningTokens, cacheWrite1hTokens)
                .plus(searches(webSearches));
    }

    public ModelPrice withCacheWrite1hAtTwiceInput() {
        List<ContextTier> tiers = longContext.stream()
                .map(tier -> new ContextTier(tier.fromTokens(), tier.rates().withCacheWrite1hAtTwiceInput()))
                .toList();
        return new ModelPrice(rates.withCacheWrite1hAtTwiceInput(), tiers, webSearch);
    }

    public Money mostFor(long inputTokens, long outputTokens, long webSearches) {
        Money bound = rates.mostFor(inputTokens, outputTokens);
        for (ContextTier tier : longContext) {
            if (tier.fromTokens() > inputTokens) {
                break;
            }
            Money candidate = tier.rates().mostFor(inputTokens, outputTokens);
            if (candidate.compareTo(bound) > 0) {
                bound = candidate;
            }
        }
        return bound.plus(searches(webSearches));
    }

    public long outputTokensWithin(Money available, long inputTokens, long webSearches) {
        Money tokens = available.minus(searches(webSearches));
        long bound = rates.outputTokensWithin(tokens, inputTokens);
        for (ContextTier tier : longContext) {
            if (tier.fromTokens() > inputTokens) {
                break;
            }
            bound = Math.min(bound, tier.rates().outputTokensWithin(tokens, inputTokens));
        }
        return bound;
    }

    private Money searches(long count) {
        if (count == 0) {
            return new Money(0, currency());
        }
        if (webSearch == null) {
            throw new IllegalStateException("This model has no web search price");
        }
        return webSearch.costOf(count);
    }
}
