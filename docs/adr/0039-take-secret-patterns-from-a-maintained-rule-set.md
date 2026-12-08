# ADR 0039: Take secret patterns from a maintained rule set

Date: 2026-12-08 · Status: Accepted, amends [ADR 0012](0012-redact-personal-data.md) and [ADR 0013](0013-custom-detectors.md)

## Context

The `secret` detector of [ADR 0012](0012-redact-personal-data.md) knows the
keys of eight services by their prefixes: OpenAI, Anthropic, GitHub, GitLab,
Slack, AWS, Google and Fennas itself, plus PEM private keys. A key from any
other service goes out as written. ADR 0012 says so: "a key with an unknown
prefix goes through". Policies use `secret` as a refuse detector, so a key
that is missed is a key that reaches the provider.

Writing more patterns by hand does not scale. Services add and change key
formats every month, and each pattern needs its own tests against real and
near-miss values. Open-source secret scanners already do this work:

- **gitleaks** (MIT) has 222 rules, but is "feature complete" and takes
  security patches only. Its last rule change was on 2025-11-20.
- **Betterleaks** (MIT) is its successor, by the same authors. Its rule file
  at `b23a4bc` (2026-12-07) has 504 rules, and rules are added every week.
- **TruffleHog** is AGPL-3.0 and its detectors are Go code.
- **Yelp detect-secrets** (Apache-2.0) has 27 plugins written as Python code,
  and its last release was in 2024.

Betterleaks is written for repositories, not prompts, and four things in it
do not fit a gateway:

- **Half of its rules are context rules.** They find a provider's name, an
  `=` and a value of a common shape, such as 32 hex digits after `adafruit`.
  The value itself has no format. Context rules are useful in a code review,
  where a person reads the finding; in a gateway, `secret` is a refuse
  detector, and a false match stops the request.
- **272 rules call the service** (`validate`) to check that a key is live.
  Fennas never tells a third party about a value it found.
- **Its regular expressions are Go's.** 498 of its 503 compile in
  `java.util.regex` as written, but compiling is not enough: `$`, `\s`,
  `\v`, POSIX classes, `[` and `&` inside a class, and a stray `{` mean
  different things in the two engines.
- **Its filters are expressions** in the expr-lang language: `entropy()`,
  `tokenRatio()`, `matchesAny()`, paths and more.

`fennas-core` depends on the JDK only ([ADR 0002](0002-module-boundaries.md)),
so it cannot run Go, a linear-time engine such as RE2/J, or expr-lang.

## Decision

### A generated rule file, reviewed like the price catalog

- **The rules are data in `fennas-core`:** `secret-rules.tsv`, next to the
  redaction code. Each row is a rule's id, its keywords, its minimum entropy
  and its pattern, already written for `java.util.regex`; a rule's
  exceptions follow it on their own rows. The first line is the version: the
  date and the Betterleaks commit it was made from.
- **A script makes the file** from Betterleaks' `config/betterleaks.toml` at
  one commit. It reads the file it is given and contacts nothing.
- **A weekly workflow** downloads the rule file and its licence at the
  current commit of Betterleaks' `main` branch, runs the script and opens a
  pull request when a rule changed, as the price catalog does
  ([ADR 0009](0009-price-catalog.md)). The pull request lists every rule the
  script left out and why. CI runs on it, and a maintainer reviews it before
  it is merged. New rules reach users when they upgrade.

### Which rules are kept

Only a rule whose **secret starts with fixed text of at least three
characters** is kept, such as `ghp_`, `xoxb-`, `sk-ant-api03-` or `AKIA`. The
fixed text is part of the key, so a match is a key of that service and not a
word that happens to follow its name. A rule is left out when:

- its secret has no fixed start (a context rule), or it is one of the
  `generic-` rules;
- it only matches together with another rule (`skipReport`), or it matches a
  file path;
- it has no keywords;
- its filter has a term the script cannot carry (below);
- its pattern does not translate exactly, does not compile in Java, matches
  empty text, or is slow (below).

`validate`, `analyze` and `revoke` are dropped from every rule. Fennas never
contacts a third party about a secret. A rule that needs a second value
(`components`) is kept without it: a key is refused on its own.

At `b23a4bc`, 253 of the 504 rules are kept, 244 of them marked high
confidence by Betterleaks. 177 are context rules, 49 only match with another
rule, 11 have a filter that cannot be carried, 6 match a file path, 4 are
generic, 3 are too slow and 1 has no pattern.

### How a pattern is translated

The script rewrites a Go pattern only where the meaning is the same in Java,
and drops the rule otherwise:

- `(?d)` is put in front, so `.` and `^` treat only `\n` as a line break, as
  in Go.
- `$` becomes `\z`, `\s` becomes `[\t\n\f\r ]` and `\v` becomes `\x0B`.
- POSIX classes such as `[[:alnum:]]` become `\p{Alnum}`; `[` and `&` inside
  a class, and a `{` or `}` that is not a repetition, are escaped.
- Named groups become plain groups. The group that holds the secret is the
  one Betterleaks uses: the first group that matched something, or the whole
  match.
- Any other flag, escape or construct drops the rule.

### Filters

- **Minimum entropy:** `entropy(secret) < N` or `<= N` becomes the rule's
  minimum. Entropy is Shannon's, over the UTF-8 bytes of the secret, as in
  Betterleaks.
- **Values that are not keys:** `matchesAny(secret, [...])`, such as AWS's
  `.+EXAMPLE$`, becomes the rule's exceptions.
- **File paths** are left out, since a request has none.
- **Token ratio** (`tokenRatio`) needs Betterleaks' tokenizer, so the filter
  is not carried. The 19 rules that had it are kept without it and listed in
  every pull request. A rule among them that misfires in the measurement
  below is dropped.
- **Any other term** drops the rule.

### How the rules run

- **A keyword gate:** a rule runs on a text only when one of its keywords
  appears in the text in lower case. This is how Betterleaks runs them, and
  it keeps the cost of 253 patterns close to that of a few.
- **The scan budget applies.** The generated rules check
  `fennas.max-scan-time` like the patterns in the config
  ([ADR 0013](0013-custom-detectors.md)): before each rule and every 1,024
  characters a rule reads. A request that runs out is refused with
  `redaction_timeout`, as today.
- **Slow rules are left out before they ship.** The script runs each
  pattern against hostile text of 100,000 characters, built from its own
  fixed start and from shapes like `aaaa…` and random base64, and counts how
  often the pattern reads a character. A pattern that reads more than 60
  times per character of text on any of them is left out and listed. Counting
  reads, not time, gives the same file on every machine. The tests in core
  run every kept rule against the same shapes.

### Still one detector

- **The name stays `secret`.** Policies, the placeholder `[SECRET_1]`, the
  refusal's message, the audit counts and the config version do not change.
- **Today's patterns stay.** They run next to the generated rules, and a
  value both find is reported once. A test shows, family by family, whether
  the generated rules find every value the hand-written patterns find. A
  hand-written pattern is removed only once that test passes for its family,
  in a change of its own. Fennas's own `fen_` keys, cut-off private keys and
  the broad `sk-` pattern have no Betterleaks equivalent and stay.

### Measured, with the method published

- **Recall and false positives on Samsung CredData,** before and after, by
  category. CredData's files keep their source projects' licences, so the
  scores are published and the data is not.
- **A set of ordinary prompts that must not be refused:** hashes, UUIDs,
  base64, IDs that providers return (`msg_…`, `chatcmpl-…`, `cus_…`), long
  constant names, and the text of Fennas's own docs and code. The set is
  generated by a script and published with its numbers. A rule stays only if
  the false-refusal rate measured on this set is acceptable; the set, the
  method and the rate are published.
- The script lives in `scripts/`, outside the product, and the numbers and
  the method go in the docs.

## Alternatives considered

- **gitleaks.** The same format and authors, but frozen, and six of its
  rules run for seconds on 20,000 characters in Java. Betterleaks has its
  rules and more, and 0 of its 503 patterns were slow in the same test.
- **TruffleHog.** About 900 detectors, but AGPL-3.0 and written as Go code,
  with live verification on by default. It cannot be shipped in an
  Apache-2.0 jar or read as data.
- **detect-secrets.** Apache-2.0, but its 27 patterns live in Python code and
  the project releases rarely. Its two entropy plugins are what the next
  point rules out.
- **Writing more patterns by hand.** Precise, but it means following the key
  formats of hundreds of services, each with tests, for ever. Betterleaks
  already does this, with test values next to its rules.
- **An entropy-only rule,** refusing any long string that looks random. It
  would find keys with unknown prefixes, but also every hash, UUID, base64
  image and request ID in a prompt. `secret` refuses, so each of those would
  stop a request.
- **Keeping the context rules.** They find keys whose value has no format,
  such as Datadog's or Twilio's, but a provider's name next to an ID is common
  in pasted logs and configs. They could come back as a separate, redacting
  detector once measured.
- **Running Betterleaks' patterns with RE2/J.** No pattern could backtrack,
  but it is a dependency, so it cannot go in core, and the keyword gate is
  needed anyway: all of gitleaks' patterns over 100,000 characters took 15 s
  in RE2/J.
- **Fetching the rules at startup.** Current, but a change in a third party's
  repository would change what Fennas refuses with nobody reviewing it, and
  startup would need the network.
- **Microsoft security-utilities as a second source** (MIT, 88 patterns). It
  adds Azure keys that Betterleaks finds only by context. One source is
  enough to start; Azure keys from Microsoft's patterns are a later change.

## Consequences

- **Fennas refuses the keys of about 250 services** instead of eight, with
  no change to configs, policies or the audit trail.
- **Each upgrade can change what `secret` finds.** The pull request shows
  every rule added, changed or left out, and the changelog says so.
- **A large request costs a little more to scan.** The keyword gate runs on
  every text; a pattern runs only where its keyword appears. A request near
  `fennas.max-scan-time` may now reach it, and the `secret` detector can now
  be the one named in a `redaction_timeout`.
- **False refusals are possible** where a rule's fixed start and shape occur
  in ordinary text. The measurement says how often, and a rule that misfires
  is left out by the script with its reason.
- **`NOTICE` carries Betterleaks' MIT licence,** and the release grows by the
  rule file, about 35 KB.

### The limits that remain

- **Keys without a fixed start** are not found: those of Datadog, Twilio,
  Azure storage, Heroku's older keys and many others, and every password.
- **Betterleaks' token-ratio filter is not applied,** so 19 rules may match
  values that Betterleaks would discard as word-like.
- **Betterleaks' global filter is not applied.** It discards placeholders
  such as `${VAR}`, which no kept rule's fixed start can match.
- **Case-insensitive rules** fold ASCII letters only, where Go also folds a
  few others, such as the Kelvin sign. No key contains them.
- **A rule left out for slowness** is listed in the pull request; its keys
  go through until it is fixed upstream.
