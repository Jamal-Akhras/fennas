"""Print the notes for a uniquely dated release in CHANGELOG.md."""

import re
import sys
from datetime import date
from pathlib import Path


def release_notes(changelog: str, version: str) -> str:
    lines = changelog.splitlines(keepends=True)
    heading = f"## [{version}]"
    matches = [index for index, line in enumerate(lines) if line.startswith(heading)]
    if len(matches) != 1:
        raise ValueError(f"expected exactly one {heading} entry, found {len(matches)}")

    start = matches[0]
    dated_heading = re.fullmatch(
        rf"{re.escape(heading)} - ([0-9]{{4}}-[0-9]{{2}}-[0-9]{{2}})",
        lines[start].rstrip(),
    )
    if dated_heading is None:
        raise ValueError(f"expected {heading} - YYYY-MM-DD")
    try:
        date.fromisoformat(dated_heading[1])
    except ValueError:
        raise ValueError(f"{heading} has an invalid date: {dated_heading[1]}") from None

    next_section = re.compile(r"^##(?:\s|$)|^\[[^]]+\]:[ \t]")
    section = []
    for line in lines[start + 1 :]:
        if next_section.match(line):
            break
        section.append(line)
    if not any(line.strip() and not line.lstrip().startswith("#") for line in section):
        raise ValueError(f"{heading} has no release notes")
    return "".join(section)


if __name__ == "__main__":
    try:
        changelog = Path("CHANGELOG.md").read_text(encoding="utf-8")
        sys.stdout.write(release_notes(changelog, sys.argv[1]))
    except ValueError as error:
        sys.exit(f"CHANGELOG.md: {error}")
