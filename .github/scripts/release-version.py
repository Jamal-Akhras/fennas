"""Check the version shared by the gateway, Maven modules and client packages."""

import json
import sys
import tomllib
from pathlib import Path
from xml.etree import ElementTree


def check_versions() -> str:
    project = ElementTree.parse("pom.xml")
    version = project.findtext("{*}version")
    if not version:
        sys.exit("pom.xml: missing project version")

    def require(label: str, actual: str | None) -> None:
        if actual != version:
            sys.exit(f"{label}: expected {version}, found {actual}")

    for module in project.findall("{*}modules/{*}module"):
        path = Path(module.text.strip()) / "pom.xml"
        child = ElementTree.parse(path)
        require(f"{path} parent", child.findtext("{*}parent/{*}version"))
        require(str(path), child.findtext("{*}version", version))

    python = Path("clients/python/pyproject.toml")
    require(str(python), tomllib.loads(python.read_text(encoding="utf-8"))["project"]["version"])
    npm = Path("clients/typescript/package.json")
    require(str(npm), json.loads(npm.read_text(encoding="utf-8"))["version"])
    lockfile = npm.with_name("package-lock.json")
    lock = json.loads(lockfile.read_text(encoding="utf-8"))
    require(str(lockfile), lock["version"])
    require(f"{lockfile} root package", lock["packages"][""]["version"])
    return version


if __name__ == "__main__":
    version = check_versions()
    if len(sys.argv) > 1:
        tag = sys.argv[1]
        if tag != f"v{version}" or version.endswith("-SNAPSHOT"):
            sys.exit(f"Tag {tag} is not a release of project version {version}")
    print(version)
