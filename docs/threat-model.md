# Threat model

What Fennas protects, from whom, and what it does not protect against. It
collects what the [security policy](../SECURITY.md) and the decision records
already say. To report a problem, use the policy.

## What it protects

- **What leaves for a provider.** Only requests that passed review, the
  tenant's policy and its data-class rules. Guards fail closed
  ([ADR 0008](adr/0008-harden-the-request-path.md)).
- **Spend.** The most a call can cost is reserved before the provider is
  called, counting every answer a request asks for, and spending is rebuilt
  from the audit trail after a restart
  ([ADR 0006](adr/0006-budget-reservations.md)).
- **The record of what happened.** An audit trail that shows when a sealed
  record has been changed, removed, reordered or inserted
  ([ADR 0007](adr/0007-audit-trail.md)).
- **Secrets and content.** Tenant keys are stored as hashes and shown once.
  Prompts, answers and users are stored in the audit trail only as keyed
  hashes. Metrics and traces never carry prompts or answers
  ([operating Fennas](operations.md)).
- **The admin surface.** One token, never sent by the browser on its own
  ([ADR 0026](adr/0026-console-sign-in.md)).

## From whom

| Who | What Fennas does |
|---|---|
| **A tenant that tries to get more than its policy gives it.** It adds fields, tools or betas, asks for several answers, or sends data to a place it may not go. | Refuses fields, tools and content it has not reviewed. Diagnostics name known protocol fields but omit arbitrary request values, dynamic field paths and reader exception text; the audit and monitored-guard logs receive those safe messages. Requires a data-class guard in the policy of every tenant that has a data class. Does not load a config where asking for a stricter data class would drop a redaction or refusal, or unlock a feature. Counts every answer a request asks for when it reserves budget. Policies can allow a reviewed feature for named data classes only ([ADR 0008](adr/0008-harden-the-request-path.md)). Checks every string of a request for the policy's detectors, so a refused value cannot be hidden in a field such as a tool name or a provider's extra field ([ADR 0036](adr/0036-check-every-string-in-a-request.md)). |
| **A provider that answers badly.** It sends a huge body, a slow body or an odd content type. | Cuts a body off at `fennas.max-response-size`, puts a deadline on the whole response, accepts only JSON objects, rebuilds errors in the endpoint's format and sets the response headers itself ([ADR 0008](adr/0008-harden-the-request-path.md)). |
| **A web page in an operator's browser.** | The admin API needs `Authorization: Bearer`. A page cannot attach it to a cross-site request without a preflight, and Fennas answers none. The console keeps the token in the tab's `sessionStorage`, with no cookie, so there is no session to forge ([ADR 0026](adr/0026-console-sign-in.md)). |
| **Script that gets into the console.** | A Content-Security-Policy that allows only the console's own files, no inline script or style, values from the API rendered as text, and a short dependency list ([ADR 0025](adr/0025-console-as-a-static-app.md), [ADR 0026](adr/0026-console-sign-in.md)). |
| **Someone on the network.** | The gateway, admin and metrics ports bind to `127.0.0.1` unless you say otherwise. Admin routes and the console answer only on the admin port, and gateway routes only off it, on the decoded and normalized path ([operating Fennas](operations.md)). |
| **Another user on the same machine.** | On Linux and macOS the audit directory is `0700` and its files `0600` ([ADR 0008](adr/0008-harden-the-request-path.md)). |
| **Someone editing the audit trail.** | `audit verify` fails and names the batch that no longer matches. Verifiers need only the public key ([ADR 0007](adr/0007-audit-trail.md)). |
| **A package that is not ours.** | The PyPI and npm packages are published without a stored token and show where they were built. The server jar and the image have signed build records ([the security policy](../SECURITY.md)). |

## What it does not protect against

- **Anyone who holds the audit signing key.** They can rewrite history. Keep
  the key in a secret store.
- **Truncation, from the file alone.** Removing the last batches leaves a trail
  that verifies. A copy of an earlier batch root, kept elsewhere, shows it
  ([ADR 0007](adr/0007-audit-trail.md)).
- **Records after a file's last seal.** `audit verify` reports them as a
  warning, not a failure, and cannot tell what a crash left from records
  added or removed later. The usage report and the budget count at startup
  read the trail without verifying it, so run `audit verify` before relying
  on either.
- **Guessing, if the HMAC key leaks.** Hashed prompts and users resist guessing
  only while the HMAC key stays secret.
- **Lost records in `async` audit mode.** A crash can lose the last records.
  `sync` mode, which `fennas init` writes, requires a durable intent before
  calling the provider. An outcome write can still fail after a provider has
  answered; see [audit modes](operations.md).
- **Anyone who holds the admin token.** They are the same person to Fennas.
  With edits on, they can change the config. The admin token also authorizes
  signed settlement corrections; disabling config-file edits does not turn
  it into a read-only token. A correction proves what the gateway signed,
  not which individual operator submitted it. There is no read-only admin
  role ([ADR 0026](adr/0026-console-sign-in.md)); tenant receipt keys permit
  lookup only and cannot change a charge.
- **Plain HTTP.** Fennas has no TLS on its own ports. Put a TLS-terminating
  proxy in front of it for clients on other machines. The console checks audit
  proofs in the browser only on `localhost` or HTTPS, because that is where
  browsers offer WebCrypto.
- **The metrics port, if you expose it.** Port 9090 listens on loopback
  unless `FENNAS_METRICS_ADDRESS` says otherwise, and the image sets it to
  `0.0.0.0`. Its metrics name your tenants and models and show their spend,
  with no authentication.
- **An application that embeds the starter and listens on every interface.**
  Then tenant keys are the only gate ([the starter](spring-boot-starter.md)).
- **Personal data that patterns cannot find.** Detection is by pattern and
  checksum, so a value written in words, a password, or a key with no fixed
  start gets through. The `secret` detector finds the keys of about 250
  services and a few more, not passwords ([what works today](features.md),
  [secret detection](secret-detection.md)).
- **Personal data Fennas does not read.** Redaction and refusal check every
  eligible string in a request, but they do not read numbers, a value split
  across messages, thinking blocks, content behind a URL or a provider
  file ID, or the protocol's own values such as `model`, `role` and IDs.
  Consecutive text parts of one message are read as one text. A detected
  value in a field Fennas cannot rewrite refuses the request rather than
  leaving ([ADR 0012](adr/0012-redact-personal-data.md),
  [ADR 0036](adr/0036-check-every-string-in-a-request.md)).
- **Values OCR misses and native parser failures.** The bundled image OCR
  reader is an [experimental opt-in](deploy.md#experimental-image-ocr-beta)
  restricted to trusted inputs. When the reader is off or unavailable,
  attachments that require inspection are refused. `unread-attachments`
  expressly bypasses inspection for allowed classes; a policy with no active
  detectors also leaves attachments unread. When enabled, the bundled reader
  inspects images where required and refuses PDFs before parsing them. OCR can
  miss sensitive values, and an unchanged image can retain metadata and later
  frames. The OCR engine runs inside the gateway process without a crash or
  memory-isolation boundary; it is not supported for untrusted input. A request
  timeout does not stop an active native read; the worker remains occupied
  until it returns. Remote URLs and provider file IDs are never fetched for
  inspection. See [the attachment limitations](adr/0038-read-images-and-pdfs.md).
- **The cost of a call without usage, for a tenant without a budget.** There
  is no reservation to charge, so a stream the client left, a call that timed
  out and a successful answer without usage are recorded with a cost of zero.
- **What a provider does with data it was allowed to receive.** The data-class
  guard checks which provider gets a request, not where that provider sends it
  next. That is why Fennas refuses the fields and tools that ask a provider
  to fetch, search or call elsewhere unless a policy allows them
  ([ADR 0008](adr/0008-harden-the-request-path.md)).
- **A cluster.** Fennas is one node. Limits, budgets and live data live in
  its memory ([design](DESIGN.md#7-storage)).
