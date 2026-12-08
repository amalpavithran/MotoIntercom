#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

port="${MOTOINTERCOM_DIAGNOSTICS_PORT:-8765}"
export MOTOINTERCOM_DIAGNOSTICS_TOKEN="$(python3 -c 'import secrets; print(secrets.token_hex(24))')"
mkdir -p .artifacts
umask 077
log="$(mktemp .artifacts/cloudflared.XXXXXX)"
python3 scripts/diagnostics-receiver.py --port "$port" \
    --control-file "${MOTOINTERCOM_DIAGNOSTICS_CONTROL_FILE:-.artifacts/ride-collection.json}" &
receiver=$!
tunnel=""
trap 'kill "$receiver" ${tunnel:+"$tunnel"} 2>/dev/null || true' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

cloudflared tunnel --url "http://127.0.0.1:$port" >"$log" 2>&1 &
tunnel=$!
for ((attempt = 0; attempt < 45; attempt++)); do
    kill -0 "$receiver" "$tunnel"
    if url="$(grep -m1 -oE 'https://[a-z0-9-]+[.]trycloudflare[.]com' "$log")"; then
        printf '%s/diagnostics/%s\n' "$url" "$MOTOINTERCOM_DIAGNOSTICS_TOKEN"
        wait -n "$receiver" "$tunnel"
        exit
    fi
    sleep 1
done
printf 'Tunnel did not become ready. See %s\n' "$log" >&2
exit 1
