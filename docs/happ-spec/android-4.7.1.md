# Happ Android 4.7.1: observed behaviour

Clean-room notes for LimCore, like `desktop-4.3.0.md`: written from the APK's manifest and its UI
strings (`resources.arsc`), never from Happ's code. `su.happ.proxyutility` 4.7.1 (code 1703),
minSdk 24, targetSdk 37, 11 165 classes.

## Manifest

Permissions beyond a plain VPN client: `REQUEST_INSTALL_PACKAGES` (in-app updates), `QUERY_ALL_PACKAGES`
(per-app lists), `CAMERA` (QR), `POST_PROMOTED_NOTIFICATIONS` (Android 16 "Live Updates"),
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, `RECEIVE_BOOT_COMPLETED`, `com.google.android.c2dm…RECEIVE`
(FCM pushes from providers, as on desktop).

## What LimCore Android doesn't have (as of this note)

| Happ | Notes |
|---|---|
| Android TV | "forced TV design", "Share TV": the phone sends servers/subscriptions to the TV app over the local Wi-Fi or through a web page ("Transfer the data to the TV app using the browser", "Scan with Happ on your phone", "The TV and phone are connected to different wifi networks"). LimCore has no leanback launcher entry. |
| Live Update notification | "Enable Live Update Notifications": Android 16 promoted ongoing notification (connection state/speed in the status chip). |
| Date/time check | "Problem detected: the date and time are set incorrectly" — same as desktop (LimCore desktop 2.6.0 has it, Android not). |
| Block bind to tunnel | "Block bind to tunnel" (provider header `block-bind-to-tunnel-enable`, needs Xray TUN). |
| UDP idle timeout | "UDP idle timeout (s)". |
| Hysteria2 manual input | "Obfs password", "Port Hopping", "Port Hopping Interval". |
| Per-app presets | "Select google apps", "Select spy apps" (besides LimCore's Russian apps card). |
| Config groups | "Add Config Group" / "Create Config Group": user-made groups of servers. |
| Insecure retry | "Handshake Exception. Would you like try get subscription data in insecure mode?" — offered when a subscription's TLS fails. |
| Report / AI helper | "Report a problem", "AI Helper": Happ's own backend; not applicable. |

Already in LimCore Android: QR scanning, import from file, speed in the notification, system apps
toggle, ECH, ping modes, fragmentation/noises/mux, routing profiles, provider headers, HWID.
