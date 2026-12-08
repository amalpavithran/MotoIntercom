#!/usr/bin/env python3
"""Control automatic Relay diagnostics from the server hosting the receiver."""

import argparse
import json
import os
from pathlib import Path
import tempfile
import time
from uuid import uuid4

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--control-file", type=Path, default=Path(__file__).resolve().parents[1] / ".artifacts/ride-collection.json")
parser.add_argument("action", choices=("start", "capture", "stop", "status"))
parser.add_argument("--hours", type=float, default=8, help="Duration of periodic collection, up to 24 hours")
options = parser.parse_args()
if not 0 < options.hours <= 24:
    parser.error("--hours must be greater than 0 and at most 24")

path = options.control_file
now = time.time()
try:
    state = json.loads(path.read_text())
    state = {key: value for key, value in state.items() if value["until"] > now}
except (OSError, ValueError, TypeError, KeyError, AttributeError):
    state = {}

if options.action == "start":
    state["ride"] = {"id": uuid4().hex, "until": now + options.hours * 3600}
elif options.action == "capture":
    state["capture"] = {"id": uuid4().hex, "until": now + 120}
elif options.action == "stop":
    state = {}

if options.action != "status":
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as output:
        json.dump(state, output)
    os.replace(output.name, path)

for name, label in (("ride", "Periodic collection"), ("capture", "One-time capture")):
    remaining = max(0, round(state[name]["until"] - now)) if name in state else 0
    print(f"{label} is active for another {remaining} seconds." if remaining else f"{label} is off.")
