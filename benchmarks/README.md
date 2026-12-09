# Provider and gateway benchmarks

This opt-in Python harness compares the same Chat Completions payload directly
with its provider, through Fennas with sync audit, and through Fennas with async
audit. It does not change the Java build or an existing Fennas deployment.
See [ADR 0014](../docs/adr/0014-measure-performance.md) and the
[first report](../docs/performance/2026-12-05/README.md).

## Requirements

- Python 3.11+, Docker Desktop, the Fennas 0.1.0 image, and Ollama.
- `llama3.1:8b` already installed in Ollama on port 11434.
- An OpenAI key with access to `gpt-4o-mini`, supplied through `OPENAI_API_KEY`.
- Free loopback ports 18080, 18081 and 18082. No admin or metrics port is published.

Run from the repository root. The provisioning helper targets Docker Desktop's
`host.docker.internal`; a Linux deployment needs appropriate host networking.
Do not point it at a live gateway's audit directory or credentials.

```text
python -m pip install -r benchmarks/requirements.txt
python -m pytest benchmarks/test_compare.py
python -m benchmarks.provision start
```

Start the fixed provider in a separate terminal and leave it running:

```text
python -m benchmarks.stub
```

Run each backend sequentially, with no competing inference workload. Use a new
output directory for each experiment; the driver refuses to overwrite raw data.

```text
python -m benchmarks.compare --backend local --output docs/performance/my-run/raw
python -m benchmarks.compare --backend stub --repeats 1000 --warmups 50 --output docs/performance/my-run/raw
python -m benchmarks.compare --backend openai --output docs/performance/my-run/raw
python -m benchmarks.environment --output docs/performance/my-run
python -m benchmarks.report docs/performance/my-run
python -m benchmarks.provision stop
```

Stop the stub with Ctrl+C. Cleanup removes only containers recorded by this run.
It retains the ignored `.benchmark-runtime/` directory, including the spend ledger,
generated credentials, audit data and container manifest. Protect that directory as
you would an environment file; never commit it. A subsequent experiment can reuse
the running containers and credentials with a new output directory. After cleanup,
provisioning refuses to overwrite the existing credentials: prepare a fresh checkout
and carry forward the ledger if continuing the same spending allowance.

Optionally rebuild the static figure after generating the report tables:

```text
python -m pip install -r benchmarks/requirements-plot.txt
python -m benchmarks.plot docs/performance/my-run
```

## Budget and privacy

The default OpenAI cap is **$0.25 across runs sharing the ledger**. This harness
supports only the pinned `gpt-4o-mini` pricing assumptions: input $0.15, cached
input $0.075, output $0.60 per million tokens. Verify the
[model prices](https://developers.openai.com/api/docs/models/gpt-4o-mini) before
reusing it. Model aliases and prices can change.

Before each paid call, it durably reserves the full 256-token output allowance
plus the UTF-8 request byte count and 128 extra input tokens, priced without a
cache discount. Byte length conservatively bounds text BPE tokens for these
fixed, text-only requests. Do not adapt this bound to images, tools, other models
or reasoning tokens without updating it. Failed calls keep their reservations;
there are no automatic retries. The ledger uses an exclusive lock and atomic
replacement, so a second process cannot silently reuse an old balance. Increasing
the CLI cap cannot raise an existing ledger's limit. After a crash, inspect the
ledger and process state before removing a stale lock. Do not delete or reset the
ledger during an approved spending allowance. Other applications' usage is outside
this harness's accounting. The gateway also has its own $0.25 tenant budget.

Records contain numeric usage and timing, a SHA-256 of output, allowlisted metadata
and fixed error codes. They do not contain keys, response text, request headers or
raw error messages. The synthetic prompts are saved in each `*-run.json`.
Usage-derived dollars are an estimate, not a billing invoice; every missing usage
record is disclosed and keeps its conservative reservation.

## Measurements

- Concurrency one, no retries, HTTP/1.1, connection pooling with 120-second keepalive.
- Short prompt: 12 repetitions per path each for streaming and nonstreaming.
  Longer repeated context: 6 per path, streaming. One warmup per path and workload.
- Three paths are interleaved within each block. A fixed random seed shuffles all
  six path permutations, balancing order within every six measured blocks.
- `ttft_ms`: request start to first nonempty text delta. Role-only and usage events
  do not count. Nonstreaming has no TTFT measurement.
- `total_ms`: request start through response EOF and stream cleanup. Streaming
  success requires `[DONE]`, usage and nonempty text. Errors remain in raw data
  and are excluded from successful-request latency percentiles.
- End-to-end tokens/s = reported output tokens / total seconds.
  Post-first tokens/s = reported output tokens / seconds after first text through
  completion. This is a client-observed approximation, affected by chunk sizes and
  finalization, not a measurement of individual token arrival or native decoding.
- p50/p95 use linear interpolation. Stub also includes p99 in JSON. Small live
  samples are exploratory; p95 is not a production service-level guarantee.
- Paired deltas compare each gateway call with the direct call in the same block.
  Seeded percentile bootstrap intervals are descriptive; autocorrelation and
  changing provider load and cache state limit statistical interpretation.

The fixed provider waits 10 ms before responding. Streaming emits four content
events with a requested 2 ms sleep after each. OS timer granularity means actual
waits vary. Its token counts are synthetic: do not use stub TPS as model speed.
With a Windows host client and provider and Linux Docker gateways, the difference
includes Docker Desktop transport and host-mounted audit I/O. It does not isolate
Java CPU time, audit fsync cost, or a bare loopback hop.

Repeated prompts intentionally measure a warm, cache-friendly workload. Raw
records include cached input tokens and finish reasons. Temperature zero does not
guarantee identical cloud outputs. Comparing different models' TPS does not compare
answer quality or equal units of work across tokenizers. Local API fees are zero;
hardware, electricity and operating costs are excluded.
