# ADR 0014: Measure provider performance and gateway overhead separately

Date: 2026-12-05 · Status: Accepted

## Context

Fennas adds authentication, policy checks, budget accounting and audit writes to
an inference request. A slow answer may come from the model, the network, the
gateway, storage or scheduling. Comparing two cloud calls cannot isolate a small
gateway cost: the provider's load, output length and cache state can change
between calls. Tokens per second also depend on the model and its tokenizer.

The reserved performance record and ADR 0034 call for evidence before deciding
whether Java needs an in-process transport. A Windows Docker Desktop comparison
is useful deployment evidence, but it cannot settle the cost of a bare loopback hop.

## Decision

Keep two experiments separate.

1. **Real providers.** Send identical, capped Chat Completions requests to a
   provider directly and through Fennas. Report first text latency, total
   latency, provider-reported usage, client-observed output tokens per second,
   errors and usage cost. Measure streaming and nonstreaming, short prompts and
   a longer input. Record warmups, input caching, finish reasons, model identity
   and hardware.
2. **Fixed provider.** Return deterministic response bytes and synthetic usage
   with specified waits. Compare the direct, sync-audit and async-audit paths
   with more samples. Label the result as the observed deployment cost,
   including transport and storage. Never present its synthetic tokens per
   second as model performance.

Interleave the three paths in balanced, seeded blocks, reuse connections, disable
retries, and run at concurrency one for the first baseline. Report percentiles
with sample counts, paired differences and raw records. Keep descriptive
bootstrap intervals apart from production guarantees. Include errors instead of
dropping them from the record; successful latency percentiles say that they
exclude them.

Keep live API calls opt-in. Reserve a conservative cost bound durably before each
paid request, keep the reservation of a failed call, and share the ledger across
runs. Never commit credentials, audit files, response bodies or raw provider
errors.

The first baseline is a standalone [Python harness](../../benchmarks/README.md)
that drives the published Fennas 0.1.0 image. Its report is the
[December 2026 baseline](../performance/2026-12-05/README.md). The harness adds
no Maven reactor module and no runtime dependency. It compares GPT-4o-mini and a
local Llama 3.1 8B model with the same gateway policy configuration, then uses a
fixed HTTP provider to describe the deployment overhead. The exact runtime, image
digest, prompts and sanitized configuration are published with the data.

## Alternatives considered

- **Real providers only.** It is easy, but it mixes gateway time with provider
  time.
- **A fixed provider only.** It misses inference behavior and practical tokens
  per second.
- **JMH and a Java load-test module first.** It would attribute time inside the
  runtime more finely, but it is larger than a baseline that anyone can
  reproduce from the client side. Deeper runtime measurement and real-provider
  observations are both still useful.

## Consequences

- **The baseline has limits.** It does not test saturation, concurrency scaling,
  allocation rate, detector-heavy payloads, guard refusals, very large bodies,
  slow downstream clients or audit backpressure. It is not the complete 0.1.1
  performance program.
- **It does not settle the latency target or ADR 0034.** It justifies neither a
  runtime latency SLA nor the in-process API decision. A variable-provider
  comparison is never proof of a low-millisecond gateway target.
- **A later run is needed.** A controlled Linux run should place the client and
  provider on a documented network topology, separate transport from policy and
  audit work, and cover cold and warm states, concurrency sweeps, repeated
  independent sessions, JVM profiling and targeted microbenchmarks. Thresholds
  are stated before an acceptance experiment runs.
