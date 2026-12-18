"""Convert Betterleaks' rule file into Fennas's secret rules.

Usage: update-secret-rules.py <betterleaks.toml> <source commit> <output.tsv>

Prints a report in markdown on standard output.
"""

import datetime
import pathlib
import re
import subprocess
import sys
import tempfile
import tomllib

ENTROPY = re.compile(r'^entropy\(finding\["secret"\]\)\s*(<=|<)\s*([0-9.]+)$')
TOKEN_RATIO = re.compile(r'^tokenRatio\(finding\["secret"\]\)\s*>=\s*[0-9.]+$')
PATHS = re.compile(r'^matchesAny\(attributes\["path"\],', re.S)
EXCEPTIONS = re.compile(r'^matchesAny\(finding\["secret"\],\s*\[(.*)\]\s*\)$', re.S)
STRING = re.compile(r'`([^`]*)`|"((?:[^"\\]|\\.)*)"')
COUNTS = re.compile(r"\{\d+(,\d*)?\}")
GOOGLE_KEY_LITERAL = re.compile(r"AIza[A-Za-z0-9_-]{35}")
LITERAL_ESCAPES = set(r".-/+$*?()[]{}|^\:=_#&~!@%,;'\"<> ")
POSIX = {
    "alnum": r"\p{Alnum}",
    "alpha": r"\p{Alpha}",
    "digit": r"\p{Digit}",
    "lower": r"\p{Lower}",
    "upper": r"\p{Upper}",
    "xdigit": r"\p{XDigit}",
    "punct": r"\p{Punct}",
    "word": r"\w",
    "space": r"\t\n\x0B\f\r ",
}
REASONS = (
    "no pattern",
    "matches a file path",
    "not a secret on its own",
    "generic",
    "no keywords",
    "filter",
    "does not translate",
    "no fixed start",
    "does not compile",
    "matches empty text",
    "slow",
)
MINIMUM_START = 3
MOST_STARTS = 64


class Unsupported(Exception):
    pass


def split_or(expression):
    parts, depth, current, quote, i = [], 0, "", None, 0
    while i < len(expression):
        c = expression[i]
        if quote:
            if c == "\\" and quote != "`":
                current += expression[i : i + 2]
                i += 2
                continue
            if c == quote:
                quote = None
        elif c in "\"`'":
            quote = c
        elif c in "([{":
            depth += 1
        elif c in ")]}":
            depth -= 1
        elif depth == 0 and expression.startswith("||", i):
            parts.append(current.strip())
            current = ""
            i += 2
            continue
        current += c
        i += 1
    parts.append(current.strip())
    return [part for part in parts if part]


def read_filter(text):
    lines = [line for line in text.splitlines() if not line.strip().startswith("//")]
    entropy, exceptions, token_ratio = "", [], False
    for term in split_or("\n".join(lines).strip()):
        match = ENTROPY.match(term)
        if match and not entropy:
            entropy = (">" if match.group(1) == "<=" else ">=") + match.group(2)
        elif TOKEN_RATIO.match(term):
            token_ratio = True
        elif PATHS.match(term):
            continue
        elif EXCEPTIONS.match(term):
            for raw, quoted in STRING.findall(EXCEPTIONS.match(term).group(1)):
                exceptions.append(raw or bytes(quoted, "utf-8").decode("unicode_escape"))
        else:
            raise Unsupported("filter: " + term[:60].replace("\n", " "))
    return entropy, exceptions, token_ratio


def translate(pattern, value_group=0):
    if any(c in pattern for c in "\t\r\n"):
        raise Unsupported("tab or line break")
    out, i, in_class, class_start, groups, n = [], 0, False, False, 0, len(pattern)
    while i < n:
        c = pattern[i]
        if c == "\\":
            if i + 1 >= n:
                raise Unsupported("trailing backslash")
            e = pattern[i + 1]
            if e == "s":
                out.append(r"\t\n\f\r " if in_class else r"[\t\n\f\r ]")
            elif e == "S":
                out.append(r"[^\t\n\f\r ]")
            elif e == "v":
                out.append(r"\x0B")
            elif e in "dDwWbBAzfnrt":
                out.append("\\" + e)
            elif e == "x":
                match = re.match(r"\\x(\{[0-9A-Fa-f]+\}|[0-9A-Fa-f]{2})", pattern[i:])
                if not match:
                    raise Unsupported("bad \\x")
                out.append(match.group(0))
                i += len(match.group(0))
                class_start = False
                continue
            elif e in "pP":
                match = re.match(r"\\[pP](\{[A-Z][a-z]?\}|[A-Z])", pattern[i:])
                if not match:
                    raise Unsupported("bad \\p")
                out.append(match.group(0))
                i += len(match.group(0))
                class_start = False
                continue
            elif e in LITERAL_ESCAPES:
                out.append("\\" + e)
            else:
                raise Unsupported("escape \\" + e)
            class_start = False
            i += 2
            continue
        if in_class:
            if pattern.startswith("[:", i):
                match = re.match(r"\[:(\^?)([a-z]+):\]", pattern[i:])
                if not match or match.group(1) or match.group(2) not in POSIX:
                    raise Unsupported("posix class")
                out.append(POSIX[match.group(2)])
                i += len(match.group(0))
                class_start = False
                continue
            if c == "]" and not class_start:
                in_class = False
                out.append(c)
            elif c in "[&":
                out.append("\\" + c)
            else:
                out.append(c)
            class_start = False
            i += 1
            continue
        if c == "[":
            in_class = True
            class_start = True
            out.append(c)
            i += 1
            if i < n and pattern[i] == "^":
                out.append("^")
                i += 1
            if i < n and pattern[i] == "]":
                out.append(r"\]")
                i += 1
                class_start = False
            continue
        if c == "{" and not COUNTS.match(pattern[i:]):
            out.append(r"\{")
        elif c == "}" and not re.search(r"\{\d+(,\d*)?$", "".join(out)):
            out.append(r"\}")
        elif c == "$":
            out.append(r"\z")
        elif c == "(" and pattern.startswith("(?", i):
            match = re.match(r"\(\?P?<[A-Za-z0-9_]+>", pattern[i:])
            if match:
                groups += 1
                out.append("(" if groups == value_group or not value_group else "(?:")
                i += len(match.group(0))
                continue
            match = re.match(r"\(\?([a-zA-Z]*)(?:-([a-zA-Z]*))?([:)])", pattern[i:])
            if not match or set((match.group(1) or "") + (match.group(2) or "")) - set("is"):
                raise Unsupported("group syntax")
            out.append(match.group(0))
            i += len(match.group(0))
            continue
        elif c == "(":
            groups += 1
            out.append("(" if groups == value_group or not value_group else "(?:")
        else:
            out.append(c)
        i += 1
    if in_class:
        raise Unsupported("unclosed class")
    return "(?d)" + "".join(out)


def group_start(pattern, group):
    count, i, in_class = 0, 0, False
    while i < len(pattern):
        c = pattern[i]
        if c == "\\":
            i += 2
            continue
        if in_class:
            if c == "]":
                in_class = False
        elif c == "[":
            in_class = True
            if pattern.startswith("[]", i) or pattern.startswith("[^]", i):
                i += 2
        elif c == "(":
            named = re.match(r"\(\?P?<[A-Za-z0-9_]+>", pattern[i:])
            if named or not pattern.startswith("(?", i):
                count += 1
                if count == group:
                    return i + (len(named.group(0)) if named else 1)
        i += 1
    return None


def split_group(pattern, start):
    depth, i, in_class, alternatives, current = 0, start, False, [], start
    while i < len(pattern):
        c = pattern[i]
        if c == "\\":
            i += 2
            continue
        if in_class:
            if c == "]":
                in_class = False
        elif c == "[":
            in_class = True
        elif c == "(":
            depth += 1
        elif c == ")":
            if depth == 0:
                alternatives.append(pattern[current:i])
                return i, alternatives
            depth -= 1
        elif c == "|" and depth == 0:
            alternatives.append(pattern[current:i])
            current = i + 1
        i += 1
    return None, alternatives


def literal_prefixes(pattern, i):
    prefixes = [""]
    while i < len(pattern):
        c = pattern[i]
        if pattern.startswith(r"\b", i):
            i += 2
            continue
        if c == "^":
            i += 1
            continue
        flags = re.match(r"\(\?-?[is]+\)", pattern[i:])
        if flags:
            i += len(flags.group(0))
            continue
        if c == "\\" and i + 1 < len(pattern) and pattern[i + 1] in LITERAL_ESCAPES:
            piece, width = pattern[i + 1], 2
        elif c.isalnum() or c in "_-:=~/%!@#,;'\"<> ":
            piece, width = c, 1
        elif c == "(":
            opening = re.match(r"\(\?(?:-?[is]*):|\(\?P?<[A-Za-z0-9_]+>|\(", pattern[i:])
            body = i + len(opening.group(0))
            end, alternatives = split_group(pattern, body)
            if end is None:
                break
            options, complete = [], True
            for alternative in alternatives:
                found, done = literal_prefixes(alternative, 0)
                options.extend(found)
                complete = complete and done
            if pattern[end + 1 : end + 2] in ("?", "*") or pattern.startswith("{0", end + 1):
                return prefixes, False
            prefixes = [p + o for p in prefixes for o in options]
            if len(prefixes) > MOST_STARTS:
                return [""], False
            if not complete:
                return prefixes, False
            i = end + 1
            continue
        else:
            return prefixes, False
        following = pattern[i + width : i + width + 1]
        if following in ("?", "*") or pattern.startswith("{0", i + width):
            return prefixes, False
        prefixes = [p + piece for p in prefixes]
        if following in ("+", "{"):
            return prefixes, False
        i += width
    return prefixes, True


def fixed_starts(pattern, group):
    start = group_start(pattern, group or 1) or 0
    body = pattern[start:]
    alternatives = [body] if start else split_group(body + ")", 0)[1]
    starts = []
    for alternative in alternatives:
        starts.extend(literal_prefixes(alternative, 0)[0])
    return sorted(set(starts))


def source_rule(rule):
    pattern = rule.get("regex", "")
    if not pattern:
        return "no pattern"
    if rule.get("path"):
        return "matches a file path"
    if rule.get("skipReport"):
        return "not a secret on its own"
    if rule["id"].startswith("generic-") or rule.get("specificity", 0) < 0:
        return "generic"
    if not rule.get("keywords"):
        return "no keywords"
    return None


def rows(rules):
    kept, dropped, token_ratio = [], {}, []
    for rule in rules:
        reason = source_rule(rule)
        if reason:
            dropped.setdefault(reason, []).append(rule["id"])
            continue
        try:
            reason = "filter"
            entropy, exceptions, ratio = read_filter(rule.get("filter", ""))
            reason = "does not translate"
            group = rule.get("valueGroup", 0)
            pattern = translate(rule["regex"], group)
            # Never bundle or exempt literal Google API keys from upstream allowlists.
            exceptions = [translate(exception) for exception in exceptions if not GOOGLE_KEY_LITERAL.search(exception)]
            reason = "no fixed start"
            starts = fixed_starts(rule["regex"], group)
            if min(len(start) for start in starts) < MINIMUM_START:
                raise Unsupported("start too short")
        except Unsupported:
            dropped.setdefault(reason, []).append(rule["id"])
            continue
        keywords = [keyword.lower() for keyword in rule["keywords"]]
        if any(c in rule["id"] + "".join(keywords) for c in "\t,\r\n"):
            raise ValueError(f"unexpected characters in {rule['id']}")
        kept.append(
            {
                "id": rule["id"],
                "keywords": keywords,
                "entropy": entropy,
                "pattern": pattern,
                "exceptions": exceptions,
                "starts": starts,
            }
        )
        if ratio:
            token_ratio.append(rule["id"])
    return kept, dropped, token_ratio


def check(kept):
    with tempfile.TemporaryDirectory() as folder:
        candidates = pathlib.Path(folder) / "candidates.tsv"
        with open(candidates, "w", encoding="utf-8", newline="\n") as file:
            for rule in kept:
                starts = "\u0001".join(rule["starts"][:3])
                file.write(f"{rule['id']}\t{rule['pattern']}\t{starts}\n")
                for exception in rule["exceptions"]:
                    file.write(f"{rule['id']}!\t{exception}\t\n")
        checker = pathlib.Path(__file__).with_name("CheckSecretRules.java")
        result = subprocess.run(["java", str(checker), str(candidates)], capture_output=True, text=True, check=True)
    failed = {}
    for line in result.stdout.splitlines():
        rule_id, reason = line.split("\t", 1)
        failed[rule_id.rstrip("!")] = reason.split(":")[0]
    notes = [line.split("\t") for line in result.stderr.splitlines() if "\t" in line]
    summary = [line for line in result.stderr.splitlines() if "\t" not in line]
    return failed, notes, summary[-1] if summary else ""


def report(commit, written, dropped, token_ratio, near, timing):
    lines = [f"# Secret rules from Betterleaks {commit}", "", f"{written} rules written", ""]
    for reason in REASONS:
        ids = dropped.get(reason, [])
        lines += [f"## Left out: {reason} ({len(ids)})", "", ", ".join(ids), ""]
    lines += ["## Token-ratio filter not applied", "", ", ".join(token_ratio), ""]
    lines += ["## Near the limit", "", ", ".join(f"{rule_id} ({measure})" for rule_id, measure in near), ""]
    lines += ["## Timing", "", timing, ""]
    return "\n".join(lines)


def main(source, commit, output):
    with open(source, "rb") as file:
        rules = tomllib.load(file)["rules"]
    kept, dropped, token_ratio = rows(rules)
    failed, notes, timing = check(kept)
    for rule_id, reason in failed.items():
        dropped.setdefault(reason, []).append(rule_id)
    final = sorted((rule for rule in kept if rule["id"] not in failed), key=lambda rule: rule["id"])
    if not final:
        raise SystemExit("no rule survives")
    today = datetime.date.today().isoformat()
    lines = [f"# betterleaks {today} {commit}"]
    for rule in final:
        keywords = ",".join(rule["keywords"])
        lines.append("\t".join(["rule", rule["id"], keywords, rule["entropy"], rule["pattern"]]))
        lines += ["\t".join(["unless", rule["id"], exception]) for exception in rule["exceptions"]]
    with open(output, "w", encoding="utf-8", newline="\n") as file:
        file.write("\n".join(lines) + "\n")
    kept_ids = {rule["id"] for rule in final}
    token_ratio = [rule_id for rule_id in token_ratio if rule_id in kept_ids]
    near = [(rule_id, note.split(": ")[1]) for rule_id, note in notes]
    print(report(commit, len(final), dropped, token_ratio, near, timing))


if __name__ == "__main__":
    main(*sys.argv[1:])
