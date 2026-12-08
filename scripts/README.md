# Scripts

Scripts for maintainers. None is part of the build, and none is needed to run
or contribute to Fennas.

## update-prices.py

Turns the [models.dev](https://models.dev) price data into Fennas's price
catalog, `prices.tsv` in `fennas-core`
([ADR 0009](../docs/adr/0009-price-catalog.md)).

CI runs it every Monday, and on request, in the
[prices workflow](../.github/workflows/prices.yml). When a price has changed,
the workflow opens a pull request and runs CI on it. A maintainer reviews every
changed line before merging, because these prices size every reservation and
settle every budget.

To run it by hand, with the data from `https://models.dev/api.json` and the
commit of models.dev that it came from:

```bash
python3 -I scripts/update-prices.py api.json <commit> prices.tsv
```

## record-shapes.py

Relays a client's API calls to the provider and records their shape, never
their content: field names, value types, header names and beta headers. A
maintainer runs it to review a new client, or a new version of one, against
the request review ([ADR 0020](../docs/adr/0020-agent-clients-and-skills.md)).
Nothing runs it automatically.

```bash
python3 scripts/record-shapes.py https://api.anthropic.com recording.json 8099
```

Then point the client at `http://127.0.0.1:8099` instead of the provider. The
script's second form turns a recording into a fixture of requests for the
tests to replay:

```bash
python3 scripts/record-shapes.py fixture recording.json fixture.json
```

## update-secret-rules.py and CheckSecretRules.java

Turn the rule file of [Betterleaks](https://github.com/betterleaks/betterleaks)
into the secret rules of the `secret` detector, `secret-rules.tsv` in
`fennas-core` ([ADR 0039](../docs/adr/0039-take-secret-patterns-from-a-maintained-rule-set.md)).
The script keeps the rules it can translate to Java and that start with a
fixed text, and leaves out the others with the reason. It then runs
`CheckSecretRules.java`, which compiles each pattern and counts the characters
it reads on hostile text, and leaves out any rule that reads too many. The
counts do not depend on the machine, so the same input gives the same file.
Line 1 of the file names the commit and the date. It needs Python 3.11 and
Java 21.

CI runs it every Monday, and on request, in the
[secret-rules workflow](../.github/workflows/secret-rules.yml). It stops if the
licence of Betterleaks is no longer the MIT License, and when a rule has
changed it opens a pull request with a report of what was left out. A
maintainer reviews every changed line before merging, because the secret
detector refuses what these rules find.

To run it by hand, with `config/betterleaks.toml` and the commit of
Betterleaks that it came from:

```bash
python3 -I scripts/update-secret-rules.py betterleaks.toml <commit> secret-rules.tsv > report.md
```

## MeasureSecrets.java

Measures the `secret` detector, with the jar of `fennas-core` on the class
path. `ordinary` runs the detector over text that must not be taken for a
secret (5,000 generated prompts, and every file under `docs/` and
`*/src/main/` of the repository) and over the examples that vendors publish.
`credData` runs it over the labelled lines of
[Samsung CredData](https://github.com/Samsung/CredData). The method and the
numbers are in [secret detection](../docs/secret-detection.md).

```bash
java -cp fennas-core/target/fennas-core-<version>.jar scripts/MeasureSecrets.java ordinary . credData <path-to-CredData> > measure.md
```

CredData's files keep the licences of their projects, so download them with
CredData's own `download_data.py` outside this repository, and do not commit
them.
