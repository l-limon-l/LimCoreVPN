# LimCoreVPN

Android VPN client in the spirit of Happ (happ.su) / Incy: Xray-core only, subscriptions
delivered mostly as full Xray JSON configs (balancers, observatory, routing, DNS).

## Layout

- `app/` — Kotlin + Jetpack Compose app (`com.limcore.vpn`), minSdk 26, targetSdk 36.
  - `data/` — models, `ProfileRepository` (JSON file in filesDir), `SubscriptionFetcher`
    (sends `x-hwid`/`x-device-*` headers like Happ, for Remnawave device limits; the user can
    replace HWID/OS/OS version/model in Settings → About, `data/DeviceIdentity`).
  - `parser/` — share links (vless/vmess/trojan/ss) and subscription bodies
    (Xray JSON array/object, base64 or plain link lists) + `subscription-userinfo`,
    `profile-title` (`base64:` prefix), `profile-update-interval`, `support-url`… headers.
  - `xray/XrayConfigBuilder` — builds the config the core runs. JSON configs from
    subscriptions are kept as-is except: their inbounds are replaced by the tun inbound
    (`tun-in`), `inboundTag` rules pointing at them are retargeted to `tun-in`, stats are enabled.
  - `vpn/` — `LimVpnService` (VpnService; app itself is excluded from the tunnel so the
    core's sockets bypass it; IPv4 only, IPv6 is blocked), `VpnController` (state flows),
    `CoreEnvironment` (copies geo data), `AppLog` (app/Xray/hev logs for the Logs screen).
  - `tunnel/HevTunnel` — JNI to hev-socks5-tunnel. Default tunnel mode (like Happ): tun →
    hev → Xray SOCKS inbound `tun-in` on 127.0.0.1, random port and credentials, MTU 8500.
    Setting "Xray TUN" switches to Xray's own tun inbound (gVisor), MTU 1500.
  - `data/AppSettings` — preferences as StateFlows (interface, per-app proxy, tunnel, ping,
    VPN routes/MTU/DNS, local proxy, routing profiles, subscription updates, autostart).
    `xray/XrayConfigBuilder.applyTweaks` applies on top of any server config: fragmentation
    (freedom `fragment` outbound via `sockopt.dialerProxy`), mux (not with Vision/XHTTP),
    routing profile (`data/RoutingProfile`, rules inserted after DNS rules; "proxy" follows
    the config's catch-all balancer), local SOCKS/HTTP inbounds. Delay tests get no local
    proxy (`configTweaks(forDelayTest = true)`).
  - Delay tests (`vpn/Pinger`): proxy GET/HEAD via `Libcore.measureDelay` (modes single/
    double/keep-alive), TCP, ICMP. Balancers are measured per member (`balancerMembers` +
    `buildForDelayTest(profile, member)`): a test core has no observatory data, and
    leastLoad without an observatory doesn't start.
  - Provider headers (Happ's app-management set, docs at happ.su/main/dev-docs/app-management):
    `SubscriptionParser.parseMeta` → `data/ProviderHeaders` (per-subscription: hide-settings,
    hide-url, pin, sort, autoconnect, routing-enable, sub-info, fallback/new-url…; app-wide:
    ping, fragmentation, mux, per-app, excluded routes…). Absent header = keep the user's value.
    Per-subscription options live in `Subscription` (edit sheet, settings and routing screens).
    Routing profiles follow Happ's format (`RoutingProfile.import/export`, happ://routing/add):
    GlobalProxy off appends a catch-all direct rule, profile DNS (remote via proxy, domestic
    direct, tag `limcore-dns`) applies to share-link servers only, own geo files are downloaded
    by `data/GeoFiles` (User-Agent from Settings) and swapped in via `CoreEnvironment.useAssets`.
    Local inbounds (Settings → Inbounds): SOCKS/HTTP each with auth mode auto/manual/from-JSON/off.
    Deep links: `DeepLink` (happ:// and limcore://) via the invisible `DeepLinkActivity`.
    Server editor (`ui/ServerEditorScreen`) shows `XrayConfigBuilder.editableJson` and saves as a
    JSON profile after `Libcore.checkConfig`.
    Manual entry (`ui/ManualServerScreen`, Happ's "Ручной ввод") builds a one-outbound config from
    `xray/ManualServer` (VLESS/VMess/Trojan/SS/Socks/WireGuard/Hysteria2/custom outbound; mKCP
    header types become an `mkcp-legacy` finalmask, as this Xray dropped `kcpSettings.header`);
    `ManualServerTest` writes `testdata/manual-*.json` with `LIMCORE_WRITE_FIXTURES=true`.
  - App updates (`data/AppUpdater`): reads `update.json` from the public releases repo
    github.com/l-limon-l/LimCore-Android (APKs are plain files there), picks the APK for the
    device's ABI (through the running core first, `Libcore.download`, since the app bypasses
    the tunnel and GitHub may be reachable only via the VPN), checks SHA-256 and installs through `PackageInstaller` (`UpdateInstallReceiver`
    shows the system confirmation). Like Windows, a new version installs by itself (on start, hourly
    while the app is on screen, or by hand); a connection that was up comes back after the update
    (`reconnectAfterUpdate` → `BootReceiver` on MY_PACKAGE_REPLACED). Publish with `tools/publish-release.sh` after bumping
    versionCode/versionName. Releases are signed with `signing/limcore.keystore` (committed here,
    this repo is private; never copy it to the public repo): a different key breaks updates.
  - `data/SubscriptionUpdater` (WorkManager, hourly check) and `data/TrafficStats`
    (per-day traffic in filesDir/traffic.json). `vpn/Ipv4Routes` computes routes that
    exclude networks (works on all API levels).
  - `ui/` — Compose UI following `docs/design/LimCore-Android.pdf`; `ui/settings/` holds the
    settings screens and shared row components. Navigation is a simple route state in
    `MainActivity` (no navigation library). Also `vpn/VpnTileService` (Quick Settings tile),
    `vpn/BootReceiver` (autostart), deep links `limcore://add|connect|disconnect|toggle`.
  - Russian apps (`data/RussianApps`): built-in package list + `presets/ru-apps.json` from the
    releases repo, for the per-app "Russian apps bypass" card (bypassed apps see the home IP, not
    the server's). Apps that look Russian (RuStore, Cyrillic name, ru.*) are offered to the user
    and, only with consent, their package/name/installer go to a Google Form
    (`Libcore.postForm`, through the core) — nothing else is collected.
  - Promo cards (`data/Promo`, `ui/PromoBadge`): links above the servers on the home screen that
    users can't hide, from `promo.json` in the public repo github.com/l-limon-l/LimCore-Promo,
    shared with the Windows app (format in `docs/promo-repo/README.md`, the repo's README):
    cards with per-language title/subtitle, an icon (repo file, https URL or a built-in mark),
    badge colors, platforms. One card spans the list, several scroll sideways. Icons are cached
    in filesDir/promo; without one the badge follows the host (Telegram, Instagram, WhatsApp,
    VK, YouTube, else a globe). Those logos are files, not drawings: `res/drawable/promo_<name>.xml`
    (badge) and `promo_<name>_mark.xml` (white logo for a promo.json background), the same as
    `windows/resources/promo/*.svg`, made from Telegram's logo kit and Simple Icons (CC0).
  - Server flags (`ui/Flags.kt`): a leading 🇫🇮 in a name is drawn as a rounded square from
    `assets/flags/<code>.webp` (flag-icons 1x1, pre-rendered at 96px), not with the emoji font.
  - Strings: English in `res/values/`, Russian in `res/values-ru/` — add both. The in-app
    language is applied by wrapping contexts (`withAppLanguage()` in activity and service).
- `native/libcore/` — Go module wrapping Xray-core, exported with gomobile as
  `libcore.Libcore` (`setup`, `start(configJson, tunFd)`, `stop`, `uplinkTotal`,
  `measureDelay`, …). In Xray TUN mode the `tun` inbound reads the VpnService fd (passed via
  the `xray.tun.fd` env). Traffic stats come from the `tun-in` inbound counters. Host names
  are resolved by Android's resolver (Go's cgo resolver) — don't override net.DefaultResolver.
  `failover.go`: while traffic flows, a watchdog checks the server each balancer uses every 15 s and,
  after two failed checks (or when the balancer has no live choice and sits on its fallback), probes
  all members and pins the fastest live one with the balancer override; Xray's own observatories
  notice dead servers far too slowly (and leastLoad with a low tolerance drops every server on a
  network blip, leaving the default outbound).
- `native/hev-socks5-tunnel/` — git submodule (pinned release tag), built by AGP's ndkBuild
  with `PKGNAME/CLSNAME` pointing at `com.limcore.vpn.tunnel.HevTunnel`. Clone with
  `--recurse-submodules` (or `git submodule update --init --recursive`).
- `native/build.sh` — gomobile build → `app/libs/libcore.aar` (not committed).
  Gradle runs it automatically (`:app:buildLibcore`, hooked to `preBuild`).
- Geo data (`geoip.dat`/`geosite.dat`, Loyalsoldier, pinned release + sha256) is downloaded
  by `:app:downloadGeoData` into generated assets; bump both release and checksums together.

## Commands

```bash
./gradlew assembleDebug                 # APKs in app/build/outputs/apk/debug (per ABI + universal)
./gradlew testDebugUnitTest lintDebug   # JVM unit tests + Android lint
(cd native/libcore && go vet ./... && go test ./...)   # core tests (incl. VLESS end-to-end)
```

Env: `ANDROID_HOME=/opt/android-sdk`, `GOTOOLCHAIN=go1.27.1` (Xray needs Go ≥ 1.27; the go
command downloads it). Cloud sessions get both from `.claude/hooks/session-start.sh`.
No emulator in the cloud container (no KVM): device testing is done by the user.
Local Windows PC: everything lives on E:\Dev (jdk-21 via `org.gradle.java.home` in
`GRADLE_USER_HOME=E:\Dev\gradle`, android-sdk with the NDK, go, gopath/gocache); the system JDK 26
breaks the Kotlin compiler. `build.sh` runs through Git bash. hev's submodules contain symlinks,
which Git for Windows checks out as text files: they are replaced by copies of their targets
(`git update-index --assume-unchanged`), redo that after re-cloning submodules.

## Conventions and gotchas

- `native/libcore/testdata/*.json` are configs produced by `XrayConfigBuilder`; the Go test
  loads them in real Xray (with geo data if `:app:downloadGeoData` ran). `tweaks_test.go`
  reuses their fragment/mux/inbound parts for wire-level tests (fragment sizes, one mux
  connection, noise packet, local proxy auth). When the builder output changes, regenerate
  them (a throwaway JUnit test writing files is the easiest way).
- Xray pinning: its semver tags are `v1.YYMMDD.x` or pseudo-versions (tags like `v26.9.9`
  can't be used as module versions). Update with `go get github.com/xtls/xray-core@<commit>`.
- gomobile needs `-ldflags=-checklinkname=0` (github.com/wlynxg/anet).
- New Xray rejects plaintext VLESS to public addresses — that error is expected, not a bug.
- Only gomobile-compatible types in exported Go signatures (string, bool, int32, int64, error).
- The cloud container has no IPv6 at all; hev only creates IPv6 (dual-stack) sockets, so
  running hev on the host needs an LD_PRELOAD shim mapping AF_INET6 to AF_INET (test only).
- Happ (su.happ.proxyutility) is the reference for features/behaviour; study how it works,
  never copy its code.
- Colors: neutral gray palettes (dark + light) in `ui/theme/Theme.kt`; the design PDF's green
  was dropped at the user's request. Delay colors are semantic (`LocalPingColors`), not
  theme-derived. User colors (Settings → Colors, `ui/settings/ColorsScreen`): `data/ThemeColors`
  holds an independent `ThemePalette` per theme: base (neutral, `TINTED` from an accent seed and
  optional second mix color, Android 12+ dynamic), gradients (`LocalGradients`, `appBackground()`)
  and overrides of any `ColorRole` (ColorScheme slots + delay colors), applied
  by `ui/theme/colorScheme()`; exported/imported as JSON through the clipboard.
