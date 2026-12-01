package io.github.jamalakhras.fennas.core.budget;

import io.github.jamalakhras.fennas.core.money.Money;
import java.util.Objects;

/** A spending limit for a tenant over a period. The limit must not be negative. */
public record Budget(Money limit, Period period) {

    public Budget {
        Objects.requireNonNull(period, "period");
        if (limit.isNegative()) {
            throw new IllegalArgumentException("limit must not be negative");
        }
    }
}
