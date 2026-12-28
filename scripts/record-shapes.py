"""Relay a client's API calls and record their shape, never their content.

Usage: record-shapes.py <upstream base URL> <output.json> [port]
       record-shapes.py fixture <recording.json> <fixture.json>

Point a client at http://127.0.0.1:<port> (default 8099) instead of the
provider. Every request and answer passes through untouched. The output holds
each endpoint's header names, beta headers, query parameter names, and the
shape of each body: field names and value types. Only the values of "type",
"role" and "model" are kept, and schemas and tool arguments are not opened.

The fixture command keeps only the requests, as Fennas's tests replay them,
without the subscription login's beta.
"""

import http.client
import json
import re
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qsl, unquote, urlsplit

KEPT_VALUES = {"type", "role", "model"}
OPAQUE = {"input_schema", "parameters", "schema", "arguments", "classifier_context"}
LISTED_HEADERS = {"anthropic-beta", "anthropic-version", "openai-beta", "content-type", "accept"}
NOT_FORWARDED = {"host", "accept-encoding", "connection", "content-length", "transfer-encoding", "keep-alive"}
NOT_RETURNED = {"connection", "transfer-encoding", "keep-alive"}
HEADER_NAME = r"[!#$%&'*+.^_`|~0-9A-Za-z-]+"
# An origin-form request target, never an authority or an absolute URL.
ORIGIN_FORM = (
    r"/(?!/)(?:[A-Za-z0-9_.~!$&'()*+,;=:@/-]|%[0-9A-Fa-f]{2})*"
    r"(?:\?(?:[A-Za-z0-9_.~!$&'()*+,;=:@/?-]|%[0-9A-Fa-f]{2})*)?"
)

recording = {}
lock = threading.Lock()


def shape(value, key=None, parent=""):
    if (key in OPAQUE or key == "input" and parent.endswith("tool_use")) and isinstance(value, (dict, list)):
        return {"opaque": True}
    if isinstance(value, dict):
        kind = value["type"] if isinstance(value.get("type"), str) else ""
        fields = {name: shape(item, name, kind) for name, item in value.items()}
        return {"object:" + kind if kind else "object": fields}
    if isinstance(value, list):
        elements = {}
        for item in value:
            elements = merge(elements, shape(item))
        return {"array": elements}
    if isinstance(value, str):
        return {"string": [value] if key in KEPT_VALUES else True}
    if isinstance(value, bool):
        return {"boolean": True}
    if isinstance(value, (int, float)):
        return {"number": True}
    return {"null": True}


def merge(left, right):
    merged = dict(left)
    for kind, detail in right.items():
        if kind not in merged:
            merged[kind] = detail
        elif kind.startswith("object"):
            fields = dict(merged[kind])
            for name, field in detail.items():
                fields[name] = merge(fields.get(name, {}), field)
            merged[kind] = fields
        elif kind == "array":
            merged[kind] = merge(merged[kind], detail)
        elif isinstance(detail, list) and isinstance(merged[kind], list):
            merged[kind] = sorted(set(merged[kind]) | set(detail))
    return merged


def endpoint(method, path):
    return method + " " + re.sub(r"/(?=[^/]*\d)[^/]{12,}", "/{id}", path)


def listed(name, value):
    if name == "user-agent":
        return [value.split()[0]]
    if name in ("anthropic-beta", "openai-beta"):
        return [beta.strip() for beta in value.split(",") if beta.strip()]
    return [value]


class Recorder:
    def __init__(self, key, headers, query, body, content_type):
        self.key = key
        self.request = {
            "headers": {name: True for name in headers},
            "query": {name: True for name, _ in query},
            "body": {},
        }
        for name, value in headers.items():
            if name in LISTED_HEADERS or name == "user-agent":
                self.request["headers"][name] = listed(name, value)
        if body and "json" in content_type:
            self.request["body"] = shape(json.loads(body))
        self.answer = {"contentType": [], "body": {}, "events": {}}
        self.status = None
        self.pending = b""

    def answered(self, status, content_type):
        self.status = str(status)
        self.answer["contentType"] = [content_type.split(";")[0]]

    def chunk(self, data):
        self.pending += data
        if self.answer["contentType"] == ["text/event-stream"]:
            *lines, self.pending = self.pending.split(b"\n")
            for line in lines:
                self.event(line.strip())

    def event(self, line):
        if not line.startswith(b"data:"):
            return
        try:
            data = json.loads(line[5:])
        except ValueError:
            return
        name = data.get("type", "") if isinstance(data, dict) else ""
        self.answer["events"][name] = merge(self.answer["events"].get(name, {}), shape(data))

    def finish(self, output):
        if self.answer["contentType"] != ["text/event-stream"] and "json" in self.answer["contentType"][0]:
            try:
                self.answer["body"] = shape(json.loads(self.pending))
            except ValueError:
                pass
        with lock:
            entry = recording.setdefault(self.key, {"calls": 0, "request": {}, "answers": {}})
            entry["calls"] += 1
            entry["request"] = combine(entry["request"], self.request)
            entry["answers"][self.status] = combine(entry["answers"].get(self.status, {}), self.answer)
            with open(output, "w", encoding="utf-8", newline="\n") as file:
                json.dump(recording, file, indent=2, sort_keys=True)
                file.write("\n")


def combine(left, right):
    combined = dict(left)
    for part, value in right.items():
        old = combined.get(part)
        if part == "body":
            combined[part] = merge(old or {}, value)
        elif part == "events":
            events = dict(old or {})
            for name, event in value.items():
                events[name] = merge(events.get(name, {}), event)
            combined[part] = events
        elif isinstance(value, list):
            combined[part] = sorted(set(old or []) | set(value))
        else:
            fields = dict(old or {})
            for name, item in value.items():
                if isinstance(item, list) and isinstance(fields.get(name), list):
                    fields[name] = sorted(set(fields[name]) | set(item))
                elif name not in fields or isinstance(item, list):
                    fields[name] = item
            combined[part] = fields
    return combined


def handler(upstream, output):
    base = urlsplit(upstream)
    if base.scheme not in {"http", "https"} or not base.hostname:
        raise ValueError("upstream must be an HTTP or HTTPS base URL")

    class Relay(BaseHTTPRequestHandler):
        def relay(self):
            request_target = self.path
            if not re.fullmatch(ORIGIN_FORM, request_target):
                self.send_error(400, "Expected an origin-form request target")
                return
            target = urlsplit(request_target)
            decoded_path = unquote(target.path)
            if decoded_path.startswith("//") or "\\" in decoded_path or any(
                part in {".", ".."} for part in decoded_path.split("/")
            ):
                self.send_error(400, "Invalid upstream path")
                return
            length = int(self.headers.get("content-length") or 0)
            body = self.rfile.read(length) if length else b""
            headers = {name.lower(): value for name, value in self.headers.items()}
            recorder = Recorder(
                endpoint(self.command, target.path),
                {name: value for name, value in headers.items() if name not in NOT_FORWARDED},
                parse_qsl(target.query, keep_blank_values=True),
                body,
                headers.get("content-type", ""))
            connection = (http.client.HTTPSConnection if base.scheme == "https" else http.client.HTTPConnection)(
                base.netloc, timeout=600)
            forwarded = {name: value for name, value in self.headers.items() if name.lower() not in NOT_FORWARDED}
            forwarded["Host"] = base.netloc
            forwarded["Accept-Encoding"] = "identity"
            if body:
                forwarded["Content-Length"] = str(len(body))
            path = base.path.rstrip("/") + target.path + ("?" + target.query if target.query else "")
            connection.request(self.command, path, body=body or None, headers=forwarded)
            answer = connection.getresponse()
            recorder.answered(answer.status, answer.getheader("content-type", ""))
            self.send_response(answer.status)
            chunked = answer.getheader("transfer-encoding", "").lower() == "chunked"
            for name, value in answer.getheaders():
                if not re.fullmatch(HEADER_NAME, name):
                    continue
                if name.lower() in NOT_RETURNED or (chunked and name.lower() == "content-length"):
                    continue
                # The HTTP parser can retain line breaks from obsolete folded fields.
                name = name.replace("\r", "").replace("\n", "")
                value = value.replace("\r\n", "").replace("\r", " ").replace("\n", " ")
                self.send_header(name, value)
            self.send_header("Connection", "close")
            self.end_headers()
            while data := answer.read1(65536):
                recorder.chunk(data)
                self.wfile.write(data)
                self.wfile.flush()
            connection.close()
            recorder.finish(output)
            print(f"{recorder.key} {answer.status}", file=sys.stderr)

        do_GET = do_POST = do_PUT = do_DELETE = do_PATCH = relay

        def log_message(self, format, *args):
            pass

    return Relay


def closed(tree):
    found = {}
    for kind, detail in tree.items():
        if kind.startswith("object"):
            detail = {name: {"opaque": True} if name in OPAQUE else closed(field) for name, field in detail.items()}
        elif kind == "array":
            detail = closed(detail)
        found[kind] = detail
    return found


def fixture(source, output):
    with open(source, encoding="utf-8") as file:
        calls = json.load(file)
    requests = {}
    for key, call in calls.items():
        headers = dict(call["request"]["headers"])
        if isinstance(headers.get("anthropic-beta"), list):
            headers["anthropic-beta"] = [beta for beta in headers["anthropic-beta"] if not beta.startswith("oauth-")]
        requests[key] = {"headers": headers, "query": call["request"]["query"], "body": closed(call["request"]["body"])}
    with open(output, "w", encoding="utf-8", newline="\n") as file:
        json.dump(requests, file, indent=2, sort_keys=True)
        file.write("\n")


def main(upstream, output, port="8099"):
    relay = handler(upstream, output)
    with open(output, "w", encoding="utf-8") as file:
        file.write("{}\n")
    server = ThreadingHTTPServer(("127.0.0.1", int(port)), relay)
    print(f"relaying http://127.0.0.1:{port} to {upstream}, recording to {output}", file=sys.stderr)
    server.serve_forever()


if __name__ == "__main__":
    if len(sys.argv) == 4 and sys.argv[1] == "fixture":
        fixture(*sys.argv[2:])
    elif len(sys.argv) in (3, 4):
        main(*sys.argv[1:])
    else:
        sys.exit(__doc__)
