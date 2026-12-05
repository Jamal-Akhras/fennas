"""Loopback-only fixed provider: 10 ms prefill, four text events, 2 ms between events."""

import json
import socket
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PARTS = [
    "A reliable API ",
    "validates input, ",
    "tracks errors, ",
    "and measures latency.",
]
USAGE = {"prompt_tokens": 32, "completion_tokens": 16, "total_tokens": 48}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def setup(self):
        super().setup()
        self.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)

    def log_message(self, *_):
        pass

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        if self.path != "/v1/chat/completions" or not 0 < length <= 1_048_576:
            self.send_error(400)
            return
        payload = json.loads(self.rfile.read(length))
        time.sleep(0.010)
        common = {"id": "stub-completion", "model": "stub", "created": 0}
        if payload.get("stream"):
            self.send_response(200)
            self.send_header("Content-Type", "text/event-stream")
            self.send_header("Transfer-Encoding", "chunked")
            self.end_headers()

            def emit(body):
                data = (
                    "data: "
                    + (body if isinstance(body, str) else json.dumps(body))
                    + "\n\n"
                ).encode()
                self.wfile.write(f"{len(data):x}\r\n".encode() + data + b"\r\n")
                self.wfile.flush()

            emit(
                {
                    **common,
                    "object": "chat.completion.chunk",
                    "choices": [{"index": 0, "delta": {"role": "assistant"}}],
                }
            )
            for part in PARTS:
                emit(
                    {
                        **common,
                        "object": "chat.completion.chunk",
                        "choices": [{"index": 0, "delta": {"content": part}}],
                    }
                )
                time.sleep(0.002)
            emit(
                {
                    **common,
                    "choices": [{"index": 0, "delta": {}, "finish_reason": "stop"}],
                }
            )
            emit({**common, "choices": [], "usage": USAGE})
            emit("[DONE]")
            self.wfile.write(b"0\r\n\r\n")
            self.wfile.flush()
        else:
            data = json.dumps(
                {
                    **common,
                    "object": "chat.completion",
                    "choices": [
                        {
                            "index": 0,
                            "message": {"role": "assistant", "content": "".join(PARTS)},
                            "finish_reason": "stop",
                        }
                    ],
                    "usage": USAGE,
                }
            ).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)


if __name__ == "__main__":
    print("Fixed provider ready on 127.0.0.1:18081", flush=True)
    ThreadingHTTPServer(("127.0.0.1", 18081), Handler).serve_forever()
