# Secret detection

What the `secret` detector finds, what it does not, and how often it takes
ordinary text for a key. The decision is
[ADR 0039](adr/0039-take-secret-patterns-from-a-maintained-rule-set.md).

## What it finds

The detector runs two sets of patterns and reports a value that both find once.

- **Rules from [Betterleaks](https://github.com/betterleaks/betterleaks),**
  `secret-rules.tsv` in `fennas-core`: the keys of about 250 services, such as
  GitHub, GitLab, Stripe, Slack, Anthropic, Hugging Face, npm and AWS. A script
  generates the file ([scripts](../scripts/README.md)), and a weekly pull
  request refreshes it, which a maintainer reviews line by line. Line 1 of the
  file names the Betterleaks commit.
- **Fennas's own patterns,** the ones of 0.1.0, which also cover `fen_` keys,
  private keys and the broad `sk-` pattern that have no rule in Betterleaks.

A generated rule runs only on a text that holds one of its keywords. It keeps a
value only above the rule's minimum entropy and drops the values the rule lists
as exceptions, such as AWS's documentation key ending in `EXAMPLE`. Rules that
need a file path, a validator, Betterleaks' tokenizer or a start shorter than
three characters are left out, and so is a rule that reads too many characters
on hostile text.

## What it does not find

- **Passwords,** and any key with no fixed start, such as a bare 40-character
  secret next to the word `password`. Most of what a labelled set such as
  CredData holds is of this kind.
- **A key of a service Betterleaks does not know,** until it does.
- **A private key cut off before its end.**

A value that is not found is sent on. Add a detector of your own for the keys
that matter to you ([configuration](configuration.md)).

## How often it refuses ordinary text

A false match refuses a request, so the first number to watch is how often
ordinary text is taken for a key. `scripts/MeasureSecrets.java` runs the real
detector over a set of texts that must not be refused, with
`new Redactor(Set.of(Detector.SECRET), Set.of()).check(text)`:

- **5,000 generated prompts,** from a fixed seed: a sentence around one value,
  in 20 families in turn. The values are git SHAs, SHA-256 and SHA-512 digests,
  UUIDs v4 and v7, base64 and base64url of 16 to 1,024 random bytes, `sha256:`
  image digests, npm `sha512-` integrity strings, Go `h1:` sums, the IDs that
  providers return (`msg_01…`, `chatcmpl-…`, `toolu_01…`, `call_…`, `file-…`,
  `cus_…`, `pi_…`, `cs_test_…`), long `UPPER_SNAKE` constants and key-like
  words such as `sk-learn`, `pk_id` and `KEY_ID`.
- **Every file under `docs/` and `*/src/main/` of this repository,** except the
  rule file: the text of Fennas's own docs and code.

"Before" is the detector with the patterns of 0.1.0 only. "After" is the
detector with the generated rules.

| Set | Texts | Refused before | Refused after | Notes |
|---|---|---|---|---|
| Must not refuse: generated prompts | 5,000 | 0 | 0 | |
| Must not refuse: Fennas docs and code at `75f7b95` | 236 | 2 | 2 | The same two files before and after; see below |
| Documentation examples | 6 | 4 | 5 | |

The two files are `docs/api/admin-openapi.json` and
`ConfigEditController.java`. Each holds an example
key that starts with `fen_EXAMPLEK`, which a pattern of Fennas's own, not a
generated rule, takes for a key. The generated rules add no false match to
this set.

The documentation examples are keys that vendors publish to show a format:
AWS's `AKIAIOSFODNN7EXAMPLE` and `ASIAIOSFODNN7EXAMPLE` and its example secret
key, Google's `AIzaSyDaGmWK…`, GitHub's `ghp_16C7e42F…` and Stripe's
`sk_test_4eC39Hq…`. They are kept apart from the must-not-refuse rows, because
to a detector an example key is a key. The generated rules add Stripe's
example. Neither set finds the AWS example secret key. The generated AWS rule
drops values ending in `EXAMPLE` on purpose, and the patterns of 0.1.0 find
the two AWS example access keys.

A rule that misfires in this set is left out of the generator, with its reason.
The set found no such rule.

## CredData

[Samsung CredData](https://github.com/Samsung/CredData) is a labelled set of
about 68,000 lines from public repositories, marked as a credential or not. Its
files keep the licences of their projects, so the numbers are published and the
data is not.

Not measured yet. `MeasureSecrets.java` reads CredData's `meta/*.csv` and, for
each row labelled `T` or `F`, asks the detector about lines `LineStart` to
`LineEnd` of its file. It prints true and false positives, misses, precision,
recall and F1, overall and for each `Category`. The data takes CredData's
`download_data.py`, which fetches 337 repositories at pinned commits. It is
written for Linux. On a Windows machine it failed on file names that are too
long, and with long paths switched on it fetched 29 repositories in 12 minutes,
so the download was stopped. It needs a Linux machine and some hours.

| CredData at `79d882f`, labelled lines | Positives | Found before | Found after | False positives before | False positives after | Precision after | Recall after | F1 after |
|---|---|---|---|---|---|---|---|---|
| All | | | | | | | | |

CredData is mostly passwords and keys without a fixed start, which ADR 0039
does not try to find, so recall is low by design. The numbers to watch are
precision and the must-not-refuse rows.

## Running it

```bash
java -cp fennas-core/target/fennas-core-<version>.jar scripts/MeasureSecrets.java ordinary . credData <path-to-CredData> > measure.md
```

Run it once with the jar built before the generated rules and once with the jar
after, and compare. The first 50 values refused in each set are printed cut to
12 characters, with the family or the file they came from.
