# Fennas 0.1.0 performance baseline, 5 December 2026

On this Windows Docker Desktop machine, the fixed-provider experiment measured
**2.42–2.55 ms of median added latency with async audit** and **3.54–3.79 ms
with sync audit**, depending on streaming mode. These are paired deployment
differences, including Docker transport and host-mounted audit storage.

The real-provider short streaming workload delivered about **96 output
tokens/s directly from GPT-4o-mini** and **152 tokens/s from local Llama 3.1 8B**.
Fennas's observed rates are below. Cloud variation is larger than the fixed-provider
gateway cost, so these samples do not show that Fennas speeds up or slows down
the model itself. Different models and tokenizers also make this a performance
comparison, not an answer-quality comparison.

![Provider throughput and fixed-provider added latency](overview.svg)

## Short streaming results

Medians, except the explicitly labeled p95 column. Each row has **12 measured
requests**, 256 output tokens per request, warm input, concurrency one.

| Provider | Path | First text (ms) | Total (ms) | Total p95 (ms) | End-to-end tokens/s | Post-first tokens/s |
|---|---|---:|---:|---:|---:|---:|
| GPT-4o-mini | Direct | 536.66 | 2,659.99 | 3,480.53 | 96.24 | 118.57 |
| GPT-4o-mini | Fennas sync | 570.81 | 2,809.44 | 3,114.98 | 91.12 | 116.84 |
| GPT-4o-mini | Fennas async | 493.91 | 2,625.56 | 2,813.23 | 97.53 | 121.39 |
| Llama 3.1 8B | Direct | 17.87 | 1,684.83 | 1,699.73 | 151.94 | 153.64 |
| Llama 3.1 8B | Fennas sync | 22.75 | 1,687.46 | 1,693.12 | 151.71 | 153.83 |
| Llama 3.1 8B | Fennas async | 22.80 | 1,691.07 | 1,707.14 | 151.38 | 153.28 |

End-to-end throughput divides output tokens by the entire request time.
Post-first throughput divides them by the time elapsed after the first text event,
including completion and finalization. It is a close estimate of client-observed
generation speed, not a native decoder or individual-token timing measurement.

For local short streaming, paired first-text differences were +4.85 ms (sync)
and +4.63 ms (async). All live-provider paired **total-latency** bootstrap intervals
included zero, which shows how little precision these small samples have.
See [all workloads, percentiles and intervals](tables.md), including nonstreaming
and longer-context requests. No requests failed in the primary dataset.

## Fixed-provider deployment overhead

The deterministic HTTP provider returns the same 68 content bytes and synthetic
usage for every request. It waits 10 ms before responding; streaming sends four
content events with a requested 2 ms wait after each. This measures the deployed
paths, including the host and container boundary. It is not a Java microbenchmark.

**1,000 measured requests per path and workload**, after 50 warmups per path and workload:

| Workload | Path | Total p50 (ms) | Total p95 (ms) | Total p99 (ms) |
|---|---|---:|---:|---:|
| Nonstream | Direct | 10.99 | 11.32 | 11.52 |
| Nonstream | Fennas sync | 14.50 | 15.87 | 17.21 |
| Nonstream | Fennas async | 13.41 | 14.44 | 15.59 |
| Streaming | Direct | 20.83 | 21.16 | 21.38 |
| Streaming | Fennas sync | 24.58 | 26.43 | 29.44 |
| Streaming | Fennas async | 23.34 | 24.75 | 26.84 |

Subtract each block's direct call from its gateway call, then take the median,
p95 and p99 of those differences:

| Workload | Audit | Median added latency (ms) | p95 added latency (ms) | p99 added latency (ms) | Descriptive bootstrap 95% interval of the median (ms) |
|---|---|---:|---:|---:|---:|
| Nonstream | Sync | 3.54 | 4.85 | 6.22 | [3.50, 3.57] |
| Nonstream | Async | 2.42 | 3.41 | 4.29 | [2.39, 2.45] |
| Streaming | Sync | 3.79 | 5.62 | 8.54 | [3.71, 3.86] |
| Streaming | Async | 2.55 | 3.95 | 6.10 | [2.49, 2.60] |

The p95 and p99 here are percentiles of the paired differences in this session.
They are not a guarantee for other machines or loads.

These paired medians are not a subtraction of two aggregate percentiles. The p99
values in the previous table are whole-path response latencies, **not p99 gateway
overhead**. This experiment does not establish a sub-2-ms p99 gateway target.
Narrow bootstrap intervals describe this session; they do not account for changes
in machine load, OS scheduling or storage on another run.

## Environment and controls

| Item | Configuration |
|---|---|
| Host | Windows 11 build 26300; Intel Core i9-14900KF; about 64 GiB RAM |
| GPU | NVIDIA GeForce RTX 5080, 16,303 MiB VRAM; driver 610.88 |
| Local server | Ollama 0.40.16; `llama3.1:8b`, Q4_K_M; active context 4,096; about 5.28 GB resident in VRAM |
| Cloud model | `gpt-4o-mini`; direct responses identified `gpt-4o-mini-2024-07-18`; gateway responses used its configured alias |
| Gateway | Published `ghcr.io/jamal-akhras/fennas:0.1.0`; two fresh containers, separate audit directories |
| Image digest | `sha256:a5ae61695ef50b38ed767ccf912d629dcaa5b0e25c6af9f45585f65cc9436681` |
| Runtime | Temurin 25.0.5.1+2; Docker engine 29.9.1, 32 CPUs and about 31.2 GiB available to Docker |
| Client | Python 3.13.9, httpx 0.28.1; HTTP/1.1; keepalive expiry 120 seconds; no retries |
| Payload | Chat Completions; temperature 0; `max_tokens=256`; streaming requests include final usage |
| Policy | Key authentication, request-size and data-class guards, card redaction, secret refusal, tenant budget and signed audit |

Exact versions, model digest and a hardware snapshot are in [environment.json](environment.json).
Its instantaneous GPU utilization was captured during the initial pilot, not
averaged across the benchmark. Sanitized [sync](gateway-sync.yaml) and
[async](gateway-async.yaml) configurations differ only in audit mode. The
benchmark used neutral synthetic prompts; it does not describe detector
matches, redaction-heavy responses or refusals. The existing application and
gateway deployment were left unchanged.

For each real provider, 90 measured calls cover short streaming and nonstreaming
(12 per path each), plus longer-context streaming (6 per path), with 9 additional
warmups. The stub contributes 6,000 measured calls and 300 warmups. Across the
**6,498 primary requests**, all returned HTTP 200 with valid usage; all real-model
outputs reached the 256-token cap with `finish_reason=length`. There were no
missing-usage records or overlapping primary requests.

Order is interleaved within three-path blocks and balanced across each six-block
cycle, using seed 20261205. Percentiles use linear interpolation. First-text timing
ignores role-only and usage events; total time includes response EOF and cleanup.
Warmups are excluded from latency summaries but included in cost accounting.

Prompts are intentionally repeated. Measured OpenAI inputs were 36 tokens for the
short prompt and 1,532 for the longer prompt; the latter reported 1,408 cached
tokens. Local inputs were 40 and 1,535 tokens and reported 39 and 1,534 cached tokens.
These are **warm, cache-friendly results**, not unique-prompt throughput or cold
prefill speed. One initial unloaded-model request in the excluded pilot took
21.72 seconds to first text; that single observation is not a cold-start distribution.

The [excluded local pilot](diagnostics/README.md) is retained because its final
requests overlapped with stub warmup. The full local run was repeated after the
stub completed. All measured stub calls followed the pilot. No paid calls were
repeated for that correction.

## Cost

The 99 OpenAI requests, including warmups, reported 34,980 input tokens
(28,160 cached) and 25,344 output tokens. At the verified
[GPT-4o-mini rates](https://developers.openai.com/api/docs/models/gpt-4o-mini)
of $0.15 input, $0.075 cached input and $0.60 output per million tokens, the
usage-derived total is **$0.0183414** (about 1.83 cents).

The persistent guard reserved **$0.04744035** conservatively before sending those
requests, below the authorized **$0.25** cap. Reservations are not refunded during
the run. This is usage-based accounting, not a billing invoice. Local and stub API
charges are zero; equipment, power and operating costs are excluded.
See [cost.json](cost.json) and the [budget implementation](../../../benchmarks/compare.py).

## Reproduce and inspect

Follow the [harness instructions](../../../benchmarks/README.md). Use the same
image and model digests, hardware, prompts, audit storage and warmup policy when
comparing a later revision. Live calls remain opt-in.

- [Raw per-request JSONL and run payloads](raw/) and [portable CSV](requests.csv).
- [All tables](tables.md), [summary JSON](summary.json), [paired differences](paired-deltas.json),
  and [raw-input SHA-256 checksums](input-sha256.json).
- [Final harness source checksums](source-sha256.json). The environment snapshot
  retains earlier source hashes; context-manager formatting was cleaned up after
  the local and stub runs and artifact line endings were normalized for Git, with no
  change to measurement or budget logic.
- [Measurement decision record](../../adr/0014-measure-performance.md).

Validation: 17 deterministic harness tests passed; Ruff checks and formatting
passed. Data checks confirmed sample counts, token caps, timing ordering, zero
errors, no overlapping primary requests, exact agreement with the spend ledger,
and absence of actual vendor, tenant, admin or audit secrets from candidate artifacts.
No Java or runtime code changed; the Java build was not rerun for this Python and docs addition.

This is an exploratory baseline from one machine and session, at concurrency one.
It does not measure capacity, sustained load, network failures, answer quality,
energy use, JVM allocation or CPU-only gateway time. Small live-provider p95
values are not production latency guarantees. A controlled Linux topology and
concurrency sweep remain necessary before setting a gateway SLA or making the
in-process transport decision in ADR 0034.
