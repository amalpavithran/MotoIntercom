#!/usr/bin/env python3
"""Receive MotoIntercom reports and expose read-only ride collection control."""

import argparse
import hmac
import json
import os
from pathlib import Path
import re
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from uuid import uuid4
from threading import Lock
import time

MAX_BYTES = 2 * 1024 * 1024
MAX_REPORTS = 1000


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--directory", type=Path, default=Path(".artifacts/diagnostics"))
    parser.add_argument("--control-file", type=Path, default=Path(".artifacts/ride-collection.json"))
    options = parser.parse_args()
    secret = os.environ.get("MOTOINTERCOM_DIAGNOSTICS_TOKEN", "")
    if not re.fullmatch(r"[a-f0-9]{32,64}", secret):
        parser.error("Set MOTOINTERCOM_DIAGNOSTICS_TOKEN to 32–64 random hex digits.")
    upload_path = f"/diagnostics/{secret}"
    os.umask(0o077)
    options.directory.mkdir(parents=True, exist_ok=True)

    write_lock = Lock()

    def control_state():
        try:
            state = json.loads(options.control_file.read_text())
            now = time.time()
            return {
                kind: command["id"]
                for kind in ("ride", "capture")
                if isinstance(command := state.get(kind), dict)
                and isinstance(command.get("id"), str)
                and re.fullmatch(r"[a-f0-9]{32}", command["id"])
                and isinstance(command.get("until"), (int, float))
                and command["until"] > now
            }
        except (OSError, ValueError, AttributeError):
            return {}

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
            self.send_header("Cache-Control", "no-store")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)

        def do_GET(self):
            if hmac.compare_digest(self.path.encode(), (upload_path + "/control").encode()):
                self.respond(200, control_state())
            else:
                self.respond(404, {"error": "unknown endpoint"})

        def do_POST(self):
            if not hmac.compare_digest(self.path.encode(), upload_path.encode()):
                self.respond(404, {"error": "unknown endpoint"})
                return
            requested = self.headers.get("X-Relay-Collection")
            if requested is not None and requested not in control_state().values():
                self.respond(403, {"error": "collection inactive"})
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
            if requested is not None and requested not in control_state().values():
                self.respond(403, {"error": "collection inactive"})
                return
            with write_lock:
                report_id = None
                if sum(1 for _ in options.directory.glob("*.json")) < MAX_REPORTS:
                    report_id = uuid4().hex
                    with (options.directory / f"{report_id}.json").open("xb") as file:
                        file.write(raw)
            if report_id is None:
                self.respond(507, {"error": "receiver storage limit reached"})
            else:
                self.respond(201, {"reportId": report_id})

    with ThreadingHTTPServer(("127.0.0.1", options.port), Receiver) as server:
        server.serve_forever()


if __name__ == "__main__":
    main()
