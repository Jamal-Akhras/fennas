# Operating Fennas

Commands here use the `fennas` alias from the [quickstart](../README.md#quickstart).

| Port | Serves |
|---|---|
| 8080 | The gateway API, for applications: `/v1/chat/completions`, `/v1/models`, `/anthropic/v1/messages` and `/anthropic/v1/models` |
| 8081 | The admin API, its [OpenAPI contract](api/admin-openapi.json) and the [console](console.md), for operators. Loopback only unless `FENNAS_ADMIN_ADDRESS` says otherwise, and every API call needs the admin token |
| 9090 | Health probes and Prometheus metrics at `/actuator/prometheus`. Readiness reports down if the audit trail cannot be written. Loopback only unless `FENNAS_METRICS_ADDRESS` says otherwise |

- **Who can connect:**
  - All three ports listen only on `127.0.0.1` unless `FENNAS_ADDRESS`,
    `FENNAS_ADMIN_ADDRESS` and `FENNAS_METRICS_ADDRESS` say otherwise.
  - The image sets all three to `0.0.0.0`, so it listens on all of its own
    interfaces, and `docker run -p` decides what the host exposes.
  - Fennas speaks plain HTTP. For clients on other machines, put a
    TLS-terminating proxy in front of it.
  - The metrics on port 9090 name your tenants and models and show their
    spend, with no authentication. Publish 9090 only to your scraper. With
    `java -jar`, a Prometheus server on another machine needs
    `FENNAS_METRICS_ADDRESS` set to an address it can reach.

- **Metrics** ([ADR 0017](adr/0017-metrics-traces-and-usage.md)), for
  each tenant, model and provider:
  - `fennas_requests_total` by result or refusal code
  - `gen_ai_client_token_usage` by token type, and `fennas_cost_total`
  - `gen_ai_client_operation_duration_seconds` for each provider call, and
    `fennas_stream_first_event_seconds` for streams
  - `fennas_budget_spent` and `fennas_budget_available`, and
    `fennas_providers_in_flight`
  - `fennas_limits_refused_total`, `fennas_providers_busy_total` and
    `fennas_fallbacks_total`
  - `fennas_guards_monitored_total` by guard, for what a guard in
    `mode: monitor` would have refused

  Prompts, answers, key IDs and users never appear in metrics. To see them,
  import [docs/grafana/fennas.json](grafana/fennas.json) into
  Grafana and pick your Prometheus data source: calls, refusals, spend,
  budgets, tokens, provider latency, fallbacks and calls in flight, filtered
  by tenant, model and provider.

- **Traces:** set
  `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT=http://collector:4318/v1/traces`
  to send OpenTelemetry traces, sampled at 10% unless
  `MANAGEMENT_TRACING_SAMPLING_PROBABILITY` says otherwise. Each request's
  span joins the client's trace when it sends `traceparent`, and has child
  spans for the guards, the redaction scan, the budget, each audit write and
  each provider attempt, with the GenAI token counts. Spans never carry
  prompts or answers, and providers never receive `traceparent`.

- **The admin token:** set `FENNAS_ADMIN_TOKEN` to a random string of at
  least 32 characters, for example the output of `openssl rand -hex 32`.
  - **Without it**, the admin API answers `503`.
  - **Requests without the right token** get `401`. A web page cannot send it
    on its own, so a browser cannot be used to call the admin API behind your
    back. The console sends it from code you opened it with, and keeps it in
    the tab only.
- **Reload the config:**
  `curl -X POST -H "Authorization: Bearer $FENNAS_ADMIN_TOKEN" http://127.0.0.1:8081/admin/v1/config/reload`.
  A broken file returns `422` and leaves the running config in place. A
  change to the `audit` section returns `409`, because it needs a restart.
  Adding a budget or changing its period waits up to five seconds for all active
  model calls to finish, including streams. If any call has more than five seconds
  left, the change fails with `422 budget_recount_failed`. New model calls across
  the gateway queue behind the change while it waits. When the wait times out,
  those calls proceed; the failed change does not refuse them. If active calls
  finish in time, new calls keep waiting while Fennas rebuilds the balances.
  Make these changes when traffic is quiet.

  Fennas flushes accepted audit writes before rebuilding balances. A failed
  recount also returns `422 budget_recount_failed`. Running config and balances
  stay unchanged. A managed edit also leaves the config file unchanged.
  With audit off, the changed budget starts at zero for its new period.
  Rebuilding balances can take longer than five seconds; it depends on the
  retained audit history.
  A live budget cannot be switched to another currency in place. Drain calls
  and plan the ledger migration before restarting; amounts from one currency
  are not opening balances in another. For durable per-attempt evidence and
  tenant-only recovery after a lost response, see [tenant receipts](api/receipts.md).
- **Usage and budgets:**
  `curl -H "Authorization: Bearer $FENNAS_ADMIN_TOKEN" "http://127.0.0.1:8081/admin/v1/usage?from=2026-11-01&by=tenant"`
  sums the audit trail: calls, refusals by code, tokens and cost, by
  `tenant`, `model`, `key`, `user` or `day`. The numbers come from the same
  records `audit verify` checks. The live report captures one published audit
  position and its authenticated corrections before reading the files. Calls
  or corrections published later appear in the next report, not partway
  through this one. The offline CLI verifies the trail
  against the configured public keys when it encounters a correction.
  Neither report is a vendor invoice. Independently verify the trail when
  using it as evidence. For a paid call without a budget reservation,
  a timeout, lost response, or missing usage can contribute zero to the
  gateway's spend total while the receipt classifies the charge as unknown.
  That total is not confirmation of zero upstream cost.
  `fennas usage fennas.yaml --by model`
  prints the same table, and `/admin/v1/budgets` shows each budget's spent,
  reserved and available amounts.
  `fennas audit user fennas.yaml <id>` prints the hash a user
  ID is recorded under, to find that person's row in a report `by=user`. It
  needs the audit keys in its environment.
- **Audit modes:**
  - In `sync` mode, which `fennas init` writes, each record is fsynced before the request
    moves on, and concurrent requests share fsyncs.
  - `async` mode doesn't wait. It can lose the last records in a crash.
    An operator charge correction is an exception: even in async mode,
    a successful response requires a durable correction and signed seal.
  - **Unsealed correction at startup:** if a complete correction record
    is present without its matching valid seal, the gateway refuses to
    reopen the financial ledger. An interrupted write and the loss of a
    previously acknowledged seal cannot be distinguished from those bytes
    alone. Preserve the directory; do not delete the line, re-sign it, or
    submit a replacement correction. Compare the operator's saved receipt
    and last trusted seal to a separate complete backup. Recover only a
    verified history that includes subsequent acknowledged activity. If
    no such history is available, keep writes stopped and reconcile the
    missing evidence with the operator; do not infer the charge was zero.
  - If an intent cannot be queued, the request is refused with `503`.
    In sync mode, the intent must reach durable storage before the provider
    is called. Async mode does not wait for that write. A failed outcome write
    is logged, but an answer already obtained from the provider is still
    returned. See [ADR 0007](adr/0007-audit-trail.md#writing).
- **Secrets** are only ever `${env:NAME}` references in the config file.
- **Logs:** provider failures record the provider and status, without the
  provider's error text. Selected provider errors still reach the calling
  client in the endpoint's usual error format; applications should avoid
  logging those response bodies.

### Diagnostic privacy and older records

Rejection diagnostics describe the reason without echoing arbitrary request
values, field names or reader exception text. This applies to the audit's
decision and guard steps, including monitored guards that allow a call to
continue. Known protocol fields, configured identifiers and attachment
positions can still identify the relevant rule. Status codes and refusal
codes are unchanged; applications should use those codes rather than matching
error-message text.

The diagnostic privacy fix prevents new exposure. Older audit records may
contain secrets or personal data in rejection messages, including guard steps
on allowed, monitored calls. Older logs can also contain those diagnostics or
provider error text. Restrict access to affected audit files, logs, exports
and backups, and inspect them only in a controlled environment. Administrative
audit and live-call views can display the retained messages too. If a real
credential was recorded, revoke or rotate that credential and review access
to the affected copies; upgrading does not make the credential private again.

Do not edit, redact or re-sign historical audit files in place. They remain
verifiable as written, and changing a signed message breaks that verification.
Retain required originals under restricted access and apply the deployment's
retention and incident-response procedures to affected copies. Any redacted
export is a separate derivative, not the original signed evidence. No automatic
history rewrite or deletion occurs during upgrade.
