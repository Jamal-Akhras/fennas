# Changelog

All notable changes to this project are recorded here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). Until 1.0.0, minor
versions may change the extension interfaces.

## [Unreleased]

No changes are listed beyond the [0.2.0 notes](#release-0-2-0).

<a name="release-0-2-0"></a>

## [0.2.0] - not yet released

### Security

- Rejection diagnostics no longer copy arbitrary request values, field names
  or attachment-reader exception text into signed audit records. This includes
  nested guard steps and monitored guards on allowed requests. Provider error
  text and one-time admin-created keys are also excluded from the affected
  application logs. Error codes and historical audit verification are unchanged.
  **Upgrading does not remove earlier exposure:** restrict affected audit files,
  logs, exports and backups, and revoke or rotate any recorded credential.
  Do not rewrite signed originals. See the
  [operator response](docs/operations.md#diagnostic-privacy-and-older-records).
- Inline Anthropic server-search tools that cannot be capped and reserved are
  refused when introduced by `tool_addition` blocks.
- OpenAI and Anthropic attachment blocks with conflicting payload fields are
  refused before dispatch. Image covering replaces only the field selected by
  the protocol type, leaving adjacent metadata intact.
- Gateway and admin config logs replace control characters in affected log
  fields so values cannot add forged log lines. The console constrains
  dynamic path segments to keep requests on their intended admin routes.
- Generated secret rules no longer import literal Google API keys as detector
  exceptions. See [secret detection](docs/secret-detection.md).

### Added

- Optional `X-Fennas-Request-Id` and tenant-scoped `Idempotency-Key` let
  clients recover a receipt after a lost response. When used, a durable
  audit claim precedes admission and dispatch; a replay returns the original
  receipt reference, not a cached model answer. Tenant receipt-only keys can
  read their own evidence and cannot send model requests. See the
  [receipt contract](docs/api/receipts.md) for proof, expiry, accounting
  and uncertain-dispatch semantics.
- Operators can append a signed correction to an eligible tracked gateway
  charge. Tenants can verify the correction against the original outcome.
  Corrections have their own idempotency IDs and update the original budget
  window; they do not alter token counts or redispatch the model request.
- [Operator automation](docs/api/operator-automation.md) adds versioned JSON
  for key provisioning, readiness, audit verification, receipt reconciliation
  and graceful stop. Stop drains active calls with a bounded wait while
  keeping receipt lookup available.
- Image covering is a separate per-policy beta opt-in (`cover-images`). A detected
  image value that requires covering is refused when the feature is off.
  The label stays at its original size and position inside an opaque margin.
  A separate finance holdout had 45 of 54 fields fully masked with the
  correct type. Do not rely on OCR alone to keep sensitive images from
  leaving a trust boundary. Live label readability was tested on one
  OpenAI model, not on Claude.
- **Experimental native image OCR (trusted inputs only).** The bundled
  reader is off by default; opt in at startup with
  `fennas.attachments.enabled=true`. Embedded gateways also need the optional
  `fennas-attachments` module for the bundled reader. When enabled, it reads
  inline images that require inspection and refuses PDFs before parsing them.
  Attachments that require inspection are refused when the reader is off or
  cannot read them. `unread-attachments` separately permits forwarding unread
  files for its allowed data classes. OCR runs in process and the request
  deadline does not stop an active native read. Untrusted-image OCR is not
  supported with the affected Tesseract version still bundled; see the
  [release checklist](docs/releases/0.2.0.md).
- An [enforced local-only evaluation recipe](docs/releases/0.2.0-local-evaluation.md)
  combines a model allowlist with the data-class region guard and no cloud
  fallback. It does not attest where an upstream model actually ran.
- Edits through the admin API can be tried first. A guard's mode, a tenant's
  budget and revoking a key take `?dryRun=true`, which checks `If-Match` and
  validates the result as a reload does, then answers without writing. It
  works with edits off
  ([ADR 0037](docs/adr/0037-edit-the-rest-of-the-config-from-the-console.md)).
- Every edit answers with `diff`, a unified diff of the config before and
  after, in the layout Fennas writes. Key hashes and your own detectors'
  patterns and words show as `(hidden)`. On a dry run, `version` is the one
  the write would produce. Creating a key has no dry run; its answer carries
  the diff.
- The console shows the server's diff before every edit and writes only when
  you confirm. With edits off, the same dialogs open and end in the diff to
  make by hand, with Copy and Reload.
- **Edit tenants from the console.** Add and remove a tenant, and set a
  tenant's models, policy, data class, rate limits, cost header and user
  header, each from a menu on its row; rotate a key in two steps. Every change
  shows the server's diff of `fennas.yaml` first
  ([ADR 0037](docs/adr/0037-edit-the-rest-of-the-config-from-the-console.md)).
- Admin API routes for the same: `PUT /admin/v1/tenants/{tenant}/models`,
  `/policy`, `/data-class`, `/limits`, `/show-costs` and `/user-header`,
  `DELETE /admin/v1/tenants/{tenant}/budget`, `POST /admin/v1/tenants` and
  `DELETE /admin/v1/tenants/{tenant}`.
- **Edit policies from the console.** Change, add and remove a guard; choose
  the data classes a feature is allowed for and the data classes a detector is
  redacted or refused for; add a policy, empty or copied from another, and
  remove one no tenant uses. A change that would break a rule, such as dropping
  a redaction for a stricter data class, is refused at Review in the config
  reader's own words.
- Admin API routes for the same: `POST /admin/v1/policies/{policy}/guards`,
  `PUT` and `DELETE /admin/v1/policies/{policy}/guards/{index}`,
  `PUT /admin/v1/policies/{policy}/features/{feature}`, `/redact/{detector}`
  and `/refuse/{detector}`, `POST /admin/v1/policies` and
  `DELETE /admin/v1/policies/{policy}`. `GET /admin/v1/config` lists the
  detector names.
- `scripts/update-secret-rules.py` generates the secret rules from Betterleaks,
  a weekly workflow opens a pull request when they change, and
  `scripts/MeasureSecrets.java` measures how often the detector takes ordinary
  text for a key. [Secret detection](docs/secret-detection.md) has the method
  and the numbers: on 5,000 generated prompts and 236 files of Fennas's own
  docs and code, the generated rules add no false match. The CredData run is
  not done yet.
- A performance baseline for 0.1.0: a Python harness (`benchmarks/`) that
  compares a provider called directly, through Fennas with sync audit and
  through Fennas with async audit, and its first report with the raw data
  ([report](docs/performance/2026-12-05/README.md),
  [ADR 0014](docs/adr/0014-measure-performance.md)).

### Changed

- **The `secret` detector finds the keys of about 250 services,** from rules
  generated from [Betterleaks](https://github.com/betterleaks/betterleaks),
  next to the patterns of 0.1.0
  ([ADR 0039](docs/adr/0039-take-secret-patterns-from-a-maintained-rule-set.md)).
  It still does not find passwords or a key with no fixed start. A large
  request may now reach `fennas.max-scan-time` in the `secret` detector, and
  is then refused with `500` `redaction_timeout`.

- An edit whose body has a field that does not belong is answered with `400`
  `invalid_request`. 0.1.0 ignored the field.
- **Redaction and refusal now check every string in a request**, not only
  message text ([ADR 0036](docs/adr/0036-check-every-string-in-a-request.md)).
  - Tool descriptions, the text in tool and output schemas, stop sequences,
    file names, legacy `function_call` arguments, document titles and context,
    and cited text are redacted.
  - OpenAI's `user`, `safety_identifier` and `prompt_cache_key` and
    Anthropic's `metadata.user_id` are redacted too. An email address there
    reaches the provider as `[EMAIL_1]`, the same for every user; send an
    opaque ID to keep users apart at the provider.
  - **A detected value where Fennas can't replace it refuses the request**
    with `403` `policy_denied`, identifying the detector: a tool
    name, a message's `name`, a schema's `pattern`, a provider's extra field,
    or a field let in by `unreviewed-fields`. 0.1.0 sent these values on.
  - A value split across consecutive text parts of one message is found.
- Message content, an Anthropic system prompt or a tool result that is not
  text or a list is refused, and so is an Anthropic image whose source is
  `text` or `content`.

### Fixed

- Budget reservations cover reachable price tiers and separately rounded
  token categories. Invalid usage totals and rate-limit debt cannot wrap.
- Adding a budget or changing its period waits for active calls, flushes the
  audit trail and stages the new balances before publishing the config.
  Failed recounts or managed writes leave the old config and balances intact.
  Recounting includes settled calls made before a budget existed. With audit
  off, the changed budget starts at zero for its new period.
- Audit shutdown and writer failure cannot strand an accepted write; startup
  failure releases an acquired audit writer.
- Streaming deadlines cover individual reads and streamed error bodies.
  Usage settles a call only after the provider's terminal marker; incomplete
  streams retain the reservation. Multiline events and CR, LF and CRLF framing
  are handled consistently.
- Losing a provider response after possible submission no longer releases a
  paid reservation or triggers automatic fallback. A provably unsent call
  can still fall back; its receipt stays pending until routing finishes.
- Gateway request locks are released on failures, so failed requests cannot
  leave configuration and accounting operations waiting on those locks.
- Native image reads use a private font cache when the gateway creates it.
- The TypeScript client trims trailing slashes from the gateway URL in linear
  time.
- Live usage totals now read calls and charge corrections at the same audit
  position. A correction waits for its own tenant's in-flight calls rather
  than pausing inference across all tenants.
- A delayed unauthorized response cannot clear a newer console sign-in. The
  mobile navigation contains keyboard focus and restores it when closed.
- Citations in Anthropic answers came back with placeholders when the cited
  document had been redacted. They are now restored.
- Saving a value the file already has, such as a budget limit of 50 where the
  file says 50, no longer counts as a change.
- `fennas.yaml.original` is written through a temporary file, so a crash
  can't leave half of it.

## [0.1.0] - 2026-12-01

The first release of Fennas, a policy and audit gateway for LLM traffic.

### Added

#### Endpoints and providers

- OpenAI chat completions and Anthropic messages endpoints that forward each
  request in its own format, plus `/v1/models` for each tenant. Errors come
  back in the format of the endpoint that was called.
- `GET /anthropic/v1/models`, which lists a tenant's models on Anthropic-format
  providers in Anthropic's list shape, so the Anthropic SDKs' `models.list()`
  works ([ADR 0032](docs/adr/0032-say-the-error-code-in-a-header.md)).
- Every error Fennas writes carries `X-Fennas-Error` with its code, such
  as `policy_denied`, `budget_exceeded` or `rate_limited`, on both endpoints.
  A `budget_exceeded` answer also carries `x-should-retry: false`, so the SDKs
  don't send the call again. The error bodies don't change.
- Providers in the `openai` format (OpenAI and any OpenAI-compatible server,
  such as Ollama or vLLM) and the `anthropic` format. A provider can list
  `extraFields`, its own request settings such as Ollama's `top_k` or
  `num_ctx`, which Fennas then forwards.
- Streaming on both endpoints.
  - **Relaying:** events are relayed as they arrive, with your model's name.
  - **Usage:** Fennas asks the provider for usage, settles from it, and
    hides the usage chunk from clients that did not ask for it.
  - **Limits:** a gap limit, `fennas.max-stream-duration` (10 minutes by
    default) and the response size cap end a stream with a final error event.
  - **Clients that leave:** the provider call is cancelled.
  - **Audit:** cut-off streams record `interrupted` or `client_closed`.
- `concurrent` on a provider caps the calls in flight to it across all tenants
  ([ADR 0016](docs/adr/0016-provider-fallback.md)). A call over the limit gets
  `503` `provider_busy` at once, is not audited, and is counted in the
  `fennas.providers.busy` metric.
- Fallbacks named with `fallback:` on a model, tried in order when the
  provider can't be reached, times out, is busy, or answers `401`, `403`,
  `408`, `429` or `5xx` ([ADR 0016](docs/adr/0016-provider-fallback.md)).
  - **Policy:** each fallback is checked by the tenant's policy and budget
    again, and a refused one is skipped.
  - **Formats:** a fallback must use the same format as the model it backs up.
  - **Streams:** they fall back only before the first byte reaches the client.
  - **Audit:** each attempt is its own intent and outcome, with the trace ID
    followed by `.2`, `.3` and so on.
- A circuit breaker for each provider. After five failures in a row, calls
  skip the provider for 30 seconds and go to a fallback, or get `503`
  `provider_unavailable` with `Retry-After` at once. Then one call tries the
  provider again, and an answer closes the breaker.
- Claude Code works through Fennas with the request review on
  ([ADR 0020](docs/adr/0020-agent-clients-and-skills.md)). Its fields, betas
  and blocks were recorded and reviewed, a tool it adds mid-conversation is
  checked like any other, and the context it sends to Anthropic's tool-use
  safeguards is redacted. A recorded session is replayed in the build, and
  [docs/integrations/claude-code.md](docs/integrations/claude-code.md) shows how to set
  it up.

#### Tenants, policy and redaction

- `fennas.yaml` configuration: providers, models with prices and output
  caps, tenants, hashed keys, data classes and policies. Secrets are
  `${env:...}` references only.
- Request size and data-class guards. Data classes can only be made stricter,
  and each class goes only to the regions it allows.
- `userHeader` on a tenant names the request header that says which user is
  calling ([ADR 0023](docs/adr/0023-attribute-calls-to-a-user.md)). Its value
  is recorded as an HMAC and never sent to a provider. Any client that can
  send a header can name its user this way. A config with a `userHeader` and
  the audit trail off is rejected.
- A `tool-names` guard refuses a request that defines a tool with a listed
  name, or one missing from an `allow` list
  ([ADR 0024](docs/adr/0024-refuse-tools-by-name.md)). It checks tool
  definitions only, so tools written into a prompt are not seen.
- Shadow mode for guards ([ADR 0022](docs/adr/0022-shadow-mode.md)). A guard
  with `mode: monitor` runs like any other, but its refusal is only recorded:
  the request goes on, the client sees nothing different, and the
  `fennas.guards.monitored` metric counts it. Intents with a monitored step
  are version 3 of the audit record, with the step marked
  `"mode":"monitor"`. A policy whose data-class guard is monitored still
  loads, with a warning at startup.
- Redaction of patterned personal data
  ([ADR 0012](docs/adr/0012-redact-personal-data.md)). A policy's `redact`
  setting replaces email addresses, card numbers, IBANs, phone numbers,
  UK National Insurance and US Social Security numbers, and IP addresses with
  placeholders such as `[EMAIL_1]` for the data classes it names, and the
  answer gets the real values back, in streams and tool-call arguments too.
  Its `refuse` setting stops a request that carries an API key or private key
  with `403`.
- Detectors of your own under `detectors:`, as a regular expression or a list
  of terms, used in `redact` and `refuse` like the built-in ones
  ([ADR 0013](docs/adr/0013-custom-detectors.md)). A named group `value`
  limits what a pattern replaces, terms match whole words in any case, and
  `fennas.max-scan-time` (200 ms by default) refuses a request with `500`
  `redaction_timeout` rather than let a slow pattern of your own hold it. The
  limit stops only your patterns; the built-in detectors and lists of terms
  run to the end.
- Limits per tenant on requests a minute, tokens a minute and calls at a time
  ([ADR 0015](docs/adr/0015-tenant-rate-limits.md)). A tenant over a limit
  gets `429` `rate_limited` with `Retry-After` before its request is read.
  These refusals are counted in the `fennas.limits.refused` metric rather
  than audited, and each instance enforces the limits on its own.
- `POST /admin/v1/config/reload`, which validates the file and swaps it in
  atomically.

#### Budgets and prices

- Per-tenant budgets: the worst case is reserved before the call, settled from
  reported usage, and over-budget requests are refused with `429`. Near the
  limit, a call's output cap is lowered to fit what is left, and
  `X-Fennas-Output-Limited` says so. Amounts are integer nano-units, never
  floating point, and token costs round up.
- A reload that changes a budget's period, or gives a tenant its first
  budget, counts the spend again from the audit trail.
- Budgets survive restarts. At startup, Fennas replays the current period
  from the audit trail.
  - **Finished calls:** each is charged its settled cost.
  - **Calls with no outcome:** these were cut off by a crash, and are charged
    their full reservation.
  - **A damaged trail:** a line torn by a crash is skipped. Any other
    unreadable line stops startup and points to `audit verify`.
- Prices per million tokens for input, output, cache reads and cache writes,
  with optional rates for `reasoning` tokens and for cache writes kept for an
  hour (`cacheWrite1h`, which defaults to twice the input price on `anthropic`
  providers, as Anthropic charges), and `longContext` tiers that price the
  whole call once its prompt reaches `fromTokens`.
- A price catalog generated from [models.dev](https://models.dev) ships inside
  the jar, with `scripts/update-prices.py` to regenerate it and a weekly
  workflow that opens a pull request when a price changes.
- `price` is optional for models on known hosts, such as OpenAI, Anthropic and
  DashScope, and for providers that name a catalog with `catalog:`; the
  catalog's price is used. `price: free` marks a model that costs nothing. A
  model with no price and no catalog entry stops the config from loading. The
  config version includes the catalog version.
- `prices show <provider> <model>` prints a catalog price as config, and
  `prices pin <fennas.yaml>` prints the catalog prices a config uses, so a
  team can paste them in and own them.
- Tenants with `showCosts: true` get `X-Fennas-Cost-Max` and
  `X-Fennas-Cost` on each response. A stream carries the maximum in its
  headers and ends with `: fennas-cost <amount>`.
- `X-Fennas-Dry-Run: true` returns a cost estimate without calling the
  model or reserving any budget. It runs every check a real call would, is
  audited with the result `dry_run` and a cost of zero, and is only for
  tenants with `showCosts`.

#### Audit, metrics and reports

- A signed, batch-chained audit trail
  ([ADR 0007](docs/adr/0007-audit-trail.md)). Records are hashed from a fixed
  binary encoding into RFC 6962 Merkle trees. Each root is chained to the one
  before and signed with Ed25519, and prompts and answers are kept only as
  HMACs. Writes are synchronous with group commit, or asynchronous. A request
  whose intent cannot be recorded is refused. Intents with redactions record
  how many values of each kind were replaced and an HMAC of what was sent.
- `audit keys create` and `audit verify`.
- Prometheus metrics at `/actuator/prometheus` on the management port
  ([ADR 0017](docs/adr/0017-metrics-traces-and-usage.md)): requests by result,
  tokens by type and cost for each tenant, model and provider, provider
  latency, time to a stream's first event, budget spent and available, calls
  in flight to each provider, and `fennas.fallbacks`. The token and latency
  metrics use the OpenTelemetry GenAI names, and provider latency and time to
  first event have histogram buckets for percentiles.
- A Grafana dashboard in `docs/grafana/fennas.json` for those metrics.
- OpenTelemetry traces over OTLP, off until an endpoint is set. A request's
  span joins the client's trace and has a child span for each step and each
  provider attempt. Spans never carry prompts or answers, and `traceparent`
  is never sent to providers.
- A usage report summed from the audit trail, on the admin port at
  `GET /admin/v1/usage` and on the command line as `fennas usage`: calls,
  refusals by code, tokens and cost by tenant, model, key, user or day.
  `GET /admin/v1/budgets` shows each budget's spent, reserved and available
  amounts.
- Intents with a user are version 4 of the audit record. The usage report
  also groups `by=user`, and `fennas audit user` prints the hash a user ID
  is recorded under.

#### Running it

- `init`, which writes a working `fennas.yaml` and a `fennas.env` holding
  the audit keys, an admin token and `FENNAS_ADMIN_EDITS=file`, so the
  console's edits work at once. Remove that line to keep the file read-only.
  The tenant it creates has `userHeader: X-Fennas-User`. The secrets file is
  readable only by its owner from the moment it exists, nothing is ever
  overwritten, and only the tenant key is printed.
- `keys create`, which prints a new tenant key once with the config line that
  matches it.
- The admin API on its own port, with a published OpenAPI contract checked in
  CI, and health probes on the management port.
- A non-root container image on a distroless Java 25 base, published to
  `ghcr.io/jamal-akhras/fennas` with a build provenance attestation, and the
  server jar with an SBOM for the server and one for the console on each
  GitHub release, attested the same way.
- `fennas-spring-boot-starter`, which runs the gateway inside a Spring
  Boot 4.1 application on Spring MVC
  ([ADR 0021](docs/adr/0021-spring-boot-starter.md)). The server is built on
  it and adds the admin API, the CLI and the image.
- `fennas-core`, `fennas-providers`, `fennas-spring-boot-starter` and
  `fennas-client` on Maven Central as `io.github.jamal-akhras`, with
  sources, Javadoc and signatures.
- The log says which address each port listens on at startup, and how to
  accept other machines when only localhost can connect.
- Startup problems, such as a missing or invalid config, an unset secret or an
  audit directory already in use, are reported in one short message without
  a stack trace.
- `scripts/record-shapes.py`, which relays a client's calls and records their
  shape without their content, for reviewing new clients.

#### Client libraries

- Client libraries for Python, TypeScript and Java: `fennas` on PyPI and npm,
  and `fennas-client` on Maven Central. Each gives you the
  official OpenAI or Anthropic client already pointed at Fennas, with the
  tenant key and headers set, and reads a call's receipt and a refusal's code
  ([ADR 0031](docs/adr/0031-client-libraries-wrap-the-official-sdks.md)).
  - **Python:** `pip install "fennas[openai]"` or `[anthropic]`, then
    `import fennas`. Python 3.10 or later, with async clients too.
  - **TypeScript:** `npm install fennas openai` or
    `@anthropic-ai/sdk`, then import from `fennas/openai` or
    `fennas/anthropic`. Node 22 or later.
  - **Java:** `io.github.jamal-akhras:fennas-client` on Maven Central, with
    `FennasOpenAI` and `FennasAnthropic`. Java 17 or later.
- The libraries read `FENNAS_BASE_URL` and `FENNAS_API_KEY` and nothing
  else, and never use a vendor's key variable.
- The PyPI and npm packages are published by the release workflow, with
  attestations and provenance that point at this repository
  ([ADR 0033](docs/adr/0033-publish-the-client-libraries.md)).

#### The console

- A console at `/console/` on the admin port
  ([ADR 0025](docs/adr/0025-console-as-a-static-app.md)): a static app in
  TypeScript and Preact, built into the server jar by the Maven build with a
  pinned Node, so nobody installs Node by hand. `GET /` on the admin port
  redirects to it. It has six pages: Flow, Activity, Metrics, Usage, Audit and
  Config. `FENNAS_CONSOLE_ENABLED=false` removes it.
  - **Served strictly:** every response under `/console/` carries a
    Content-Security-Policy that allows only its own files, `nosniff`,
    `Referrer-Policy: no-referrer` and `Cross-Origin-Opener-Policy:
    same-origin`. Nothing is loaded from another host, and the build fails if
    the first load goes over 80 kB gzipped.
  - **Sign-in:** the console asks for the admin token and keeps it in the
    tab's `sessionStorage`. There is no cookie
    ([ADR 0026](docs/adr/0026-console-sign-in.md)).
  - **Dark and light themes,** dark by default, with system fonts.
  - **A preview switch** in the top bar redraws the flow page as it would be
    without Fennas. It changes nothing.
  - **Flow** draws every tenant, the selected tenant's policy and its
    providers, with a line for anything that had calls in the last 15 minutes
    and a card that counts the refused ones.
  - **Metrics** covers the last 5, 15 or 60 minutes: calls, the share that
    failed or was refused, spend and latency against the period before, each
    provider's health, one chart over time, why calls were stopped, the
    tenants and models behind the traffic, and how fast each budget is spent.
- Live numbers without Prometheus
  ([ADR 0027](docs/adr/0027-live-data-for-the-console.md)). One background
  reader follows the audit trail's newest file, off the request path, and
  `GET /admin/v1/live` and `GET /admin/v1/activity` answer from what it keeps:
  two hours of 5-second totals, an hour of counts for each tenant, model,
  provider and guard, and the latest 200 calls. `/live` takes a window of 1 to
  60 minutes and buckets of 5, 15 or 60 seconds, and gives the window's totals
  beside those of the window before, provider errors and stopped streams
  apart from other failures, and latency by provider, tenant and model. Both
  answer `409` `audit_off` with the trail off.
- The audit trail through the admin API
  ([ADR 0028](docs/adr/0028-audit-trail-through-the-admin-api.md)):
  `GET /admin/v1/audit`, `/audit/batches`, `/audit/batches/{batch}`,
  `/audit/records/{id}` and `/audit/verification`. `fennas-core` gains
  RFC 6962 inclusion proofs. The console draws batches and a batch's tree, and
  checks a request's proof in the browser; over plain HTTP from another
  machine the browser can't hash, so it shows the server's result and says so.
  Long reads run one at a time and answer `429` `audit_busy` otherwise.
- `GET /admin/v1/config` shows the running config, without key hashes and
  detector terms, and whether edits are on.
- Four edits through the admin API and the console
  ([ADR 0029](docs/adr/0029-config-in-the-console.md)), off unless
  `FENNAS_ADMIN_EDITS=file`: a guard between `enforce` and `monitor`
  (`PUT /admin/v1/policies/{policy}/guards/{index}/mode`), a tenant's budget
  (`PUT /admin/v1/tenants/{tenant}/budget`), a new key shown once
  (`POST /admin/v1/tenants/{tenant}/keys`) and revoking a key
  (`DELETE /admin/v1/keys/{id}`).
  - **Writes:** each needs `If-Match` with the config version (`428` without
    it, `412` if the version or the file has moved), validates the new file as
    a reload does and swaps it in atomically. The file is rewritten in a fixed
    layout and its comments are not kept; the first write saves the original
    as `fennas.yaml.original`.
  - **History:** every version that ran is kept in `config-history/`.
  - **Startup:** with edits on and a file or folder that can't be written, the
    server stops and says which path.
  - **Asking first:** the console shows the lines of YAML that change and
    asks, and warns when a change widens what can happen.
  - **Off:** with edits off the routes answer `409` `edits_off`, and the
    console shows the YAML to write, with Reload.

### Security

- Requests are checked against an allowlist before they are forwarded, and the
  refusal is audited ([ADR 0008](docs/adr/0008-harden-the-request-path.md)).
  Fennas refuses:
  - fields it has not reviewed, and `anthropic-beta` headers it has not
    reviewed
  - provider-side tools such as web fetch and code execution
  - fields that send data elsewhere or change pricing, such as `mcp_servers`,
    `store: true`, and `speed: "fast"`, which bills Anthropic's fast mode at
    twice the price
  - images, documents and files that the provider would fetch by URL or ID
- A value that a refusal quotes from the request, such as a field, a tool or a
  content type, is cut to 100 characters and stripped of control characters,
  and a refusal message is cut to 1,000, so a request cannot grow the audit
  trail or the log.
- Policies can allow `remote-images`, `remote-documents`, `provider-files` and
  `unreviewed-fields` for named data classes. Server tools, refused fields and
  refused betas stay blocked even with `unreviewed-fields`.
- Anthropic web search can be allowed with the `web-search` feature.
  - **Searches are capped** at the model's `maxWebSearches`.
  - **Budgets include the fee:** budgets reserve the search fee from
    `price.webSearch`, priced per 1,000 searches, and charge the searches the
    provider reports.
  - **Pricing is checked at startup:** a policy that allows web search makes
    that price a required setting.
- A config is rejected if a tenant with a data class has a policy with no
  data-class guard, so a tenant's data class can never go unenforced.
- A config is rejected if asking for a stricter data class could drop a redact
  or refuse rule, or unlock a feature the tenant's own class does not have.
- Fields Fennas refuses for where they send data or how they are billed
  cannot be listed in a provider's `extraFields`.
- Budget reservations count every answer that `n` asks for, and add 5,000
  tokens for each inline image. The output cap never goes below
  `maxOutputTokens.floor`, 256 by default; below the floor the call is refused
  with `429`.
- `max_tokens` is filled in only for tenants with a budget, so other requests
  keep the provider's own default and thinking models are not cut short.
- Provider responses are bounded.
  - **Size:** a body larger than `fennas.max-response-size` (32 MB by
    default) is cut off and reported as `502 provider_invalid_response`.
  - **Time:** a provider's `timeout` covers the whole response, so a body sent
    slowly cannot hold a call open.
  - **Audit and billing:** such calls are audited with the result
    `invalid_response` and charged their full reservation.
- Provider responses are rebuilt.
  - **Successful bodies** must be JSON objects, and their `model` is your
    model's name, not the provider's.
  - **Provider errors** keep the provider's message only for `400`, `404`,
    `413` and `422`. A `429` keeps its `Retry-After` but says no more, and
    provider failures become `502`.
  - **Every response** is `application/json` with
    `X-Content-Type-Options: nosniff`.
- Every `/v3/api-docs` path, including the YAML document, is served only on the
  admin port.
- The admin API needs a token.
  - **Requests:** every admin request must send `Authorization: Bearer` with
    `FENNAS_ADMIN_TOKEN`, which must be at least 32 characters.
  - **Without the token** the admin API is off and answers `503`.
  - **Browsers:** a web page can't send the bearer token, so a page someone
    opens can't reach the admin API.
- The gateway, admin and metrics ports listen only on `127.0.0.1` unless
  `FENNAS_ADDRESS`, `FENNAS_ADMIN_ADDRESS` or `FENNAS_METRICS_ADDRESS`
  says otherwise. The image listens on all of its own interfaces, and the
  documented `docker run` publishes every port on the host's `127.0.0.1` only.
- Audit trails are private on Linux and macOS: the directory is `0700` and its
  files `0600`.
- A weekly workflow checks the distroless base image. When its digest has
  moved, the workflow opens a pull request with the new one and runs CI on it,
  so the image's Java runtime and libraries keep getting patches.
- The build runs Error Prone, NullAway, Spotless, JaCoCo coverage floors, PIT
  mutation testing on core, CodeQL and OpenSSF Scorecard, pins every action to
  a commit, and produces a CycloneDX SBOM.

[Unreleased]: https://github.com/Jamal-Akhras/fennas/compare/v0.2.0...HEAD
[0.2.0]: https://github.com/Jamal-Akhras/fennas/compare/v0.1.0...v0.2.0
[0.1.0]: https://github.com/Jamal-Akhras/fennas/releases/tag/v0.1.0
