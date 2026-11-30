package io.github.jamalakhras.tollgate.core.budget;

import io.github.jamalakhras.tollgate.core.money.Money;

/** Money held against a tenant's budget until {@link BudgetStore#settle} replaces it with the cost of the call. */
public record Reservation(String tenant, Budget budget, Money amount) {}
