import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Thread
from typing import ClassVar

import fennas


class Gateway(BaseHTTPRequestHandler):
    requests: ClassVar[list[str]] = []

    def do_GET(self) -> None:
        self.requests.append(self.path)
        assert self.headers["X-Fennas-Data-Class"] == "public"
        if self.path == "/v1/models":
            assert self.headers["Authorization"] == "Bearer test-key"
            payload = {"object": "list", "data": []}
        else:
            assert self.path == "/anthropic/v1/models"
            assert (
                self.headers["Authorization"] == "Bearer test-key"
                or self.headers["X-Api-Key"] == "test-key"
            )
            payload = {"data": [], "has_more": False, "first_id": None, "last_id": None}
        body = json.dumps(payload).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("X-Fennas-Trace-Id", "test-trace")
        self.end_headers()
        self.wfile.write(body)


os.environ["no_proxy"] = "127.0.0.1"
with ThreadingHTTPServer(("127.0.0.1", 0), Gateway) as gateway:
    server = Thread(target=gateway.serve_forever)
    server.start()
    try:
        for factory in (fennas.openai, fennas.anthropic):
            with factory(
                base_url=f"http://127.0.0.1:{gateway.server_port}/",
                api_key="test-key",
                data_class="public",
                max_retries=0,
                timeout=5,
            ) as client:
                response = client.models.with_raw_response.list()
                assert response.parse().data == []
                assert fennas.receipt(response).trace_id == "test-trace"
        assert Gateway.requests == ["/v1/models", "/anthropic/v1/models"]
    finally:
        gateway.shutdown()
        server.join()
