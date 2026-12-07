# ADR 0037: Edit the rest of the config from the console, one small action at a time

Date: 2026-12-07 · Status: Accepted, amends [ADR 0029](0029-config-in-the-console.md)

## Context

ADR 0029 gave the console four edits: a guard's mode, a tenant's budget,
create a key and revoke a key. Everything else is still made in the file. On
2026-11-26 the owner decided the console should edit everything that is safe
to edit, each as its own small action with a YAML diff, and named what it
must never edit: provider API keys, the `audit` section, ports and the admin
token.

Five facts about the code shape the decision:

- **A write already takes any change.** An edit is a named operation on the
  config document. `Gateway.edit` applies it, writes the document in a fixed
  layout, validates the result with the reload's own code, replaces the file
  atomically and swaps the running config, all under the reload's lock.
  Nothing in that path is specific to the four edits.
- **The "lines that change" are made in the browser today.** The console
  builds them by hand for each edit. They are not the file's text, and with
  thirty edits they would be a second copy of the layout in another language.
- **The validation has only one voice.** The reader refuses a config where a
  stricter data class would drop a redaction or gain a feature, and names the
  line and the class to add. An edit hears that only after it is sent.
- **A provider entry pairs a URL with a secret.** The secret is looked up by
  name in the server's whole environment, and sent to the URL as a bearer
  token. Whoever can write that pair can send any variable the server has,
  the audit signing key and the admin token among them, to any host.
- **The admin API hides three things:** key hashes, detector patterns and
  detector terms.

## Decision

### Every edit can be tried first

- **Every edit route takes `?dryRun=true`.** It does everything a write does
  up to the write: checks `If-Match`, changes the document, validates it as
  a reload does. Then it answers and writes nothing. Create a key is the one
  exception; see below.
- **Every edit answers with a diff.** The answer gains `diff`: a unified diff
  of the config as text, before and after, in the layout Fennas writes. On a
  dry run it is what would change. On a write it is what changed. With
  nothing to change it is empty.
- **The diff is made by the server,** from the same bytes the write would
  put on disk. The console only draws it.
- **It is a diff of the layout Fennas writes, not of a hand-written file.**
  Before the first managed write, "before" is the hand-written file as
  Fennas would write it, so the diff still shows only the change. The
  console's first-write warning stays.
- **Key hashes, detector patterns and detector terms are hidden in the
  diff,** as they are in `GET /admin/v1/config`. The word `(hidden)` stands
  in their place.
- **On a dry run, `version` is the version the write would produce.** The
  write that follows returns the same one.
- **A dry run works with edits off.** It writes nothing, so it needs no
  permission to write. A read-only install gets the same forms; the last
  step shows the diff to make by hand, and Reload. Writes still answer
  `409` `edits_off`.
- **A dry run is never a `GET`.** It is the edit's own method with a flag.
  The viewer token of ADR 0026, which may only `GET`, will not reach it.
- **Create a key has no dry run.** The key does not exist until it is made.
  Its answer carries the diff, shown with the key.

### The console asks with the server's diff

- **Every edit shows the diff before it writes,** and writes only when the
  operator confirms. An edit with a form has a Review step; one without
  shows the diff as the dialog opens.
- **What the reader refuses is shown at the review step,** in its own words,
  before anything is written.
- **Each row's actions are in one menu,** styled like the rest of the console,
  with its keyboard handling built and tested.
- **The questions are still the console's** (ADR 0029). The API does what an
  administrator with the token tells it.

### The actions

One route each. Each is one operation with a name, as in ADR 0029.

| What | Route |
|---|---|
| **Tenants** | |
| Add a tenant | `POST /admin/v1/tenants` |
| Remove a tenant | `DELETE /admin/v1/tenants/{tenant}` |
| Choose its models | `PUT /admin/v1/tenants/{tenant}/models` |
| Choose its policy | `PUT /admin/v1/tenants/{tenant}/policy` |
| Set its data class | `PUT /admin/v1/tenants/{tenant}/data-class` |
| Set its rate limits | `PUT /admin/v1/tenants/{tenant}/limits` |
| Remove its budget | `DELETE /admin/v1/tenants/{tenant}/budget` |
| Show it its costs | `PUT /admin/v1/tenants/{tenant}/show-costs` |
| Name its user header | `PUT /admin/v1/tenants/{tenant}/user-header` |
| **Policies** | |
| Add a policy, empty or copied | `POST /admin/v1/policies` |
| Remove a policy | `DELETE /admin/v1/policies/{policy}` |
| Add a guard | `POST /admin/v1/policies/{policy}/guards` |
| Change a guard's settings | `PUT /admin/v1/policies/{policy}/guards/{index}` |
| Remove a guard | `DELETE /admin/v1/policies/{policy}/guards/{index}` |
| Allow a feature for data classes | `PUT /admin/v1/policies/{policy}/features/{feature}` |
| Redact what a detector finds | `PUT /admin/v1/policies/{policy}/redact/{detector}` |
| Refuse what a detector finds | `PUT /admin/v1/policies/{policy}/refuse/{detector}` |
| **Models** | |
| Add a model | `POST /admin/v1/models` |
| Remove a model | `DELETE /admin/v1/models/{model}` |
| Change its upstream name | `PUT /admin/v1/models/{model}/upstream` |
| Set its output limits | `PUT /admin/v1/models/{model}/output-tokens` |
| Set its fallbacks | `PUT /admin/v1/models/{model}/fallback` |
| Set its price | `PUT /admin/v1/models/{model}/price` |
| Cap its web searches | `PUT /admin/v1/models/{model}/web-searches` |
| **Providers** | |
| Cap its calls in flight | `PUT /admin/v1/providers/{provider}/concurrent` |
| Set its timeout | `PUT /admin/v1/providers/{provider}/timeout` |

- **Rotating a key is not a route.** The console creates a key, shows it,
  and offers to revoke the old one on the same screen.
- **Every route follows ADR 0029's rules:** `If-Match`, `428`, `412`, `409`
  `edits_off`, validation by the reload's code, one log line, a kept
  version. They all answer `200` with the same body as the four.
- **Two new answers.** `409` `already_exists` for a name that is taken.
  `409` `in_use` for removing something another entry still names: a tenant
  with keys, a policy a tenant uses, a model a tenant lists or another model
  falls back to. The message says who.
- **The reader stays the only judge.** An action checks that its target
  exists, that a new name is free and that what it removes is not in use.
  Every other rule is the reader's and comes back as `422` in its words.

### What the admin API never edits

- **The `audit` section,** ports, addresses, the admin token and the edits
  switch. Unchanged from ADR 0029.
- **A provider's URL, its key reference, and the list of providers.** No
  route takes a URL, a host, a file path or the name of a variable. A
  provider's cap and timeout are the only provider settings the API
  changes. Adding a provider, or pointing one somewhere else, is done in
  the file by someone who can already read the server's environment.
- **A key's hash.** The API makes keys; it never accepts one.

### What stays in the file for now

Safe enough to edit, but not in this round:

- **Detectors.** The API cannot show a pattern or a term, so it would write
  what it cannot show.
- **The list of data classes, and the currency.** Each changes the meaning
  of many lines at once. One small action cannot keep the file valid.
- **A provider's region, format, extra fields and catalog.** The region is
  the fact the data-class guard trusts.
- **A price's long-context tiers,** the order of guards, and a guard's
  type.

### What the console asks in words

A change that widens what can happen, stops a tenant, or can't be undone
asks first, as in ADR 0029:

- **Widens:** removing a guard, a larger `maxBytes`, a region added for a
  class, a tool no longer refused, a feature allowed for another class, a
  detector dropped for a class, a looser data class or another policy for a
  tenant, a model added to a tenant, a budget or limit removed or raised, a
  lower price or `free`, a fallback added.
- **Stops:** a tenant with no models, a class with no regions.
- **Can't be undone from the console:** removing a tenant, a policy or a
  model. The version before is in `config-history/`.
- **A new guard is proposed in `monitor`** (ADR 0022).

## Alternatives considered

- **Keep building the changed lines in the browser.** No new parameter.
  Thirty hand-made diffs in TypeScript would drift from the layout the
  server writes, and a diff that is wrong about a security config is worse
  than none.
- **Send the file's text, before and after, and diff it in the browser.**
  The server stays simpler. The browser would need a diff routine and would
  receive the whole file, hashes and terms included, on every edit.
- **A structural diff: paths and values.** Easier to draw. The owner asked
  for the YAML, and a path list hides where in the file a line lands.
- **A separate preview route for each edit.** Two routes to document, test
  and keep in step for every action.
- **One preview route that takes any change.** This is the generic endpoint
  ADR 0029 turned down, and it would have to be a small language.
- **A YAML parser that keeps comments.** The engine under the YAML library
  can carry comments on its node tree, but the library above it does not
  ([FasterXML/jackson-dataformats-text#491](https://github.com/FasterXML/jackson-dataformats-text/issues/491),
  open). Each edit would then be written a second time against that tree,
  and the layout would still not be the owner's. ADR 0029's answer stands.
- **Let the API add a provider, with a list of allowed hosts and variables
  set in the environment.** It is the safe way to do it. It is a new
  setting and its own decision, and it is not needed to make the console
  useful for day-to-day work.
- **Let the API add a provider with no key.** No secret can leak. The
  gateway could still be pointed at any address it can reach, and a
  keyless provider is useful only for a local model.
- **Enforce the console's questions in the API** with a confirm flag. ADR
  0029 turned it down: a script just sends the flag.
- **A route to restore an earlier version.** The history folder holds what
  it needs. It is a whole-file change with its own questions, such as which
  version and what the diff is against. It is left for its own decision.
- **Record each change in the audit trail.** Still waits for a new record
  type (ADR 0029).

## Consequences

- **The admin token can now change almost every rule.** It can widen a
  policy, move a tenant, and add a tenant with a key and no budget. It could
  already mint a key in 0.1.0. It still cannot make Fennas call a host
  that is not in the file, read a secret, or touch the audit trail's
  settings.
- **The evidence of a change is unchanged:** one log line with the versions
  and each operation's name and place, both versions in `config-history/`,
  and the config version on every audit record. There is still no author,
  and nothing in the signed audit trail. That waits for sign-in identities
  and a new record type (ADR 0029).
- **The admin API grows from four edit routes to thirty,** all in the
  OpenAPI contract, each with a dry run.
- **It ships in two releases.** 0.2.0 has the diff on every edit, the
  tenant actions and the policy actions. The model actions and the two
  provider settings follow in 0.2.1.
- **A read-only install gets the forms too.** They end in a diff to copy
  instead of a write.
- **The console's forms load when first opened,** not with the first page,
  so the first load stays under its limit.
- **Roles get easier, not harder.** Routes are grouped by what they change
  (tenants, policies, models, providers, keys), each operation has a name,
  and nothing that changes the config is a `GET`.
- **The diff's line numbers are those of the file Fennas writes.** For a
  file not yet rewritten they are not the hand-written file's.
- **Three small fixes ride along.** "Nothing changed" is decided by the
  written text, so sending `50` where the file says `50` no longer counts as
  a change. The hand-written file is saved through a temporary file. A
  model's and a tenant's view gain the fields the forms need.
