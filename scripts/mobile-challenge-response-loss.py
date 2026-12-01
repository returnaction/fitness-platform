"""Loopback-only test relay: lose the first accepted POST reply from a disposable 022 Gateway."""
import argparse
from http.client import HTTPConnection
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from threading import Lock


class GatewayRelay(BaseHTTPRequestHandler):
    def log_message(self, *_):
        pass  # The test only reports method, route and publication status.

    def forward(self):
        upstream = HTTPConnection("127.0.0.1", self.server.gateway_port, timeout=30)
        try:
            headers = {name: self.headers[name] for name in
                       ("Authorization", "Idempotency-Key", "Content-Type", "Accept")
                       if name in self.headers}
            body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
            upstream.request(self.command, self.path, body, headers)
            reply = upstream.getresponse()
            data = reply.read()
            if self.command == "POST" and self.path == "/api/v1/challenges":
                with self.server.lock:
                    if self.server.drop_next and reply.status in (201, 202):
                        self.server.drop_next = False
                        print(f"Dropped accepted publication reply {reply.status}", flush=True)
                        self.close_connection = True
                        return
                print(f"Forwarded publication reply {reply.status}", flush=True)
            self.send_response(reply.status)
            for name in ("Content-Type", "Retry-After", "X-Request-Id"):
                if value := reply.getheader(name):
                    self.send_header(name, value)
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
        finally:
            upstream.close()

    do_GET = do_POST = forward


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("gateway_port", type=int)
    args = parser.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", 0), GatewayRelay) as server:
        server.gateway_port = args.gateway_port
        server.lock = Lock()
        server.drop_next = True
        print(f"Device relay port: {server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass
