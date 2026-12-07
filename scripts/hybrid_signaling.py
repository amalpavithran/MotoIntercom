#!/usr/bin/env python3
"""Small HTTPS-proxy-ready rendezvous service for MotoIntercom Relay."""
import json
import os
import re
import threading
import time
import urllib.request
from collections import deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

ROOM = re.compile(r"[A-Za-z0-9_-]{43}")
ID = re.compile(r"[0-9a-f]{32}")
ALLOWED = set(os.getenv("RELAY_ALLOWED_ROOMS", "").split())
LOCK = threading.Lock()
ROOMS = {}
ICE = {}


def ice_servers(room):
    now = time.monotonic()
    with LOCK:
        cached = ICE.get(room)
        if cached and cached[0] > now:
            return cached[1]
    servers = [{"urls": ["stun:stun.cloudflare.com:3478"]}]
    key = os.getenv("RELAY_TURN_KEY_ID")
    token = os.getenv("RELAY_TURN_API_TOKEN")
    if room in ALLOWED and key and token:
        request = urllib.request.Request(
            f"https://rtc.live.cloudflare.com/v1/turn/keys/{key}/credentials/generate-ice-servers",
            data=b'{"ttl":3600}',
            headers={
                "Authorization": f"Bearer {token}",
                "Content-Type": "application/json",
                "User-Agent": "MotoIntercom-Relay/1",
            },
        )
        try:
            with urllib.request.urlopen(request, timeout=4) as response:
                extra = json.load(response)["iceServers"]
                servers.extend(extra if isinstance(extra, list) else [extra])
        except (OSError, ValueError, KeyError):
            return servers
    with LOCK:
        ICE[room] = now + 2700, servers
    return servers


class Handler(BaseHTTPRequestHandler):
    def setup(self):
        super().setup()
        self.connection.settimeout(8)

    def log_message(self, *_args):
        pass

    def reply(self, code, payload):
        body = json.dumps(payload, separators=(",", ":")).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        room = self.headers.get("Authorization", "").removeprefix("Bearer ")
        if not ROOM.fullmatch(room) or (ALLOWED and room not in ALLOWED):
            return self.reply(403, {})
        if self.path != "/v1/hybrid":
            return self.reply(404, {})
        try:
            size = int(self.headers.get("Content-Length", "0"))
            if not 0 < size <= 131072:
                return self.reply(413, {})
            body = json.loads(self.rfile.read(size))
            rider = body["id"]
            node = body["node"]
            signals = body.get("signals", [])
            if not ID.fullmatch(rider) or type(node) is not int or not -(2**31) <= node < 2**31:
                raise ValueError
            if not isinstance(signals, list) or len(signals) > 16:
                raise ValueError
            for signal in signals:
                if not ID.fullmatch(signal["to"]) or signal["type"] not in ("offer", "answer"):
                    raise ValueError
                if not ID.fullmatch(signal["call"]) or not isinstance(signal["sdp"], str) or len(signal["sdp"]) > 24000:
                    raise ValueError
        except (KeyError, ValueError, TypeError, AttributeError):
            return self.reply(400, {})
        now = time.monotonic()
        with LOCK:
            for name, peers in list(ROOMS.items()):
                for ident in [ident for ident, entry in peers.items() if now - entry[0] > 12]:
                    del peers[ident]
                if not peers:
                    del ROOMS[name]
                    ICE.pop(name, None)
            if room not in ROOMS and len(ROOMS) >= 64:
                return self.reply(429, {})
            peers = ROOMS.setdefault(room, {})
            if rider not in peers and len(peers) >= 8:
                return self.reply(429, {})
            inbox = peers[rider][2] if rider in peers else deque(maxlen=32)
            peers[rider] = now, node, inbox
            for signal in signals:
                target = peers.get(signal["to"])
                if target:
                    target[2].append({**signal, "from": rider})
            result = {"peers": [{"id": ident, "node": entry[1]} for ident, entry in peers.items() if ident != rider],
                      "signals": list(inbox)}
            inbox.clear()
        if body.get("ice") is True:
            result["ice"] = ice_servers(room)
        return self.reply(200, result)


if __name__ == "__main__":
    if not ALLOWED and os.getenv("RELAY_TEST_OPEN") != "1":
        raise SystemExit("Set RELAY_ALLOWED_ROOMS to the room tokens allowed to use this service.")
    ThreadingHTTPServer(("127.0.0.1", int(os.getenv("RELAY_SIGNAL_PORT", "8792"))), Handler).serve_forever()
