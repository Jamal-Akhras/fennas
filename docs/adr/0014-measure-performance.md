# ADR 0014: Measure provider performance and gateway overhead separately

Date: 2026-12-05 · Status: Proposed; an initial HTTP harness and report accompany this record

## Context

Fennas adds authentication, policy checks, budget accounting and audit writes to
an inference request. A slow answer may come from the model, network, gateway,
storage or scheduling. Comparing two cloud calls cannot isolate a small gateway
cost: the provider's load, output length and cache state can change between calls.
Tokens per second also depend on the model and tokenizer.

The reserved performance record and ADR 0034 call for evidence before deciding
whether Java needs an in-process transport. A Windows Docker Desktop comparison
is useful deployment evidence, but cannot settle the cost of a bare loopback hop.

## Proposed measurement contract

Keep two experiments separate:

1. **Real providers:** use identical, capped Chat Completions requests against a
   provider directly and through Fennas. Report first text latency, total latency,
   provider-reported usage, client-observed output tokens/s, errors and usage cost.
   Measure streaming and nonstreaming, short prompts and a longer input. Record
   warmups, input caching, finish reasons, model identity and hardware.
2. **Fixed provider:** return deterministic response bytes and synthetic usage with
   specified waits. Compare direct, sync-audit and async-audit paths using more
   samples. Label the observed deployment cost, including transport and storage.
   Do not present its synthetic tokens/s as model performance.

Interleave the three paths in balanced, seeded blocks, reuse connections, disable
retries, and run at concurrency one for the first baseline. Report percentiles
with sample counts, paired differences and raw records. Distinguish descriptive
bootstrap intervals from production guarantees. Include errors instead of dropping
them from the record; successful latency percentiles must disclose their exclusion.

Keep live API calls opt-in. Reserve a conservative cost bound durably before each
paid request, retain failed-call reservations, and share the ledger across runs.
Never commit credentials, audit files, response bodies or raw provider errors.

## Initial implementation

The standalone [Python harness](../../benchmarks/README.md) drives the published
Fennas 0.1.0 image and records the [December 2026 baseline](../performance/2026-12-05/README.md).
It adds no Maven reactor module or runtime dependency. It compares GPT-4o-mini
and a local Llama 3.1 8B model with the same gateway policy configuration, then
uses a fixed HTTP provider to characterize deployment overhead. Exact runtime,
image digest, prompts and sanitized configuration accompany the data.

## Limits and follow-up

This baseline does not test saturation, concurrency scaling, allocation rate,
detector-heavy payloads, guard refusals, very large bodies, slow downstream clients
or audit backpressure. It is not the complete 0.1.1 performance program and does
not justify a runtime latency SLA or the in-process API decision in ADR 0034.

A later controlled Linux run should place the client and provider on a documented
network topology, separate transport from policy/audit work, and include cold and
warm states, concurrency sweeps, repeated independent sessions, JVM profiling and
targeted microbenchmarks. State thresholds before running an acceptance experiment.
Do not reinterpret a variable-provider comparison as proof of a low-millisecond
gateway target.

## Alternatives

Using only real providers is easy but confounds gateway and provider time. Using
only a stub misses inference behavior and practical tokens/s. Adding JMH and a Java
load-test module first would support finer runtime attribution but is larger than
the initial, independently reproducible client-side baseline. Both deeper runtime
measurement and real-provider observations remain useful.
