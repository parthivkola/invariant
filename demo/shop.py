"""A tiny shop API that listens only on this machine."""
import argparse
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import time
from uuid import uuid4


def handler_for(scenario):
    class Shop(BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == "/health":
                body = {"service": "lamp-shop"}
                if scenario != "breaking":
                    body["active"] = True
            elif self.path == "/products/desk-lamp":
                body = {"sku": "desk-lamp", "priceCents": 2599 if scenario == "warning" else 2499}
            elif self.path == "/orders/demo-100":
                # This field changes on every call. The fixture explicitly ignores it.
                body = {"id": "demo-100", "status": "shipped", "requestId": uuid4().hex}
            else:
                self.send_error(404)
                return

            if scenario == "slow":
                time.sleep(0.18)
            payload = json.dumps(body).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)

    return Shop


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario", choices=["clean", "breaking", "warning", "slow"])
    parser.add_argument("--port", type=int, required=True)
    args = parser.parse_args()
    with ThreadingHTTPServer(("127.0.0.1", args.port), handler_for(args.scenario)) as server:
        print(f"{args.scenario} shop listening at http://127.0.0.1:{server.server_port}", flush=True)
        try:
            server.serve_forever()
        except KeyboardInterrupt:
            pass


if __name__ == "__main__":
    main()
