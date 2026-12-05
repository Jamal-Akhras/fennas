"""Deterministic checks for measurement and budget accounting; no network."""

import json
from decimal import Decimal

import httpx
import pytest

from benchmarks.compare import (
    Budget,
    BudgetExceeded,
    measure,
    percentile,
    request_bound,
)


def test_budget_reserves_before_a_call_and_survives_restart(tmp_path):
    path = tmp_path / "spend.json"
    guard = Budget(path, Decimal("0.25"))
    guard.reserve(Decimal("0.20"))
    reopened = Budget(path, Decimal("0.25"))
    with pytest.raises(BudgetExceeded):
        reopened.reserve(Decimal("0.051"))
    assert json.loads(path.read_text())["reserved_usd"] == "0.20"


def test_budget_rejects_invalid_reservations(tmp_path):
    guard = Budget(tmp_path / "spend.json", Decimal("0.25"))
    for value in ("-1", "NaN", "Infinity"):
        with pytest.raises(ValueError):
            guard.reserve(Decimal(value))


def test_bound_uses_bytes_plus_overhead_and_full_output_allowance():
    payload = {"messages": [{"role": "user", "content": "hello"}], "max_tokens": 256}
    assert request_bound(payload) >= Decimal(256) * Decimal("0.60") / 1_000_000
    assert request_bound({**payload, "max_tokens": 512}) > request_bound(payload)


def test_stream_times_first_text_not_role_or_usage_and_requires_done():
    now = [0.0]

    class Stream(httpx.SyncByteStream):
        def __iter__(self):
            for at, body in [
                (0.1, {"choices": [{"delta": {"role": "assistant"}}]}),
                (0.3, {"choices": [{"delta": {"content": "hello"}}]}),
                (
                    1.3,
                    {
                        "choices": [
                            {"delta": {"content": " world"}, "finish_reason": "stop"}
                        ]
                    },
                ),
                (
                    1.4,
                    {
                        "choices": [],
                        "usage": {"prompt_tokens": 10, "completion_tokens": 2},
                    },
                ),
            ]:
                now[0] = at
                yield ("data: " + json.dumps(body) + "\n\n").encode()
            now[0] = 1.5
            yield b"data: [DONE]\n\n"

    with httpx.Client(
        transport=httpx.MockTransport(lambda _: httpx.Response(200, stream=Stream()))
    ) as client:
        row = measure(
            client, "http://fake/v1", "CANARY", {"stream": True}, clock=lambda: now[0]
        )
    assert row["ttft_ms"] == pytest.approx(300)
    assert row["total_ms"] == pytest.approx(1500)
    assert row["output_tokens"] == 2 and row["content_events"] == 2
    assert row["end_to_end_tokens_s"] == pytest.approx(2 / 1.5)
    assert row["post_first_tokens_s"] == pytest.approx(2 / 1.2)
    assert "CANARY" not in json.dumps(row) and "hello" not in json.dumps(row)


@pytest.mark.parametrize(
    "body,expected",
    [
        ('data: {"choices":[{"delta":{"content":"x"}}]}\n\n', "incomplete_stream"),
        ('data: {"error":{"message":"CANARY"}}\n\n', "stream_error"),
        ("data: not-json-CANARY\n\n", "invalid_response"),
    ],
)
def test_failed_streams_are_not_reported_as_success_or_leak_body(body, expected):
    with httpx.Client(
        transport=httpx.MockTransport(lambda _: httpx.Response(200, text=body))
    ) as client:
        row = measure(client, "http://fake/v1", "CANARY", {"stream": True})
    assert row["error"] == expected
    assert "CANARY" not in json.dumps(row)


def test_http_failure_does_not_echo_headers_body_or_url():
    with httpx.Client(
        transport=httpx.MockTransport(
            lambda _: httpx.Response(
                401, headers={"X-Fennas-Error": "CANARY"}, text="CANARY"
            )
        )
    ) as client:
        row = measure(client, "http://fake/v1", "CANARY", {})
    assert row["status"] == 401 and row["error"] == "http_error"
    assert "CANARY" not in json.dumps(row)


def test_nonstream_usage_and_cached_input_cost():
    body = {
        "choices": [{"message": {"content": "ok"}, "finish_reason": "stop"}],
        "usage": {
            "prompt_tokens": 100,
            "completion_tokens": 20,
            "prompt_tokens_details": {"cached_tokens": 40},
        },
    }
    with httpx.Client(
        transport=httpx.MockTransport(lambda _: httpx.Response(200, json=body))
    ) as client:
        row = measure(client, "http://fake/v1", "CANARY", {})
    assert row["input_tokens"] == 100 and row["cached_input_tokens"] == 40
    assert row["ttft_ms"] is None and row["error"] is None


def test_percentiles_interpolate_and_empty_samples_are_missing():
    assert percentile([1, 2, 3, 4], 50) == 2.5
    assert percentile([], 95) is None


def test_stale_budget_object_reads_new_balance_and_cannot_raise_limit(tmp_path):
    path = tmp_path / "spend.json"
    first = Budget(path, Decimal("0.25"))
    stale = Budget(path, Decimal(99))
    first.reserve(Decimal("0.24"))
    with pytest.raises(BudgetExceeded):
        stale.reserve(Decimal("0.02"))
    stale.reserve(Decimal("0.01"))
    assert json.loads(path.read_text())["limit_usd"] == "0.25"


def test_locked_budget_fails_closed(tmp_path):
    path = tmp_path / "spend.json"
    path.with_suffix(".lock").touch()
    with pytest.raises(FileExistsError):
        Budget(path, Decimal("0.25")).reserve(Decimal("0.01"))
    assert not path.exists()


@pytest.mark.parametrize(
    "usage", [None, {}, {"prompt_tokens": -1, "completion_tokens": 2}]
)
def test_missing_or_invalid_usage_cannot_produce_throughput(usage):
    body = {"choices": [{"message": {"content": "ok"}}], "usage": usage}
    with httpx.Client(
        transport=httpx.MockTransport(lambda _: httpx.Response(200, json=body))
    ) as client:
        row = measure(client, "http://fake/v1", "CANARY", {})
    assert row["error"] in ("missing_usage", "invalid_usage")
    assert row["end_to_end_tokens_s"] is None


def test_timeout_is_classified_without_exception_text():
    def fail(_):
        raise httpx.ReadTimeout("CANARY")

    with httpx.Client(transport=httpx.MockTransport(fail)) as client:
        row = measure(client, "http://fake/v1", "CANARY", {})
    assert row["error"] == "timeout"
    assert "CANARY" not in json.dumps(row)


def test_warmups_and_failures_are_excluded_from_latency_but_errors_count():
    from benchmarks.compare import summarize

    def row(total, warmup=False, error=None):
        return {
            "backend": "local",
            "case": "short-stream",
            "arm": "direct",
            "warmup": warmup,
            "error": error,
            "total_ms": total,
            "ttft_ms": None,
            "end_to_end_tokens_s": None,
            "post_first_tokens_s": None,
            "output_tokens": None,
        }

    result = summarize(
        [row(999, warmup=True), row(1), row(3), row(999, error="timeout")]
    )[0]
    assert result["requests"] == 3 and result["errors"] == 1
    assert result["total_ms"]["p50"] == 2
