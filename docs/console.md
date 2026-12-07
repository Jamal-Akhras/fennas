# The console

The console is a web app on the admin port. Start Fennas, open
`http://127.0.0.1:8081/console/` and paste the admin token from
`fennas.env`. It is part of the server jar and needs nothing else
([ADR 0025](adr/0025-console-as-a-static-app.md)).

![The Flow page: tenants, the rules of their policy and the providers](images/console.png)

- **Flow** draws every tenant, the rules of the selected tenant's policy and
  its providers. A line moves for anything that had calls in the last 15
  minutes, and faster while calls are passing: green for calls sent, amber
  for fallbacks, red for refusals. Calls, refusals, spend and latency stay at
  the bottom of the page, and a diagram too large for the window is dragged.
  The switch in the top bar shows the picture as it would be without
  Fennas. It is a preview and changes nothing.
- **Activity** lists the latest calls with each guard's verdict.
- **Metrics** covers the last 5, 15 or 60 minutes: calls, the share that
  failed or was refused, spend and latency, each against the period before;
  each provider's health; one chart of calls, spend, tokens or latency over
  time; why calls were stopped, by reason and by guard; the tenants and
  models behind the traffic; and how fast each budget is being spent. A call
  is counted once for each provider it was sent to, so one rescued by a
  fallback counts twice.
- Flow, Activity and Metrics are counted from the audit trail by one
  background reader, not from the request path, so they start empty after a
  restart and need `audit.mode` on
  ([ADR 0027](adr/0027-live-data-for-the-console.md)).
- **Usage** is the usage report, by tenant, model, key, user or day.
- **Audit** lists the sealed batches, newest first, and says for each whether
  it names the root of the batch before it. A row opens to the batch's
  signature, its Merkle tree and the proof of any record in it. The page
  hashes the record and walks the proof itself, step by step, and a button
  verifies the whole trail
  ([ADR 0028](adr/0028-audit-trail-through-the-admin-api.md)).
- **Config** shows the running config, with Reload. Detector terms and key
  hashes are never shown. With edits on it says: "The console can change this
  config. Each change shows its diff first. It rewrites fennas.yaml and keeps
  each version in config-history." With edits off it says: "Changes are made
  in fennas.yaml. Each control here shows the diff to make. Set
  FENNAS_ADMIN_EDITS=file to let the console write them."

![The Activity page: each call with its result, tokens, cost and duration](images/console-activity.png)

![The Metrics page: calls, failures, refusals, spend and latency, each provider's health, calls over time and why calls were stopped](images/console-metrics.png)

The console is dark by default. The menu under the address in the top bar
switches it to light or to the system's setting.

![The Flow page in the light theme](images/console-light.png)

**Signing in.** The token is kept in the tab's `sessionStorage` and sent by the
console's own code. There is no cookie, so another site's page can't make the
browser call the admin API for you. Closing the tab forgets the token
([ADR 0026](adr/0026-console-sign-in.md)).

**Proofs need HTTPS or localhost.** A browser lets a page hash only on
`localhost` or over HTTPS. Over plain HTTP from another machine, the Audit
page can't check a proof itself. It shows the server's result and says so.
Fennas doesn't serve TLS yet; put a TLS-terminating proxy in front of the
admin port, or use an SSH tunnel to `localhost`. TLS on the admin port is on
the [roadmap](DESIGN.md#13-roadmap).

**Edits.** With `FENNAS_ADMIN_EDITS=file`, which `fennas init` writes into
`fennas.env`, the console can change the following
([ADR 0029](adr/0029-config-in-the-console.md)):

- switch a guard between `enforce` and `monitor`
- set a tenant's budget, as a limit and a period
- create a key for a tenant, shown once
- revoke a key
- rotate a key: create a new key for the same tenant, shown once, then revoke
  the old one now or keep it
- add a tenant, with its models, data class and policy, or remove one that has
  no keys left
- set a tenant's models, policy, data class, rate limits, whether it sees
  costs, and its user header, or remove its budget
- change a guard's settings (the largest request, the regions for each data
  class, the tools allowed and refused), add a guard to a policy, in monitor or
  enforce, or remove one
- set which data classes a feature is allowed for, and which data classes a
  detector is redacted for or refused for
- add a policy, empty or copied from another, or remove one that no tenant uses

A tenant's changes are in the menu in its row on the Config page, under
Change. A tenant that still has keys can't be removed; revoke them first. A
policy's changes are in the menu in its row, under Change; each guard line has
its own Change and Remove buttons. A policy that a tenant uses can't be
removed; give the tenant another policy first.

When a change would break a rule the config reader enforces, Review shows the
reader's own sentence in the dialog and nothing is written. Dropping `card`'s
redaction for `confidential` while a tenant can ask for that class is the
example: the reader says the tenant could avoid the rule by asking for the
stricter class.

Each one asks the server for the change first, shows the diff it returns and
writes only when you confirm
([ADR 0037](adr/0037-edit-the-rest-of-the-config-from-the-console.md)). The
diff is of `fennas.yaml` as Fennas writes it, with key hashes and your own
detectors' patterns and words shown as `(hidden)`. A change that widens what
can happen says so in words, such as monitoring a data-class guard or revoking
a tenant's last key. Calls already running finish when a key is revoked. A
form ends in a Review step, so nothing is written before you have seen the
diff.

- **The first edit rewrites `fennas.yaml`** in a fixed layout, and its
  comments are lost. The file as you wrote it is kept beside it as
  `fennas.yaml.original`.
- **Every version that ran is kept** in `config-history/` next to the file,
  named by the config version, which is the version each audit record names.
  Nothing deletes them.
- **The file must be writable.** With edits on and a file or folder Fennas
  can't write, it stops at startup and says which path. Remove
  `FENNAS_ADMIN_EDITS` for a file that must stay read-only, such as one kept
  in Git. The console then opens the same dialogs, which end in the diff to
  make by hand, with Copy and Reload.
- **What stays in the file:** providers, models, your own detectors' patterns
  and words, data classes and the audit settings. No route takes a URL or the
  name of a secret, so the console can't point Fennas at a new host.
- **A budget's period:** changing it, or setting a first budget, makes the
  reload count the spend again from the audit trail. With the audit trail off,
  the count starts from zero.
- **The same edits are routes** in the [OpenAPI contract](api/admin-openapi.json),
  including `/admin/v1/tenants` for a tenant's settings and for adding and
  removing a tenant, and `/admin/v1/policies` for a policy's guards, features
  and rules and for adding and removing a policy. They need `If-Match` with
  the running config version, and answer `428` without it and `412` if the
  version or the file has moved.
  Adding a tenant with a name that is taken answers `409` `already_exists`, and
  removing a tenant that still has keys, or a policy that a tenant still uses,
  answers `409` `in_use`. Every answer
  has a `diff`. Guards count from 0, and in the config `fennas init` writes,
  guard 0 is the request-size guard:

  ```bash
  VERSION=$(curl -s -H "Authorization: Bearer $FENNAS_ADMIN_TOKEN" \
    http://127.0.0.1:8081/admin/v1/config | jq -r .version)
  curl -X PUT -H "Authorization: Bearer $FENNAS_ADMIN_TOKEN" \
    -H "If-Match: $VERSION" -H "Content-Type: application/json" \
    -d '{"mode":"monitor"}' \
    http://127.0.0.1:8081/admin/v1/policies/default/guards/0/mode
  ```

- **Try an edit first** by adding `?dryRun=true` to any of them except creating a
  key. It checks `If-Match` and validates the result as a reload would, then
  answers without writing. `diff` is what would change and `version` is the
  version the write would produce. It works with edits off. Creating a key has
  no dry run; its answer carries the diff.

  ```bash
  curl -X PUT -H "Authorization: Bearer $FENNAS_ADMIN_TOKEN"     -H "If-Match: $VERSION" -H "Content-Type: application/json"     -d '{"mode":"monitor"}'     "http://127.0.0.1:8081/admin/v1/policies/default/guards/0/mode?dryRun=true"     | jq -r .diff
  ```

**Turning it off.** `FENNAS_CONSOLE_ENABLED=false` removes the console and its
reader. The admin API stays. The console's files need no token, since they
hold no data, and it loads nothing from other hosts.
