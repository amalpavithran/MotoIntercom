# Ride diagnostics

On each participating phone, open **Settings → Ride diagnostics**, paste the
diagnostics upload URL and turn on **Allow automatic uploads**. The app only
checks for requests during an active Relay session. Manual uploads remain
available from the rider screen.

On the server, run the diagnostics receiver and tunnel from this checkout.
Then use these commands from the project directory.

```bash
python3 scripts/ride-collection.py start --hours 2
python3 scripts/ride-collection.py capture
python3 scripts/ride-collection.py status
python3 scripts/ride-collection.py stop
```

- `start` begins automatic collection. Participating phones check the server
  about every 30 seconds. They send a report after observing the start request,
  then about every five minutes while they remain connected to Relay.
- `capture` asks active, opted-in phones for a one-time report. The request
  expires after two minutes and also works while periodic collection is off.
- `stop` cancels both kinds of request. A running upload can finish if the
  receiver already accepted it.
- Reports use the existing bounded event history. During an outage, Relay
  continues operating and keeps its recent in-memory events. An extended
  outage can leave gaps in the uploaded timeline.

Control commands are local to the server. The public tunnel accepts report
uploads and serves read-only collection status behind the same secret URL.
