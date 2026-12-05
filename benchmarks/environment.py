"""Capture an allowlist of reproducibility metadata, never environment variables."""

import argparse
import hashlib
import json
import platform
import subprocess
from datetime import UTC, datetime
from importlib.metadata import version
from pathlib import Path

import httpx
import yaml

from benchmarks.provision import IMAGE, ROOT, docker


def command(*args):
    result = subprocess.run(args, capture_output=True, text=True, check=False)
    return result.stdout.strip() if result.returncode == 0 else "unavailable"


def capture(output):
    output.mkdir(parents=True, exist_ok=True)
    with httpx.Client(trust_env=False, timeout=10) as client:
        tags = client.get("http://127.0.0.1:11434/api/tags").json()
        local = next(m for m in tags["models"] if m["name"] == "llama3.1:8b")
        ollama_version = client.get("http://127.0.0.1:11434/api/version").json()[
            "version"
        ]
        loaded = client.get("http://127.0.0.1:11434/api/ps").json()
    data = {
        "captured_utc": datetime.now(UTC).isoformat(),
        "repository_base_commit": command("git", "rev-parse", "HEAD"),
        "os": platform.platform(),
        "python": platform.python_version(),
        "packages": {name: version(name) for name in ("httpx", "PyYAML", "pytest")},
        "docker": docker(
            "info",
            "--format",
            "{{.ServerVersion}}; cpus={{.NCPU}}; memory_bytes={{.MemTotal}};",
        ).strip(),
        "image": IMAGE,
        "image_identity": docker(
            "image",
            "ls",
            "--no-trunc",
            "--digests",
            "--format",
            "{{.ID}} {{.Digest}}",
            IMAGE,
        ).strip(),
        "cpu": command(
            "powershell",
            "-NoProfile",
            "-Command",
            "(Get-CimInstance Win32_Processor).Name",
        ),
        "host_memory_bytes": command(
            "powershell",
            "-NoProfile",
            "-Command",
            "(Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory",
        ),
        "gpu": command(
            "nvidia-smi",
            "--query-gpu=name,driver_version,memory.total,memory.used,utilization.gpu",
            "--format=csv,noheader,nounits",
        ),
        "ollama_version": ollama_version,
        "local_model": {k: local[k] for k in ("name", "digest", "size", "details")},
        "loaded_models": [
            {k: m.get(k) for k in ("name", "size", "size_vram", "context_length")}
            for m in loaded["models"]
        ],
    }
    containers = json.loads((ROOT / "containers.json").read_text())
    # java -version writes to stderr, so use -XshowSettings? Keep a selected runtime property instead.
    result = subprocess.run(
        ["docker", "exec", containers[0]["id"], "java", "-version"],
        capture_output=True,
        text=True,
        check=False,
    )
    data["java"] = result.stderr.strip() if result.returncode == 0 else "unavailable"
    data["source_sha256_at_snapshot"] = {
        p.name: hashlib.sha256(p.read_bytes()).hexdigest()
        for p in Path("benchmarks").glob("*.py")
    }
    (output / "environment.json").write_text(
        json.dumps(data, indent=2) + "\n", encoding="utf-8"
    )
    for mode in ("sync", "async"):
        config = yaml.safe_load((ROOT / mode / "fennas.yaml").read_text())
        config["keys"] = [
            {"id": "generated-for-run", "tenant": "my-app", "sha256": "<generated>"}
        ]
        config["audit"]["publicKey"] = "<generated>"
        (output / ("gateway-" + mode + ".yaml")).write_text(
            yaml.safe_dump(config, sort_keys=False), encoding="utf-8"
        )
    print(
        "Captured allowlisted environment metadata and sanitized gateway configuration"
    )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    capture(args.output)
