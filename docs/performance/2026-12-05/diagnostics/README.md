# Excluded pilot

The initial local-model run completed 99 calls successfully. Its final requests
overlapped briefly with fixed-provider warmup. To maintain separate workloads,
the full local experiment was repeated after the stub run finished. The first
run's immutable data is retained in `local-pilot/` and is excluded from primary
summary tables, cost accounting and plots.

The pilot ended at approximately 11:16:20.830 UTC. The first measured stub call
started at 11:16:22.370 UTC; all measured stub requests therefore followed the
pilot. Stub warmups are excluded by the normal summary rule. This pilot used
only the local model and incurred no OpenAI charges.
