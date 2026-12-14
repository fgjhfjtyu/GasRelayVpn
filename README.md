# GasRelay VPN — Xray-core edition

This is an extension of the supplied GasRelayVpn Android project. It keeps GasRelay's own dark navy, indigo and teal visual language, Persian RTL layout, launcher identity and server-card style. The supplied v2rayNG 2.4.6 source was used to map the navigation drawer and settings categories; GasRelay's screens are implemented in its own UI rather than embedding a second application.

## Engine and network bridge

- Xray-core is the only proxy/VPN core in the app. The sing-box AAR, Gradle dependency, services, Kotlin paths and build steps have been removed.
- GitHub Actions checks out the official XTLS/Xray-core tag configured in `.github/workflows/build.yml`, builds the Android executable for `arm64-v8a`, `armeabi-v7a` and `x86_64`, and packages it in the APK.
- HEV SOCKS5 Tunnel is retained as the TUN-to-local-SOCKS bridge used by the Android `VpnService`; it is not an alternative proxy core.
- The Google Apps Script relay implementation is removed.
- Xray is started as one managed child process. The service monitors unexpected process exit, captures its output, and shuts down the tunnel on failure.

## GasRelay-styled hamburger menu

The drawer follows the ten destinations in the supplied v2rayNG 2.4.6 source, reimplemented as GasRelay-styled rows/cards:

1. Subscriptions — add, edit, refresh one, refresh all and delete; custom User-Agent; background auto-update interval and result notifications.
2. Per-app proxy — bypass selected apps or route only selected apps through the Android VPN.
3. Routing — private/LAN direct mode plus custom domain, IP, GeoSite and GeoIP rules.
4. Geo assets — download and remove `geoip.dat` and `geosite.dat` in Xray's private asset directory.
5. Settings — eight v2rayNG-aligned groups: UI, VPN, Xray core, Mux, Fragment, Observatory, Advanced and Run Mode.
6. Promotion — share the GasRelay app description.
7. Logs — view, refresh and clear saved Xray process output.
8. Check update — query a configured GitHub repository's latest Release.
9. Backup/restore — export and restore profiles, group names, subscription metadata, app preferences and settings.
10. About — engine and third-party notices.

## Server and profile features

- Import links from clipboard or manual paste.
- Import Xray-compatible JSON outbounds and text files.
- Import a QR code from an image selected from the device. Live camera scanning is not included in this revision.
- Manage server names, groups, selection, deletion, share-link copy and movement between groups.
- TCP endpoint delay checks, test-all, optional failure removal and optional sorting.
- Periodic TCP endpoint sampling for the basic lowest-latency selection mode.
- Subscription refresh retains IDs for unchanged server entries so the selected profile can remain selected after an update.

## Settings wired to this build

The Xray configuration consumes DNS servers and host mappings, IPv6, TUN IPv4 and MTU, private-network routing, direct/blocked domain and IP rules, GeoIP/GeoSite references, sniffing and routeOnly, SOCKS port/listen/auth/UDP, Xray log level, Mux/XUDP settings, and supported transport/TLS/Reality fields. Per-app allow/disallow is applied through Android's `VpnService.Builder`. HEV log level and read/write timeouts are passed to the TUN bridge. The optional boot-connect setting starts the saved Xray configuration after reboot only when the user has enabled it and Android VPN permission is already granted.

## Compatibility boundaries

This is an Xray-only client, so the app does not claim support for options or protocols that require a different core or a separate implementation. Hysteria2 and TUIC links are not supported by Xray-core and are rejected/omitted. Fragment, FakeDNS, local-DNS mode, HTTP-proxy append, DNS parallel/stale/region controls, Hysteria port hopping, root mode, language/theme switching, least-load HTTP probing and live camera QR scanning are not active in this revision. The Observatory implementation is a TCP endpoint measurement, not a proxied HTTP health check or download-speed test. The delay checker is likewise a TCP reachability measurement rather than v2rayNG's proxied URL delay test. Importing an Xray JSON file imports its supported outbounds; it does not preserve the source file's complete custom inbound/routing policy as a full configuration.

The settings screen keeps the same category structure but marks unavailable functions as disabled or explains the difference. It does not show a setting as operational unless it is connected to this Xray build.

## Build on GitHub

Push this source tree to a GitHub repository and open **Actions → Build GasRelay Xray APK**. A successful workflow publishes the `GasRelayVpn-Xray-debug` artifact. The APK includes native outputs for `arm64-v8a`, `armeabi-v7a` and `x86_64`.

The workflow is pinned to official Xray-core tag `v26.11.9`. Change `XRAY_TAG` only after checking the upstream release and compatibility of the Xray configuration builder.

## Third-party licensing

- Xray-core: Mozilla Public License 2.0.
- HEV SOCKS5 Tunnel: MIT License.
- v2rayNG 2.4.6 was supplied as the reference for menu organization and setting names. This project reimplements the requested screens and does not include v2rayNG Kotlin source files. Review upstream GPL-3.0 terms before copying any upstream implementation code into this project.
