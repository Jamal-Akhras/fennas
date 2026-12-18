# Configuration

`fennas.yaml` is the source of truth for gateway policy. The server, the
starter and the CLI load the same policy model. Startup settings such as
`fennas.attachments.enabled` are Spring properties, not policy entries.

```yaml
currency: USD
dataClasses: [public, internal, confidential, restricted]   # least to most strict

providers:
  anthropic: { format: anthropic, baseUrl: https://api.anthropic.com, apiKey: "${env:ANTHROPIC_API_KEY}", region: us }
  ollama:    { format: openai, baseUrl: http://gpu-box:11434/v1, region: local, concurrent: 2 }

models:
  claude-sonnet:
    provider: anthropic
    upstream: claude-sonnet-4-5
    price: { input: 3.00, output: 15.00, cacheRead: 0.30, cacheWrite: 3.75 }   # per million tokens
    maxOutputTokens: { default: 2048, cap: 8192 }
  qwen3:
    provider: ollama
    upstream: qwen3:32b
    price: free
    maxOutputTokens: { default: 4096, cap: 16384 }

tenants:
  support-bot:
    dataClass: confidential          # default; headers can only make it stricter
    models: [claude-sonnet, qwen3]
    policy: default
    userHeader: X-OpenWebUI-User-Id  # optional; the user is recorded as an HMAC
    budget: { limit: 50.00, period: monthly }
    limits: { requestsPerMinute: 60, tokensPerMinute: 200000, concurrent: 8 }

keys:
  - { id: k7Qm2xPa9bCd, tenant: support-bot, sha256: 3f1c…9ab2 }

policies:
  default:
    guards:
      - type: request-size
        maxBytes: 1048576
      - type: tool-names
        refuse: [run_command, "delete_*"]
      - type: data-class
        regions: { public: [us, eu, local], internal: [us, eu, local], confidential: [local], restricted: [local] }
    redact:                        # replaced before the call, restored in the answer
      email: [internal, confidential, restricted]
      iban: [internal, confidential, restricted]
      customer-id: [internal, confidential, restricted]
    refuse:                        # never sent
      secret: [public, internal, confidential, restricted]
      codenames: [public, internal, confidential, restricted]

detectors:                         # your own, next to the built-in ones
  customer-id: { pattern: "CUST-[0-9]{6}" }
  codenames: { terms: [Bluebird, Project Falcon] }

audit:                             # required; 'mode: off' must be written out
  mode: sync                       # sync | async | off
  directory: audit
  publicKey: MCowBQYDK2VwAyEA…
  signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
  hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
```

- **Tenants** may call only the models they list; any other model is reported as
  not found. Once `dataClasses` are defined, every tenant needs a default
  class, and a request header may move it to a stricter class only. So that
  a stricter class never protects less, a `redact` or `refuse` rule listed for
  a class must be listed for every stricter class the tenant can reach, and a
  feature allowed for a stricter class must be allowed for the tenant's own.
  A config that breaks this does not load, and the error names the tenant and
  the class to add.
- **`redact` and `refuse`** run on every string of a request. Text that can
  be rewritten (messages, tool results, tool descriptions, schema text, stop
  sequences, and the identifier fields `user`, `safety_identifier`,
  `prompt_cache_key` and `metadata.user_id`) is redacted, or refused, as
  listed. A detected value where Fennas cannot rewrite, such as a tool name,
  a message's `name` or a provider's extra field, refuses the request with
  `403`, naming the field. To let such a field through, take the detector off
  that data class. Numeric values and thinking blocks are not scanned as text.
  When attachment inspection is required, a gateway with the bundled reader
  off (the default) refuses the request. With the
  [experimental reader enabled](deploy.md#experimental-image-ocr-beta), it
  reads trusted inline images and refuses PDFs before parsing them.
  `cover-images` permits covering a detected value; it does not enable OCR.
  `unread-attachments` explicitly bypasses inspection for the listed classes;
  it does not scan PDFs or make images safe
  ([ADR 0036](adr/0036-check-every-string-in-a-request.md),
  [ADR 0038](adr/0038-read-images-and-pdfs.md)).
- **Rotating the audit signing key:** configure the new active key pair as
  usual. List any previously trusted Ed25519 public keys under
  `audit.trustedPreviousPublicKeys` (a YAML list, in the same base64 DER
  format as `audit.publicKey`). This lets the gateway authenticate older
  signed charge corrections on restart. Previous **private** keys are not
  needed. Pin these keys from your own records, not from a receipt response.
- **Restricted banking requests:** keep the built-in `iban` detector for
  checksum-valid values. Two optional, alternative policy fragments show
  how to [refuse plausible IBAN formats in six countries](examples/refuse-iban-shape.yaml)
  or [refuse an explicit IBAN caption](examples/refuse-iban-caption.yaml).
  Both refuse the *whole request* and also apply to plain text. A caption
  can match a harmless form; a country-format rule can miss a corrupted
  OCR prefix. Neither rule reconstructs digits or creates a placeholder.
  Merge the selected entries into the relevant policy, use an existing data
  class, and do not configure the same detector to redact and refuse that class.
- **`secret`** finds the keys of about 250 services, such as GitHub, Stripe,
  Slack and AWS keys, from rules generated from Betterleaks, and the keys and
  private keys the built-in patterns know. It does not find a password or a
  key with no fixed start. A very large request can reach `fennas.max-scan-time`
  in this detector, and is then refused with `500` `redaction_timeout`.
  This is a shared elapsed-time limit on the request's scan. The detector
  named in the diagnostic is where expiry was observed, not necessarily
  what consumed the time. What
  it finds and misses, and how often it takes ordinary text for a key, is
  in [secret detection](secret-detection.md)
  ([ADR 0039](adr/0039-take-secret-patterns-from-a-maintained-rule-set.md)).
- **Guards** are `request-size`, `data-class` and `tool-names`. The data-class guard fails
  closed: a class with no listed regions, or a provider with no region, is
  refused. The `tool-names` guard refuses a request that defines a tool
  with a listed name (`*` matches any run of characters), or one not on an
  `allow` list. It sees tool definitions only, and the client chooses the
  names ([ADR 0024](adr/0024-refuse-tools-by-name.md)).
- **Users:** a tenant's `userHeader` names the request header that says which
  person is calling. Its value is recorded as an HMAC, and `usage --by user`
  groups by it. The header is the application's word, not proof
  ([ADR 0023](adr/0023-attribute-calls-to-a-user.md)).
- **Shadow mode:** a guard with `mode: monitor` records what it would have
  refused, in the audit trail and the `fennas.guards.monitored` metric,
  without refusing, so a new guard can be measured before it is enforced
  ([ADR 0022](adr/0022-shadow-mode.md)).
- **Models** are the names applications ask for. Each maps to one provider,
  the provider's own model name, a price and an output-token cap. Every model
  has a known price before its first request. The price comes from the config,
  or from the reviewed catalog that ships with each release
  ([ADR 0009](adr/0009-price-catalog.md)). Nothing is fetched at runtime.
  A price can also give reasoning tokens and hour-long cache writes their own
  rates, and list long-context tiers that apply once a prompt reaches a size.
- **Secrets** are references, never values, and are never logged:
  `${env:NAME}`.
- **Tenant keys** never appear in configuration; only their hashes do.
  `fennas keys create` prints a new key once, with the line to add.
- **Reloads** validate the new config and swap it in atomically, through
  `POST /admin/v1/config/reload`. An invalid config never replaces a running
  one, and each decision records the config version that made it. A reload
  that changes a tenant's budget period, or gives it its first budget, sums
  the audit trail again for that tenant, so its spend is not lost.
- **Edits through the admin API** are off unless `FENNAS_ADMIN_EDITS=file`
  ([ADR 0029](adr/0029-config-in-the-console.md)). These routes change the
  file: a guard's mode, a tenant's budget, create and revoke a key, add and
  remove a tenant, and `PUT /admin/v1/tenants/{tenant}/models`, `/policy`,
  `/data-class`, `/limits`, `/show-costs` and `/user-header`, with
  `DELETE /admin/v1/tenants/{tenant}/budget`, and for policies
  `POST /admin/v1/policies/{policy}/guards`, `PUT` and `DELETE`
  `/admin/v1/policies/{policy}/guards/{index}`,
  `PUT /admin/v1/policies/{policy}/features/{feature}`, `/redact/{detector}`
  and `/refuse/{detector}`, `POST /admin/v1/policies` and
  `DELETE /admin/v1/policies/{policy}`. A write
  reads the file, changes the document, validates it as a reload does, writes
  it beside the original, moves it into place atomically and swaps the
  running config, under the reload's lock. It needs `If-Match` with the
  running config version: `428` without it, `412` if the version or the file
  is not the running one. The file is rewritten in a fixed layout and its
  comments are not kept; the first write saves the hand-written file as
  `fennas.yaml.original`. Every version that ran, at startup, on reload and
  on write, is kept in `config-history/<version>.yaml` next to the file, so
  the version named in an audit record can be looked up. With edits on and a
  file or folder that can't be written, the server doesn't start. Every
  route except create a key takes `?dryRun=true`, and every answer carries
  `diff`, a unified diff of the file before and after
  ([ADR 0037](adr/0037-edit-the-rest-of-the-config-from-the-console.md)). A
  dry run does what a write does up to the write and then answers without
  writing; its `version` is the one the write would produce. It works with
  edits off, where a write answers `409` `edits_off`. Adding a tenant with a
  name that is taken answers `409` `already_exists`, and removing a tenant that
  still has keys, or a policy that a tenant still uses, answers `409`
  `in_use`. A change the reader refuses, such as a redaction a stricter data
  class could avoid, answers `422` `invalid_config` with the reader's sentence.
  A body with a field that does not belong answers `400` `invalid_request`.
  Key hashes and your own detectors' patterns and words show as `(hidden)` in
  the diff. Saving a value the file already has is not a change.

## The config `fennas init` writes

The config from the [quickstart](../README.md#quickstart), with comments added here:

```yaml
dataClasses: [public, internal, confidential]

providers:
  ollama: { format: openai, baseUrl: "http://localhost:11434/v1", region: local }

models:
  qwen3:
    provider: ollama
    upstream: "qwen3:8b"
    price: free
    maxOutputTokens: { default: 1024, cap: 4096 }

tenants:
  my-app:
    models: [qwen3]
    dataClass: internal
    userHeader: X-Fennas-User
    # budget: { limit: 5.00, period: monthly }  for a priced model
    # limits: { requestsPerMinute: 60, concurrent: 4 }

keys:
  - { id: …, tenant: my-app, sha256: … }

policies:
  default:
    guards:
      - { type: request-size, maxBytes: 1048576 }
      - type: data-class
        regions: { public: [local], internal: [local], confidential: [local] }
    features:                                 # confidential data stays strict
      remote-images: [public, internal]
      cover-images: [public, internal]       # beta: allow detected values in images to be covered
    redact:                                   # sent as [CARD_1], restored in the answer
      card: [public, internal, confidential]
    refuse:                                   # an API key or private key anywhere in the request stops it
      secret: [public, internal, confidential]

audit:
  mode: sync
  directory: audit
  publicKey: …
  signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
  hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
```

The `fennas.env` next to it holds the audit keys, the admin token and `FENNAS_ADMIN_EDITS=file`. Secrets appear in the config only as `${env:NAME}` references.

## A hosted provider

To use OpenAI instead of Ollama, change these parts of the config above and
leave the rest as it is. Add `OPENAI_API_KEY=…` to `fennas.env`; Fennas
does not start while the variable is unset.

```yaml
providers:
  openai: { format: openai, baseUrl: "https://api.openai.com/v1", apiKey: "${env:OPENAI_API_KEY}", region: us }

models:
  gpt:
    provider: openai
    upstream: gpt-6.1-sol        # no price: it comes from the bundled catalog

tenants:
  my-app:
    models: [gpt]
    dataClass: internal
    userHeader: X-Fennas-User

policies:
  default:
    guards:
      - { type: request-size, maxBytes: 1048576 }
      - type: data-class
        regions: { public: [us], internal: [us], confidential: [local] }
```

- **The base URL** of an `openai` provider ends in `/v1`. Fennas adds
  `/chat/completions` to it.
- **The region** is your own name for where the provider is. The data-class
  guard must list it for the tenant's class, or the call is refused with `403`
  `policy_denied`. Here `confidential` still goes only to `local`, so a call
  that asks for that class is refused.
- **The application** asks for `model="gpt"`.

For Anthropic, the base URL has no `/v1`:

```yaml
providers:
  anthropic: { format: anthropic, baseUrl: https://api.anthropic.com, apiKey: "${env:ANTHROPIC_API_KEY}", region: us }

models:
  claude-sonnet: { provider: anthropic, upstream: claude-sonnet-4-5 }
```

Its models are served on `/anthropic/v1/messages`, so point the Anthropic SDK
at `http://localhost:8080/anthropic`. On `/v1/chat/completions` they get `400`
`wrong_endpoint`.
