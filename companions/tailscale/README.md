# winghand-tailscale

Gives Winghand a public HTTPS address through the user's own Tailscale account, with no server of their own.
It embeds [tsnet](https://pkg.go.dev/tailscale.com/tsnet), joins the user's tailnet, listens with Tailscale
Funnel on `:443` and forwards every request unchanged to Winghand's loopback-only endpoint. Winghand authenticates
every request (access token or OAuth), exactly as for requests through the self-hosted gateway
(`companions/relay`).

The Android app builds it (`:app:tailscaleBinary`, needs Go) into `lib/arm64-v8a/libwinghandts.so` and runs it
as a child process while remote access via Tailscale is on.

## Protocol with Winghand

- Environment: `WINGHAND_TS_DIR` (node state), `WINGHAND_TS_UPSTREAM` (`127.0.0.1:port` of Winghand's endpoint),
  `WINGHAND_TS_SECRET` (sent as `X-Winghand-Tailscale` on every forwarded request), `WINGHAND_TS_HOSTNAME` (default `winghand`).
- stdin, one JSON object per line: `{"net":{"ifaces":[{"name":"wlan0","addrs":["192.168.1.10/24"]}],"default":"wlan0","dns":["192.168.1.1"]}}`
  (the first line must carry the network), `{"logout":true}`. Closing stdin stops the process.
- stdout, one JSON object per line: `{"state":"login","url":…}`, `{"state":"funnel","url":…,"user":…}`,
  `{"state":"ready","url":"https://….ts.net","user":…}`, `{"state":"error","message":…}`, `{"state":"loggedOut"}`.
- Forwarded requests carry `X-Winghand-Caller`: the real client address (for Funnel, the address on the internet).
  Callers' own `X-Winghand-Tailscale*` / `X-Winghand-Caller` headers are dropped.

## Development

```sh
go test ./...
GOOS=android GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o libwinghandts.so .
python3 notices.py libwinghandts.so   # after changing go.mod: regenerate the bundled license texts
```

The Android-specific parts (interfaces and DNS handed in by Winghand, the certificate LocalAPI handler that
Tailscale leaves out of Android builds) follow the approach of [droidpod](https://github.com/HyunSeob/droidpod).
