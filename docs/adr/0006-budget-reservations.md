# ADR 0006: Reserve the most a call can cost, settle what it did cost

Date: 2026-10-29 · Status: Accepted, amended by [ADR 0008](0008-harden-the-request-path.md) and [ADR 0009](0009-price-catalog.md)

## Context

A budget is only a limit if it is checked before the money is spent. The cost of
a model call is known only afterwards, from the token counts in the provider's
response, and many calls for the same tenant run at once.

## Decision

- **Every model has a price,** with a rate per million tokens for input,
  output, cache reads and cache writes. Prices are required configuration;
  there is no built-in price list to go out of date.
- **Before the call, reserve an upper bound:**
  - **Input:** the forwarded request's size in bytes, plus 1,024 tokens for
    prompt text the provider adds itself (for example when tools are used),
    priced at the dearest of the three input rates. A token is never shorter
    than a byte, so this bounds the text.
  - **Output:** the model's `max_tokens`, which Fennas sets, or lowers to the
    model's cap, in the forwarded request.
  - **The reservation:** it succeeds only if spend plus open reservations plus
    this amount stays within the limit. Otherwise the call is refused with a
    `429` before any provider is contacted.
- **After the call, settle:**
  - **Success with token counts:** charge the cost of the reported tokens.
  - **Success without token counts:** charge the full reservation.
  - **Explicit provider error or proven pre-send failure:** charge nothing.
    HTTP 429 remains a known rejection even when its error body is lost; Fennas
    returns the rate-limit error without relaying a partial response or falling back.
  - **Timeout or transport loss after possible submission:** retain the full
    reservation if usage is unavailable, because the provider may still have
    done the work. Losing the response body after success headers is not a
    pre-send failure. If no reservation exists, a paid receipt records an
    unknown charge, not zero. Do not automatically fall back after an ambiguous
    transport failure.

  Settlement always runs, whatever the outcome.
- **Periods are calendar days or months in UTC, or the total.** A call is
  charged to the period in which it settles.
- **The `BudgetStore` interface** holds the reservations. The in-memory store
  ships now; Postgres comes with the production storage tier.

## Consequences

- Concurrent calls cannot spend past a limit together, because each one holds
  its worst case until it settles.
- Reservations are deliberately pessimistic, so a tenant close to its limit is
  refused slightly earlier than its actual spend would require.
- The bound holds for text. Images or files referenced by URL can cost more
  input tokens than their bytes suggest, so the settled cost of such a call can
  exceed its reservation. The overrun is charged, never ignored.
- With the in-memory store, spend reset when the server restarted. Amended
  on 2026-11-11: since [ADR 0008](0008-harden-the-request-path.md), the
  current period is rebuilt from the audit trail at startup.
