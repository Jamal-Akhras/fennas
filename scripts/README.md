# Scripts

Two Python scripts for maintainers. Neither is part of the build, and neither
is needed to run or contribute to Tollgate.

## update-prices.py

Turns the [models.dev](https://models.dev) price data into Tollgate's price
catalog, `prices.tsv` in `tollgate-core`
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
