"""Opt-in HTTP benchmark. Run from the repository root with python -m benchmarks.compare."""

import argparse
import hashlib
import itertools
import json
import math
import os
import platform
import random
import time
from collections import defaultdict
from contextlib import contextmanager
from datetime import UTC, datetime
from decimal import Decimal
from pathlib import Path

import httpx

INPUT_PRICE = Decimal("0.15")
CACHED_PRICE = Decimal("0.075")
OUTPUT_PRICE = Decimal("0.60")
MILLION = Decimal(1_000_000)
SHORT_PROMPT = (
    "Explain how a small team can keep an API reliable. Write continuous prose with "
    "concrete examples. Aim for at least five hundred words; begin immediately."
)
LONG_PROMPT = (
    "Use these fictional service notes to explain a practical reliability plan. "
    "Write at least five hundred words of continuous prose; begin immediately.\n\n"
    + "The service accepts requests, validates inputs, stores events, and returns a response. "
    "Operators track latency and errors, check resource use, and review changes.\n" * 50
)


class BudgetExceeded(RuntimeError):
    pass


@contextmanager
def exclusive(path):
    """Fail closed on overlapping runs or an uncleared lock after a crash."""
    path.parent.mkdir(parents=True, exist_ok=True)
    descriptor = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    try:
        yield
    finally:
        os.close(descriptor)
        path.unlink()


class Budget:
    def __init__(self, path, limit):
        self.path = Path(path)
        self.limit = Decimal(limit)
        if not self.limit.is_finite() or self.limit <= 0:
            raise ValueError("Budget must be finite and positive")

    def reserve(self, amount):
        amount = Decimal(amount)
        if not amount.is_finite() or amount < 0:
            raise ValueError("Reservation must be finite and nonnegative")
        with exclusive(self.path.with_suffix(".lock")):
            previous = json.loads(self.path.read_text()) if self.path.exists() else {}
            used = Decimal(previous.get("reserved_usd", "0"))
            limit = min(self.limit, Decimal(previous.get("limit_usd", str(self.limit))))
            if not used.is_finite() or used < 0 or used + amount > limit:
                raise BudgetExceeded(
                    "Conservative cumulative reservation would exceed the budget"
                )
            temporary = self.path.with_suffix(".tmp")
            with temporary.open("w", encoding="utf-8") as handle:
                json.dump(
                    {"reserved_usd": str(used + amount), "limit_usd": str(limit)},
                    handle,
                )
                handle.flush()
                os.fsync(handle.fileno())
            os.replace(temporary, self.path)


def request_bound(payload):
    """GPT-4o-mini only: UTF-8 bytes overbound BPE input, plus chat overhead."""
    input_bound = len(json.dumps(payload, ensure_ascii=False).encode("utf-8")) + 128
    return (
        Decimal(input_bound) * INPUT_PRICE
        + Decimal(payload["max_tokens"]) * OUTPUT_PRICE
    ) / MILLION


def measure(client, base_url, key, payload, *, clock=time.perf_counter):
    """Keep only numeric metadata and a content hash; never persist headers/body/errors."""
    row = {
        "status": None,
        "error": None,
        "ttft_ms": None,
        "total_ms": None,
        "input_tokens": None,
        "output_tokens": None,
        "cached_input_tokens": 0,
        "content_events": 0,
        "end_to_end_tokens_s": None,
        "post_first_tokens_s": None,
        "finish_reason": None,
        "returned_model": None,
        "content_sha256": None,
        "content_bytes": 0,
    }
    start = clock()
    first = None
    digest = hashlib.sha256()
    usage = None

    def consume(body, streaming):
        nonlocal first, usage
        if "error" in body:
            row["error"] = "stream_error" if streaming else "provider_error"
            return
        model = body.get("model")
        # Restrict even metadata to known benign model identifiers.
        if (
            isinstance(model, str)
            and len(model) < 100
            and model.startswith(("gpt-4o-mini", "llama3.1", "stub"))
        ):
            row["returned_model"] = model
        if body.get("usage") is not None:
            usage = body["usage"]
        for choice in body.get("choices", []):
            content = choice.get("delta" if streaming else "message", {}).get("content")
            if isinstance(content, str) and content:
                if streaming and first is None:
                    first = clock()
                encoded = content.encode("utf-8")
                digest.update(encoded)
                row["content_bytes"] += len(encoded)
                row["content_events"] += 1
            reason = choice.get("finish_reason")
            if reason in ("stop", "length", "content_filter", "tool_calls"):
                row["finish_reason"] = reason

    try:
        with client.stream(
            "POST",
            base_url.rstrip("/") + "/chat/completions",
            headers={"Authorization": "Bearer " + key},
            json=payload,
        ) as response:
            row["status"] = response.status_code
            if response.status_code != 200:
                row["error"] = "http_error"
                response.read()
            elif payload.get("stream"):
                done = False
                data = []
                for line in response.iter_lines():
                    if done:
                        continue
                    if line.startswith("data:"):
                        data.append(line[5:].lstrip())
                    elif line == "" and data:
                        event = "\n".join(data)
                        data = []
                        if event == "[DONE]":
                            done = True
                            continue
                        consume(json.loads(event), True)
                        if row["error"]:
                            break
                if not done and not row["error"]:
                    row["error"] = "incomplete_stream"
            else:
                consume(json.loads(response.read()), False)
    except httpx.TimeoutException:
        row["error"] = "timeout"
    except httpx.HTTPError:
        row["error"] = "transport_error"
    except (ValueError, TypeError, KeyError, AttributeError):
        row["error"] = "invalid_response"
    elapsed = clock() - start
    row["total_ms"] = elapsed * 1000
    row["ttft_ms"] = (first - start) * 1000 if first is not None else None
    row["content_sha256"] = digest.hexdigest()
    if usage is not None:
        try:
            for field, source in (
                ("input_tokens", "prompt_tokens"),
                ("output_tokens", "completion_tokens"),
            ):
                value = usage[source]
                if type(value) is not int or value < 0:
                    raise ValueError("Invalid usage")
                row[field] = value
            cached = (usage.get("prompt_tokens_details") or {}).get("cached_tokens", 0)
            if type(cached) is not int or not 0 <= cached <= row["input_tokens"]:
                raise ValueError("Invalid cached usage")
            row["cached_input_tokens"] = cached
        except (ValueError, TypeError, KeyError, AttributeError):
            row["error"] = row["error"] or "invalid_usage"
    elif not row["error"]:
        row["error"] = "missing_usage"
    if not row["error"] and not row["content_bytes"]:
        row["error"] = "empty_content"
    if not row["error"] and elapsed > 0:
        row["end_to_end_tokens_s"] = row["output_tokens"] / elapsed
        if first is not None and start + elapsed > first:
            row["post_first_tokens_s"] = row["output_tokens"] / (
                start + elapsed - first
            )
    return row


def percentile(values, percent):
    if not values:
        return None
    ordered = sorted(values)
    position = (len(ordered) - 1) * percent / 100
    low, high = math.floor(position), math.ceil(position)
    return ordered[low] + (ordered[high] - ordered[low]) * (position - low)


def summarize(rows):
    groups = defaultdict(list)
    for row in rows:
        if not row["warmup"]:
            groups[(row["backend"], row["case"], row["arm"])].append(row)
    result = []
    for (backend, case, arm), sample in sorted(groups.items()):
        good = [r for r in sample if r["error"] is None]
        entry = {
            "backend": backend,
            "case": case,
            "arm": arm,
            "requests": len(sample),
            "successes": len(good),
            "errors": len(sample) - len(good),
        }
        for metric in (
            "total_ms",
            "ttft_ms",
            "end_to_end_tokens_s",
            "post_first_tokens_s",
            "output_tokens",
        ):
            values = [r[metric] for r in good if r[metric] is not None]
            entry[metric] = {
                "p50": percentile(values, 50),
                "p95": percentile(values, 95),
            }
            if backend == "stub":
                entry[metric]["p99"] = percentile(values, 99)
        result.append(entry)
    return result


def payload_for(backend, case):
    models = {"openai": "gpt-4o-mini", "local": "llama3.1:8b", "stub": "stub"}
    streaming = case != "short-nonstream"
    payload = {
        "model": models[backend],
        "messages": [
            {
                "role": "user",
                "content": LONG_PROMPT if case == "long-stream" else SHORT_PROMPT,
            }
        ],
        "max_tokens": 256,
        "temperature": 0,
        "stream": streaming,
    }
    if streaming:
        payload["stream_options"] = {"include_usage": True}
    return payload


def run(args):
    credentials = json.loads(args.credentials.read_text())
    destination = args.output
    destination.mkdir(parents=True, exist_ok=True)
    raw_path = destination / (args.backend + ".jsonl")
    if raw_path.exists():
        raise ValueError(
            "Choose a new output directory; raw results are never overwritten"
        )
    budget = Budget(args.budget_ledger, Decimal(args.budget))
    cases = [("short-stream", args.repeats), ("short-nonstream", args.repeats)]
    if args.backend != "stub":
        cases.append(("long-stream", args.long_repeats))
    arms = ["direct", "sync", "async"]
    planned = sum(
        request_bound(payload_for(args.backend, c)) * (n + args.warmups) * 3
        for c, n in cases
    )
    if args.backend == "openai":
        print("Conservative planned reservation USD:", planned, flush=True)
        # Preflight the whole plan without charging the ledger; reserve each request before send.
        previous = (
            json.loads(args.budget_ledger.read_text())
            if args.budget_ledger.exists()
            else {}
        )
        if Decimal(previous.get("reserved_usd", "0")) + planned > min(
            Decimal(args.budget), Decimal(previous.get("limit_usd", args.budget))
        ):
            raise BudgetExceeded(
                "Whole plan does not fit the remaining conservative budget"
            )
    rng = random.Random(args.seed)
    (destination / (args.backend + "-run.json")).write_text(
        json.dumps(
            {
                "backend": args.backend,
                "cases": cases,
                "warmups_per_arm_case": args.warmups,
                "seed": args.seed,
                "max_tokens": 256,
                "temperature": 0,
                "concurrency": 1,
                "http_version": "HTTP/1.1",
                "keepalive_expiry_seconds": 120,
                "retries": 0,
                "python": platform.python_version(),
                "httpx": httpx.__version__,
                "payloads": {
                    case: payload_for(args.backend, case) for case, _ in cases
                },
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
        newline="\n",
    )
    permutations = list(itertools.permutations(arms))
    rows = []
    with (
        exclusive(destination / (args.backend + ".lock")),
        raw_path.open("x", encoding="utf-8", newline="\n") as handle,
        httpx.Client(
            timeout=httpx.Timeout(120, connect=10),
            trust_env=False,
            transport=httpx.HTTPTransport(
                retries=0,
                limits=httpx.Limits(
                    max_connections=8, max_keepalive_connections=8, keepalive_expiry=120
                ),
            ),
            http2=False,
        ) as client,
    ):
        for case, repeats in cases:
            payload = payload_for(args.backend, case)
            order_pool = []
            for block in range(-args.warmups, repeats):
                if block == 0:
                    order_pool = []
                if not order_pool:
                    order_pool = permutations.copy()
                    rng.shuffle(order_pool)
                for order, arm in enumerate(order_pool.pop()):
                    endpoint = credentials[args.backend][arm]
                    reservation = (
                        request_bound(payload)
                        if args.backend == "openai"
                        else Decimal(0)
                    )
                    if reservation:
                        budget.reserve(reservation)
                    row = {
                        "backend": args.backend,
                        "case": case,
                        "arm": arm,
                        "block": block,
                        "order": order,
                        "warmup": block < 0,
                        "started_utc": datetime.now(UTC).isoformat(),
                        "reservation_usd": str(reservation),
                    }
                    row.update(
                        measure(client, endpoint["url"], endpoint["key"], payload)
                    )
                    row["usage_cost_usd"] = None
                    if (
                        args.backend == "openai"
                        and row["input_tokens"] is not None
                        and row["output_tokens"] is not None
                    ):
                        cached = row["cached_input_tokens"]
                        cost = (
                            Decimal(row["input_tokens"] - cached) * INPUT_PRICE
                            + Decimal(cached) * CACHED_PRICE
                            + Decimal(row["output_tokens"]) * OUTPUT_PRICE
                        ) / MILLION
                        row["usage_cost_usd"] = str(cost)
                        if cost > reservation:
                            row["error"] = "cost_exceeds_reservation"
                    handle.write(json.dumps(row) + "\n")
                    handle.flush()
                    rows.append(row)
                    if row["error"]:
                        print(
                            f"{args.backend} {case} {arm}: {row['error']} status={row['status']}",
                            flush=True,
                        )
                        if (
                            args.backend == "openai"
                            or sum(r["error"] is not None for r in rows) >= 3
                        ):
                            raise RuntimeError(
                                "Stopped after benchmark failure; inspect safe raw metadata"
                            )
                if block < 0 or block % 5 == 0 or block == repeats - 1:
                    print(
                        f"{args.backend} {case}: block {block + 1}/{repeats} complete",
                        flush=True,
                    )
    (destination / (args.backend + "-summary.json")).write_text(
        json.dumps(summarize(rows), indent=2) + "\n", encoding="utf-8", newline="\n"
    )
    print(
        f"Complete: {len(rows)} calls, {sum(r['error'] is not None for r in rows)} errors",
        flush=True,
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--backend", choices=["openai", "local", "stub"], required=True)
    parser.add_argument(
        "--credentials", type=Path, default=Path(".benchmark-runtime/credentials.json")
    )
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument(
        "--budget-ledger", type=Path, default=Path(".benchmark-runtime/spend.json")
    )
    parser.add_argument("--budget", default="0.25")
    parser.add_argument("--repeats", type=int, default=12)
    parser.add_argument("--long-repeats", type=int, default=6)
    parser.add_argument("--warmups", type=int, default=1)
    parser.add_argument("--seed", type=int, default=20261205)
    args = parser.parse_args()
    if min(args.repeats, args.long_repeats) < 1 or args.warmups < 0:
        parser.error("Repetitions must be positive and warmups nonnegative")
    try:
        run(args)
    except (RuntimeError, ValueError, OSError):
        # No exception message: third-party errors can contain URLs or credentials.
        parser.exit(
            1,
            "Benchmark stopped; check safe progress output, configuration and budget.\n",
        )


if __name__ == "__main__":
    main()
