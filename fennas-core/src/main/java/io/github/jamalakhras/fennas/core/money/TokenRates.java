package io.github.jamalakhras.fennas.core.money;

import java.util.Collections;
import java.util.Comparator;
import java.util.Currency;
import java.util.List;

public record TokenRates(
        TokenPrice input,
        TokenPrice output,
        TokenPrice reasoning,
        TokenPrice cacheRead,
        TokenPrice cacheWrite,
        TokenPrice cacheWrite1h) {

    public TokenRates {
        Currency currency = input.perMillionTokens().currency();
        for (TokenPrice price : List.of(output, reasoning, cacheRead, cacheWrite, cacheWrite1h)) {
            if (!price.perMillionTokens().currency().equals(currency)) {
                throw new IllegalArgumentException("All prices of a model must be in one currency");
            }
        }
    }

    public TokenRates(
            TokenPrice input, TokenPrice output, TokenPrice reasoning, TokenPrice cacheRead, TokenPrice cacheWrite) {
        this(input, output, reasoning, cacheRead, cacheWrite, cacheWrite);
    }

    public TokenRates withCacheWrite1h(TokenPrice price) {
        return new TokenRates(input, output, reasoning, cacheRead, cacheWrite, price);
    }

    public TokenRates withCacheWrite1hAtTwiceInput() {
        return withCacheWrite1h(new TokenPrice(input.perMillionTokens().plus(input.perMillionTokens())));
    }

    public Currency currency() {
        return input.perMillionTokens().currency();
    }

    Money costOf(Usage usage, long reasoningTokens, long cacheWrite1hTokens) {
        long reasoned = Math.min(reasoningTokens, usage.outputTokens());
        long keptForAnHour = Math.min(cacheWrite1hTokens, usage.cacheWriteTokens());
        return input.costOf(usage.inputTokens())
                .plus(output.costOf(usage.outputTokens() - reasoned))
                .plus(reasoning.costOf(reasoned))
                .plus(cacheRead.costOf(usage.cacheReadTokens()))
                .plus(cacheWrite.costOf(usage.cacheWriteTokens() - keptForAnHour))
                .plus(cacheWrite1h.costOf(keptForAnHour));
    }

    Money mostFor(long inputTokens, long outputTokens) {
        return bound(inputTokens, input, cacheRead, cacheWrite, cacheWrite1h)
                .plus(bound(outputTokens, output, reasoning));
    }

    long outputTokensWithin(Money available, long inputTokens) {
        Money left = available.minus(bound(inputTokens, input, cacheRead, cacheWrite, cacheWrite1h));
        if (left.isNegative()) {
            return 0;
        }
        TokenPrice highest = dearest(output, reasoning);
        long tokens = highest.tokensWithin(left);
        if (tokens > 1 && roundingAllowance(tokens, highest, output, reasoning) != 0) {
            return Math.max(1, highest.tokensWithin(left.minus(new Money(1, currency()))));
        }
        return tokens;
    }

    private static Money bound(long tokens, TokenPrice... prices) {
        TokenPrice highest = dearest(prices);
        return highest.costOf(tokens)
                .plus(new Money(
                        roundingAllowance(tokens, highest, prices),
                        highest.perMillionTokens().currency()));
    }

    private static long roundingAllowance(long tokens, TokenPrice highest, TokenPrice... prices) {
        if (tokens == 0 || highest.perMillionTokens().nanos() % 1_000_000 == 0) {
            return 0;
        }
        long charged = 0;
        for (TokenPrice price : prices) {
            if (price.perMillionTokens().nanos() != 0) {
                charged++;
            }
        }
        return Math.min(tokens, charged) - 1;
    }

    private static TokenPrice dearest(TokenPrice... prices) {
        return Collections.max(List.of(prices), Comparator.comparing(TokenPrice::perMillionTokens));
    }
}
