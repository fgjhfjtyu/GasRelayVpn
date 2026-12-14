# GasRelay VPN — Android source project

This project is based on the supplied GasRelayVpn archive. The existing Google Apps Script relay and its current VPN path are preserved.

## Added in this revision

- Persian RTL main screen.
- Import from clipboard/paste or a JSON file.
- URI parsing and sing-box outbound JSON generation for VLESS (including Reality/WS/gRPC fields), VMess, Trojan, Shadowsocks, Hysteria2 and TUIC.
- Full sing-box JSON input is accepted and formatted.
- Generated configuration is stored in the app's private files directory as `sing-box-config.json` and can be shared as JSON.

## Engines and screen

The main screen is a server list in the style of v2rayNG: tap a card to select it, use **＋** to import links from the clipboard, add a **Google Apps Script** relay, paste links/JSON or load a JSON file, and use the big round button to connect. The chip at the bottom switches the engine; the choice applies on the next connect.

| Profile | Engine |
|---|---|
| Google Apps Script (Deployment ID, AUTH_KEY, Front IP, Front SNI) | built-in relay (hev tunnel) |
| VLESS, VMess, Trojan, Shadowsocks | sing-box **or** Xray |
| Hysteria2, TUIC, complete sing-box JSON | sing-box only |

- **sing-box 1.15.0-beta.1**: the workflow clones tag `v1.15.0-beta.1` from github.com/SagerNet/sing-box (nothing is vendored in this repo; change `SINGBOX_TAG` in the workflow to switch versions) and builds `libbox.aar`, run by `SingBoxVpnService` (libbox `PlatformInterface`, TUN).
- **Xray-core** (the core of v2rayNG): the workflow builds the latest Xray-core release for arm64-v8a, armeabi-v7a and x86_64 and bundles it as `libxray.so`. `XrayVpnService` runs it as a child process with a local SOCKS inbound and feeds the VPN interface into it with hev-socks5-tunnel. Xray is not linked as `libv2ray.aar` because two gomobile libraries (libbox and libv2ray) cannot live in one APK (duplicate `go.Seq` and `libgojni.so`).
- Only one engine can hold the VPN at a time; starting one stops the others.
- Old single-relay and link settings are migrated into list entries on first start.

Limitations: DNS server type `local` is not provided by the sing-box bridge; Wi-Fi state, neighbor monitor, bridge, auto-redirect and shell are stubs.

Local builds need `app/libs/libbox.aar` (clone sing-box, then `make lib_install` and `go run ./cmd/internal/build_libbox -target android`) and `libxray.so` under `app/src/main/jniLibs/<abi>/` (build `./main` of Xray-core with `GOOS=android CGO_ENABLED=0`).

## Build

Open in Android Studio (JDK 17, Android SDK 34) after placing `libbox.aar`, or push to GitHub and use the included workflow. It builds the native hev tunnel, `libbox.aar`, and a debug APK artifact.

## Protocol notes

Link formats differ by provider. Some optional protocol extensions and provider-specific query parameters may not map one-to-one. Always validate generated JSON with the same sing-box version that will run it before using it. Do not enable `insecure` TLS unless you understand the security impact.

## Licensing

The original project components retain their upstream licenses. Any future distribution that embeds sing-box/libbox must comply with sing-box's GPL-3.0-or-later licensing and publish corresponding source and notices.
