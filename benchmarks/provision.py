"""Create disposable Docker gateways without changing an existing deployment."""

import argparse
import copy
import json
import os
import re
import socket
import subprocess
import time
import uuid
from pathlib import Path

import httpx
import yaml

IMAGE = "ghcr.io/jamal-akhras/fennas:0.1.0"
ROOT = Path(".benchmark-runtime")


def docker(*args):
    result = subprocess.run(
        ["docker", *args],
        check=False,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    if result.returncode:
        # Docker diagnostics may contain configuration; never echo them.
        raise RuntimeError("Docker command failed")
    return result.stdout


def write_private(path, text):
    descriptor = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
        handle.write(text)


def provision():
    vendor_key = os.environ.get("OPENAI_API_KEY", "").strip()
    if not vendor_key or "\n" in vendor_key or "\r" in vendor_key:
        raise ValueError("OPENAI_API_KEY must be set")
    if (ROOT / "credentials.json").exists() or (ROOT / "containers.json").exists():
        raise ValueError(
            "Runtime already provisioned; do not overwrite credentials or spend history"
        )
    for port in (18080, 18082):
        with socket.socket() as probe:
            probe.bind(("127.0.0.1", port))
    ROOT.mkdir(exist_ok=True)
    seed = ROOT / "seed"
    seed.mkdir()
    output = docker(
        "run",
        "--rm",
        "-v",
        str(seed.resolve()) + ":/work",
        "-w",
        "/work",
        IMAGE,
        "init",
    )
    match = re.search(r"fen_[0-9A-Za-z]{12}_[0-9A-Za-z]{43}", output)
    if match is None:
        raise RuntimeError("Could not extract generated tenant key")
    tenant_key = match[0]
    base = yaml.safe_load((seed / "fennas.yaml").read_text())
    base["providers"] = {
        "openai": {
            "format": "openai",
            "baseUrl": "https://api.openai.com/v1",
            "region": "us",
            "apiKey": "${env:OPENAI_API_KEY}",
        },
        "ollama": {
            "format": "openai",
            "baseUrl": "http://host.docker.internal:11434/v1",
            "region": "local",
        },
        "stub": {
            "format": "openai",
            "baseUrl": "http://host.docker.internal:18081/v1",
            "region": "local",
        },
    }
    base["models"] = {}
    for name, provider in (
        ("gpt-4o-mini", "openai"),
        ("llama3.1:8b", "ollama"),
        ("stub", "stub"),
    ):
        base["models"][name] = {
            "provider": provider,
            "upstream": name,
            "price": {
                "input": 0.15,
                "output": 0.60,
                "cacheRead": 0.075,
                "cacheWrite": 0.15,
            }
            if provider == "openai"
            else "free",
            "maxOutputTokens": {"default": 256, "cap": 256},
        }
    tenant = next(iter(base["tenants"].values()))
    tenant["models"] = list(base["models"])
    tenant["budget"] = {"limit": 0.25, "period": "monthly"}
    base["policies"]["default"]["guards"][1]["regions"] = {
        c: ["local", "us"] for c in base["dataClasses"]
    }
    secrets = (
        (seed / "fennas.env")
        .read_text()
        .replace("FENNAS_ADMIN_EDITS=file", "FENNAS_ADMIN_EDITS=off")
    )
    secrets += "\nOPENAI_API_KEY=" + vendor_key + "\n"
    credentials = {backend: {} for backend in ("openai", "local", "stub")}
    for backend, url, key in (
        ("openai", "https://api.openai.com/v1", vendor_key),
        ("local", "http://127.0.0.1:11434/v1", "ollama"),
        ("stub", "http://127.0.0.1:18081/v1", "stub"),
    ):
        credentials[backend]["direct"] = {"url": url, "key": key}
    containers = []
    for mode, port in (("sync", 18080), ("async", 18082)):
        folder = ROOT / mode
        folder.mkdir()
        config = copy.deepcopy(base)
        config["audit"]["mode"] = mode
        write_private(folder / "fennas.yaml", yaml.safe_dump(config, sort_keys=False))
        write_private(folder / "fennas.env", secrets)
        name = "fennas-bench-" + mode + "-" + uuid.uuid4().hex[:8]
        cid = docker(
            "run",
            "-d",
            "--name",
            name,
            "--label",
            "fennas.benchmark=true",
            "--restart=no",
            "-v",
            str(folder.resolve()) + ":/work",
            "-w",
            "/work",
            "--env-file",
            str((folder / "fennas.env").resolve()),
            "-e",
            "FENNAS_CONFIG=/work/fennas.yaml",
            "-e",
            "FENNAS_ADDRESS=0.0.0.0",
            "-p",
            f"127.0.0.1:{port}:8080",
            IMAGE,
        ).strip()
        if not re.fullmatch(r"[a-f0-9]{64}", cid):
            raise RuntimeError("Invalid Docker container identifier")
        containers.append({"id": cid, "name": name})
        (ROOT / "containers.json").write_text(json.dumps(containers))
        for endpoints in credentials.values():
            endpoints[mode] = {
                "url": f"http://127.0.0.1:{port}/v1",
                "key": tenant_key,
            }
    write_private(ROOT / "credentials.json", json.dumps(credentials))
    with httpx.Client(timeout=2, trust_env=False) as client:
        for port in (18080, 18082):
            for attempt in range(60):
                try:
                    response = client.get(f"http://127.0.0.1:{port}/")
                    if response.status_code < 500:
                        break
                except httpx.HTTPError:
                    pass
                time.sleep(1)
            else:
                raise RuntimeError("Gateway did not become ready")
    print("Isolated sync and async gateways ready on 127.0.0.1:18080 and :18082")


def cleanup():
    manifest = ROOT / "containers.json"
    if not manifest.exists():
        return
    # Only the full IDs saved by this provisioning run; never enumerate/delete deployments.
    for container in json.loads(manifest.read_text()):
        if not re.fullmatch(r"[a-f0-9]{64}", container["id"]) or not container[
            "name"
        ].startswith("fennas-bench-"):
            raise ValueError("Invalid benchmark manifest")
        docker("stop", "--time", "30", container["id"])
        docker("rm", container["id"])
    manifest.rename(ROOT / "containers-removed.json")
    print("Removed only the two benchmark containers; retained local spend ledger")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["start", "stop"])
    args = parser.parse_args()
    try:
        provision() if args.action == "start" else cleanup()
    except (RuntimeError, ValueError, OSError):
        parser.exit(
            1,
            "Provisioning failed; no secret diagnostics printed. Check Docker, ports and runtime state.\n",
        )
