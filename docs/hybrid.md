# Hybrid intercom

In **Hybrid**, phones use authenticated WebRTC data links for Relay voice and keep
their Bluetooth mesh linked in standby. Relay probes each link every 500 ms,
with at most one ping outstanding per link. A reachable Bluetooth route can
carry voice when an internet link stalls. When a Bluetooth-only rider has more
than one way into the same connected data group, the router selects one bridge
into that group. That rider's voice fans out over WebRTC from the bridge.

WebRTC uses an internet-capable Android network, including mobile data when
available. It can connect directly or use an encrypted TURN path when the
networks prevent a direct connection. Enable mobile data and switch off the
shared hotspot to compare Hybrid against Bluetooth Mesh at the same bitrate.
Pair each helmet to its rider's phone as usual.

## Set up signaling

1. With your Relay group active, open **Settings → Hybrid** and tap
   **Copy signaling room token**. Add that token to the signaling server's allowlist. It admits users
   to the rendezvous room without giving the server the group's voice key.
2. Run `scripts/hybrid_signaling.py` behind a public HTTPS reverse proxy.
   Configure `RELAY_ALLOWED_ROOMS` as a space-separated list of room tokens.
   By default the service listens only on `127.0.0.1:8792`. Forward
   `POST /v1/hybrid` to that listener with the Authorization header intact.
3. To enable Cloudflare TURN, add `RELAY_TURN_KEY_ID` and `RELAY_TURN_API_TOKEN`
   to the server's private environment. The service obtains expiring TURN
   credentials for admitted rooms. Keep the API token on the server.
4. In each app, enter the same HTTPS signaling base URL in **Settings → Hybrid**.
   Return to the main screen, select **Hybrid**, and tap **Connect**.
   Already connected Internet peers can keep talking during a signaling
   interruption. The mesh can still carry voice while internet links are
   down or being negotiated.

The signaling service exchanges SDP and presence in memory. Voice travels
between phone connections over WebRTC, via TURN when needed, and uses Relay's
own group-authenticated encryption as well.

[Cloudflare TURN credential setup](https://developers.cloudflare.com/realtime/turn/generate-credentials/)
