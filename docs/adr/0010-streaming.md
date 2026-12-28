# ADR 0010: Relay streamed responses as they arrive

Date: 2026-11-02 · Status: Accepted

## Context

Fennas refuses `"stream": true`. Most chat interfaces, coding agents and
SDK examples stream, so for many users the gateway does not work at all. Some
models need streaming for features such as Qwen's thinking mode.

A stream changes when Fennas learns things:

- **Status:** by the time the provider's first event arrives, the response
  status is already `200`, so a later failure cannot change it.
- **Usage:** it comes only at the end. OpenAI sends it only if asked, in an
  extra final chunk. Anthropic spreads it across `message_start` and
  `message_delta`.
- **Clients can leave mid-answer**, and the provider keeps generating, and
  billing, unless told to stop.
- **The limits in [ADR 0008](0008-harden-the-request-path.md)** were written
  for one response body: the size cap, the deadline, the rebuilt responses
  and the model name.

Redacting output on a stream needs a hold-back window. That stays in M2 and is
not part of this decision.

## Decision

### What does not change

Authentication, routing, the request allowlist, guards, the budget
reservation and the audit intent all happen before the provider is called,
exactly as for other calls. A stream that is refused is refused with an
ordinary error response.

### Relaying

- **`stream` may be `true`.** For OpenAI, `stream_options` joins the
  allowlist.
- **Each event is relayed as soon as it arrives**, so the time to the first
  token is the provider's, not Fennas's. Events are read line by line from
  the provider and written and flushed to the client one at a time, on the
  request's virtual thread. The HTTP subscriber can queue lines from later
  events. The response byte limit bounds this queue; memory use can exceed
  one event.
- **The `model` in every event is your model's name:**
  - every OpenAI chunk
  - Anthropic's `message_start`

  Other fields, `ping` events and OpenAI's `[DONE]` pass through unchanged.
- **The response is always `text/event-stream`**, with
  `X-Content-Type-Options: nosniff`, and with `X-Fennas-Output-Limited`
  when the answer was shortened to fit a budget.
- **A provider error before the first event**, a non-`2xx` status, is
  rebuilt as an ordinary error response, as for non-streamed calls.

### Usage and budgets

- **OpenAI:** Fennas always sends `stream_options.include_usage: true`.
  - If the client did not ask for usage, the final usage chunk is read for
    settlement and **not relayed**, because some clients assume every chunk
    has a choice.
  - If the client asked for it, the chunk is relayed with the rest.
- **Anthropic:**
  - **Input:** from `message_start`, unless a later `message_delta` reports a
    larger value.
  - **Output:** from the last `message_delta`.
  - **Web searches:** from the usage's `server_tool_use`.
- **Settlement uses usage after a complete stream.** OpenAI ends a complete
  stream with `[DONE]`; Anthropic uses `message_stop`. A stream that ends
  without its terminal event is interrupted, even if it reported usage.
  Interrupted streams and streams without usable usage keep the full
  reservation charge, as in
  [ADR 0006](0006-budget-reservations.md).

### Limits

- **A gap limit:** the provider's `timeout` limits the wait for each line.
  Comments and other event lines do not reset the stream deadline.
- **A length limit:** a stream may last at most
  `fennas.max-stream-duration`, 10 minutes by default. A stream may also
  carry at most `fennas.max-response-size` bytes in total.
  The deadline also limits how long Fennas reads a streamed error body.
  It does not limit a blocked write to the client.
- **A broken limit, or a malformed event,** ends the stream.
  - **The client** gets one final error event in the endpoint's own format:
    OpenAI's `data: {"error": …}`, or Anthropic's `event: error`. The
    connection is then closed.
  - **The provider connection** is cancelled.
  - **Billing:** the call is charged its full reservation.

### When the client leaves

When writing to the client fails because the client has gone, Fennas:

- cancels the provider connection, so generation and billing stop sooner
- charges the full reservation, because the tokens already generated are not
  known
- records the outcome as `client_closed`

### The audit trail

- **New outcome results:** `interrupted`, for a limit or a malformed event,
  and `client_closed`. Both are added to
  [ADR 0007](0007-audit-trail.md)'s list.
- **The response HMAC** covers provider events after rewriting and any text
  flushed during restoration. Bytes are hashed in order after each write
  succeeds. The gateway's cost comment and interruption error event are
  excluded. A successful write does not prove the client received the bytes.
  This describes the existing hash behavior. The audit encoding and meaning
  of historical hashes stay the same.

## Alternatives considered

- **Buffering the whole stream and sending it at the end.** This is simple,
  and every non-streaming rule would apply unchanged. But it removes the only
  reason clients stream, and some clients time out waiting.
- **Passing the provider's bytes through untouched.** This is the fastest,
  but upstream model names would leak, and usage and the limits could not be
  enforced.
- **Estimating the tokens of an abandoned stream** from the text relayed so
  far. That would charge less, but a tokenizer per model is a large
  dependency. The full reservation is the safe upper bound.
- **Converting OpenAI streams into Anthropic streams, and back.** That is
  ruled out by ADR 0005.

## Consequences

- **Chat interfaces, coding agents and SDK streaming examples work through
  Fennas,** with the same policies, budgets and audit.
- **An abandoned stream costs the tenant its full reservation,** which may be
  more than the provider bills. Budgets stay safe, at the cost of being
  pessimistic.
- **Long answers stop at the stream-duration limit.** Raise it for workloads
  that need longer streams.
- **Output redaction cannot apply to streams** until M2's hold-back window.
  Until then, a policy that redacts output must refuse to stream. The
  redaction ADR settles this.
