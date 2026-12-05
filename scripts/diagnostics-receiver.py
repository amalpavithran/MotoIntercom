#!/usr/bin/env python3
"""Receive manual MotoIntercom reports behind a temporary HTTPS tunnel."""

import argparse
import hmac
import json
import os
from pathlib import Path
import re
from http.server import BaseHTTPRequestHandler, HTTPServer
from uuid import uuid4

MAX_BYTES = 2 * 1024 * 1024
MAX_REPORTS = 1000


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--directory", type=Path, default=Path(".artifacts/diagnostics"))
    options = parser.parse_args()
    secret = os.environ.get("MOTOINTERCOM_DIAGNOSTICS_TOKEN", "")
    if not re.fullmatch(r"[a-f0-9]{32,64}", secret):
        parser.error("Set MOTOINTERCOM_DIAGNOSTICS_TOKEN to 32–64 random hex digits.")
    upload_path = f"/diagnostics/{secret}"
    os.umask(0o077)
    options.directory.mkdir(parents=True, exist_ok=True)

    class Receiver(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(8)

        def log_message(self, *_args):
            # Requests contain the upload capability in the path.
            pass

        def respond(self, status, payload):
            data = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_POST(self):
            if not hmac.compare_digest(self.path.encode(), upload_path.encode()):
                self.respond(404, {"error": "unknown endpoint"})
                return
            try:
                length = int(self.headers.get("Content-Length", "0"))
            except ValueError:
                length = 0
            if not 0 < length <= MAX_BYTES:
                self.respond(413, {"error": "invalid report size"})
                return
            if self.headers.get_content_type() != "application/json":
                self.respond(415, {"error": "expected JSON"})
                return
            try:
                raw = self.rfile.read(length)
                report = json.loads(raw)
                valid = (
                    len(raw) == length and isinstance(report, dict) and report.get("schema") == 1
                    and isinstance(report.get("events"), list) and len(report["events"]) <= 150
                )
            except (ValueError, RecursionError, TimeoutError):
                valid = False
            if not valid:
                self.respond(400, {"error": "invalid report"})
                return
            if sum(1 for _ in options.directory.glob("*.json")) >= MAX_REPORTS:
                self.respond(507, {"error": "receiver storage limit reached"})
                return
            report_id = uuid4().hex
            with (options.directory / f"{report_id}.json").open("xb") as file:
                file.write(raw)
            self.respond(201, {"reportId": report_id})

    with HTTPServer(("127.0.0.1", options.port), Receiver) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
