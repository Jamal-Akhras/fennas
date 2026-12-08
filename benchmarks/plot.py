"""Export a static SVG summary; requires requirements-plot.txt."""

import argparse
import json
import os
from pathlib import Path

os.environ.setdefault(
    "MPLCONFIGDIR", str(Path(".benchmark-runtime/matplotlib").resolve())
)
import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt


def plot(directory):
    summary = json.loads((directory / "summary.json").read_text())
    paired = json.loads((directory / "paired-deltas.json").read_text())
    colors = {"direct": "#64748b", "sync": "#2563eb", "async": "#d97706"}
    rate_limit = 1.25 * max(
        s["end_to_end_tokens_s"]["p50"]
        for s in summary
        if s["backend"] in ("openai", "local") and s["case"] == "short-stream"
    )
    plt.rcParams.update(
        {
            "font.family": "DejaVu Sans",
            "font.size": 10,
            "svg.fonttype": "none",
            "svg.hashsalt": "fennas-benchmark",
        }
    )
    fig, axes = plt.subplots(
        1, 3, figsize=(13, 4.8), gridspec_kw={"width_ratios": [1, 1, 1.4]}
    )
    fig.subplots_adjust(left=0.10, right=0.97, top=0.76, bottom=0.27, wspace=0.70)
    for ax, backend, title in zip(
        axes[:2],
        ("openai", "local"),
        ("GPT-4o-mini", "Llama 3.1 8B · RTX 5080"),
        strict=True,
    ):
        values = [
            next(
                s
                for s in summary
                if (s["backend"], s["case"], s["arm"]) == (backend, "short-stream", arm)
            )["end_to_end_tokens_s"]["p50"]
            for arm in colors
        ]
        ax.barh([2, 1, 0], values, color=list(colors.values()), height=0.55)
        ax.set_yticks([2, 1, 0], ["Direct", "Fennas sync", "Fennas async"])
        ax.set_xlim(0, rate_limit)
        for y, value in zip([2, 1, 0], values, strict=True):
            ax.text(value + 3, y, f"{value:.1f}", va="center")
        ax.set_title(title, loc="left", pad=18, weight="bold")
        ax.set_xlabel("Median end-to-end tokens/s")
    ax = axes[2]
    selected = [
        next(
            d
            for d in paired
            if (d["backend"], d["case"], d["arm"], d["metric"])
            == ("stub", case, arm, "total_ms")
        )
        for case in ("short-stream", "short-nonstream")
        for arm in ("sync", "async")
    ]
    for y, d in zip([3, 2, 1, 0], selected, strict=True):
        median = d["median_delta"]
        lo, hi = d["bootstrap_95_percent_interval"]
        ax.barh(y, median, color=colors[d["arm"]], height=0.55)
        ax.errorbar(
            median,
            y,
            xerr=[[max(0, median - lo)], [max(0, hi - median)]],
            fmt="none",
            color="#172033",
            capsize=3,
        )
        ax.text(max(median, hi) + 0.12, y, f"{median:.2f}", va="center")
    ax.set_yticks(
        [3, 2, 1, 0],
        ["Stream · sync", "Stream · async", "Nonstream · sync", "Nonstream · async"],
    )
    ax.set_xlim(0, max(d["bootstrap_95_percent_interval"][1] for d in selected) * 1.3)
    ax.set_title("Fixed-provider overhead", loc="left", pad=18, weight="bold")
    ax.set_xlabel("Paired median added latency (ms)")
    for ax in axes:
        ax.spines[["top", "right", "left"]].set_visible(False)
        ax.spines["bottom"].set_color("#cbd5e1")
        ax.tick_params(axis="y", length=0)
        ax.set_axisbelow(True)
        ax.grid(axis="x", color="#e2e8f0", linewidth=0.7)
    fig.suptitle(
        "Fennas 0.1.0 · single-client performance baseline",
        x=0.10,
        ha="left",
        y=0.94,
        fontsize=18,
        weight="bold",
    )
    fig.text(
        0.10,
        0.85,
        "5 December 2026 · Windows 11 / Docker Desktop · warm prompts · concurrency 1",
        color="#475569",
    )
    fig.text(
        0.10,
        0.10,
        "Model panels: short streaming, 256 output tokens, n=12/path. Models use different tokenizers.\nOverhead: n=1,000/path/workload; whiskers show descriptive bootstrap intervals. Includes Docker transport and audit I/O.",
        fontsize=9,
        color="#475569",
    )
    fig.savefig(directory / "overview.svg", metadata={"Date": None})
    svg = directory / "overview.svg"
    svg.write_text(
        "\n".join(
            line.rstrip() for line in svg.read_text(encoding="utf-8").splitlines()
        )
        + "\n",
        encoding="utf-8",
        newline="\n",
    )
    fig.savefig(Path(".benchmark-runtime") / "overview-preview.png", dpi=140)
    plt.close(fig)
    print("Wrote overview.svg")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    plot(parser.parse_args().directory)
