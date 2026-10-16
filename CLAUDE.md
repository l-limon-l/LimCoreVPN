# LimCoreVPN

VPN client in the spirit of Happ (happ.su) / Incy for Android, Windows and Linux: Xray-core
only, subscriptions delivered mostly as full Xray JSON configs (balancers, observatory, routing,
DNS). Plus the OpenWrt app in `openwrt/` (LuCI + ucode + sing-box).

## Layout

Every platform lives in `main`, each in its folder; there are no per-platform branches any more
(android, windows and linux were merged into main on 2026-10-09). A change to shared code is one
commit for all of them.

- `openwrt/` — the OpenWrt app (LuCI + ucode + sing-box), formerly the LimCoreWRT repo, history
  included. Shares no code with the clients. Its source lives only here; the public
  l-limon-l/LimCoreWRT holds release files only, like the other platforms' public repos:
  `install.sh`, `update.json` (version, notes, `packages`/`i18n` → `apk`/`ipk`/`ipk_legacy` with
  file, size, sha256; keys are jsonfilter paths, no dashes), `packages/` (version-free names),
  `LimCoreWRT.pub`, README, LICENSE (GPL-2.0), CHANGELOG. Routers read it anonymously, so it stays
  public. CI (`.github/workflows/openwrt.yml`) builds with `openwrt/build/build-ipk.sh` and signs
  the .apk files (`APK_SIGNING_KEY` secret = `signing/LimCoreWRT.key`, new key since 2.1.0; installs
  use `--allow-untrusted` anyway). Releasing: bump `PKG_VERSION` in `openwrt/Makefile`, write
  `openwrt/release-notes/ru.md` and `en.md`, push; the workflow's publish job sees the version
  differ from LimCoreWRT's update.json and runs `tools/publish-openwrt-release.sh` (pushes with the
  `PUBLISH_KEY` secret, a write deploy key of LimCoreWRT only). Each version is one more commit
  there, `packages/` replaced in place. install.sh, `root/usr/bin/limcore-update` and the
  rpcd update check read update.json (mirror: `<mirror>/l-limon-l/LimCoreWRT/raw/main/<path>`).
  LimCoreWRT's GitHub Releases hold only the bridge release v2.1.0: routers ≤ 2.0.4 compare their
  version with releases/latest and then run main's install.sh, which moves them to update.json.
  Never delete it. Wiki pages: `docs/openwrt-wiki/` (not published).
  The core is LimCore's own sing-box-extended build: source in `openwrt/core/` (shtorm-7's
  sing-box-extended with AmneziaWG 3.1 `random_trailers`/`disable_cookies`, and its
  wireguard-go with the RandomTrailers handshake fix, `replace => ../wireguard-go`), version in
  `openwrt/core/VERSION` (`<upstream>-lcN`). `.github/workflows/openwrt-core.yml` builds
  .ipk/.apk for every OpenWrt arch and `tools/publish-openwrt-core.sh` (secret
  `CORE_RELEASE_TOKEN`) puts them in a `core-<version>` release of LimCoreWRT, never marked
  latest, plus `core.json` (files per arch with size/sha256) that `core_mgmt.uc` installs from.
  Applying changes (`root/etc/init.d/limcore` `reload_service`): the new core config and firewall
  files are built beside the running ones (`LIMCORE_CORE_OUT`, `LIMCORE_FW_DIR`); if the firewall,
  dnsmasq and `infra_state` (side instances, ip rules, cron) are unchanged, sing-box gets SIGHUP and
  rereads its config in place, otherwise a full stop/start. Save & Apply, subscription updates and
  WAN up (`wan_up`: core HUP only) all go through it.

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
- `shared/` — platform-neutral Kotlin/JVM module used by `app` and `desktop`: models,
  `ProfileRepository`, `SubscriptionFetcher` (device identity passed in), `AppSettings` (on a
  `KeyValueStore`: SharedPreferences on Android, `JsonFileStore` on Windows), `ProviderHeaders`,
  `RoutingProfile`, `ConnectionOptions` (config tweaks, local inbounds, provider headers —
  formerly LimCoreApp extensions), parsers, `XrayConfigBuilder`, `ManualServer`, `Ipv4Routes`,
  `DeepLink`, and their tests. Use `replaceFile` (not `File.renameTo`, which can't overwrite on Windows).
- `desktop/` — Windows app, Compose Desktop, package `com.limcore.desktop`.
  Layout follows Happ desktop (left rail: connect, add, servers, settings, statistics, logs,
  about; servers list + connection panel), colors are the Android palettes unchanged.
  `core/CoreClient` drives `limcore-core.exe` (`native/libcore/cmd/limcore-core`: JSON lines on
  stdin/stdout — setup/start/stop/stats/delay/check) in a child process. `core/ConnectionManager`
  modes (`data/TunnelMode`): system proxy (WinINet registry + InternetSetOption, backup in
  `%APPDATA%\LimCore\proxy-backup.json`, restored after crashes; HTTP inbound forced on without
  auth), TUN (Xray tun inbound on Wintun with `gateway`/`dns`/`autoSystemRoutingTable`/
  `autoOutboundsInterface: auto`; needs administrator — relaunch via ShellExecute runas; IPv6
  routed in and blackholed in IPv4 mode), local proxy only. Data in `%APPDATA%\LimCore`.
  TUN needs admin rights, so like Happ's `happd` there is a service: `limcore-core.exe -service`
  (`LimCoreService`, LocalSystem) serves the same requests over `\\.\pipe\limcore` (one per
  connection; ACL: SYSTEM/admins/interactive users, network denied). `-install <dir>` copies the
  core into `%ProgramFiles%\LimCore\core` (admin-only, so the SYSTEM exe can't be swapped) and
  registers it; the app runs it elevated once (`core/ServiceManager`, UAC). In the service,
  configs go through `sanitize.go` (logs forced to `%ProgramData%\LimCore\logs`, `*File` keys,
  `ext:` files outside the asset dir and socket paths refused); a watchdog stops a tunnel after
  20 s without requests (app crashed). When the service is up, `CoreClient` sends everything to
  it, delay tests included: Xray binds outbound sockets to the physical NIC process-wide while
  its TUN runs, so tests from another process would go through the tunnel.
  `system/SingleInstance` (loopback port) forwards second launches / limcore:// links.
  Strings are inline `tr("ru", "en")`. Flags are round SVG badges from flag-icons 7.5.0 (MIT,
  `desktop/src/main/resources/flags`), since Windows fonts have no flag emoji. `ui/morph` and
  `ui/ThinkingOrb.kt` are ports of the Android ones (MorphIcon measures paths with Skia's
  PathMeasure); keep both platforms' animations alike. Gradle stages `limcore-core.exe` (go build, needs Go on
  PATH or `LIMCORE_GO`), `wintun.dll` (wintun.net, sha256-checked; `LIMCORE_WINTUN_DLL` may point
  at a local copy, same check) and geo data into `build/appResources/windows-x64`.
  Run: `./gradlew :desktop:run`. Installer: `./gradlew :desktop:packageInstaller` → Inno Setup
  (`desktop/installer/limcore.iss`, ISCC from `LIMCORE_ISCC` or `~/.limcore-tools/innosetup`) →
  `desktop/build/installer/LimCore-Setup-<ver>.exe`; like Happ's it installs for the machine into
  Program Files (one UAC), runs `limcore-core.exe -install` so the service is there from the
  start, registers limcore:// and removes the service on uninstall; the updater runs it /SILENT. Icon: `desktop/icons/limcore.ico`
  drawn by `desktop/icons/make_icon.py` (Pillow). The tray (`Tray.kt`) is an AWT `TrayIcon` whose
  right click opens `ui/TrayMenu` in an undecorated always-on-top window by the cursor;
  `LIMCORE_DEBUG_TRAY_MENU=1` opens it on start for checking without the taskbar.
  Screens follow Happ's layout (not its look: colors and controls stay LimCore's). Settings
  mirror Happ's tree (`ui/settings`): fragmentation/noise/mux unfold under their switches,
  per-app proxy uses Xray `process` rules (exe names; `ConnectionManager.withPerApp`), modes
  are Happ's System proxy/TUN switches (`TunnelMode` incl. MIXED). Updates: `core/Updater`
  reads `update.json` (version, file, size, sha256, notes) from the public repo
  github.com/l-limon-l/LimCore-Desktop, checks the installer's SHA-256 and runs it.
  Without an Android SDK `settings.gradle.kts` skips `:app` (`-Plimcore.android=true` forces it).
- `windows/` — the Windows app rewritten in C++ / Qt 6.8 / QML, replacing
  `desktop/` once it reaches parity. Build and test: `windows\build.ps1` (MSVC, Qt from
  `LIMCORE_QT` or `~/.limcore-tools/qt/6.8.3/msvc2022_64`, CMake + Ninja). `cmake/CoreFiles.cmake`
  stages `resources/` next to LimCore.exe: `limcore-core.exe` (go build), `wintun.dll` (from the
  hev submodule, sha256-checked) and geo data. Logic ported from Kotlin with the same JSON
  formats/keys: `data/` (models, settings, repository, `ConnectionOptions`, `TrafficStats`),
  `parser/`, `xray/` (`XrayConfigBuilder`, `ServerResolver`), `vpn/Ipv4Routes`, `core/`
  (`CoreClient`: child process or service pipe via QLocalSocket; `ServiceManager`;
  `ConnectionManager` + `DesktopConfig` for TUN/system proxy/per-app; `Pinger`; `AppLog`),
  `system/` (`SystemProxy`, `WindowsSystem`). Tests in `tests/` (Qt Test); `tst_coreclient` runs
  the real core and, if installed, the service; with `LIMCORE_TEST_SUBSCRIPTION` (+
  `LIMCORE_TEST_HWID/_OS/_OS_VERSION/_MODEL`) it downloads and delay-tests a real subscription;
  `LIMCORE_TEST_CONNECT=1` also connects for real (system proxy, then TUN via the service).
  Interface: QML in `qml/` (`Main.qml`, `Theme.qml` singleton with the Android palettes and
  `Theme.tr("ru", "en")`, `components/`, `screens/`, `screens/settings/`), talking to
  `app/AppController` (context property `App`: settings as a QQmlPropertyMap, `ServerListModel`,
  connection, service, pings, actions) and `app/Tray` (`Tray`). Theme colours for text are
  `ink`/`inkMuted`/`inkOnPrimary`: QML reads `onXxx` names as signal handlers, never use them.
  User colours (Settings → Colors, `screens/settings/ColorsSettings`): `qml/Palette.js` ports
  Android's `ThemeColors`/`colorScheme()` (bases neutral/tinted/DYNAMIC = Windows accent, mixes,
  gradients, role overrides) and stores the Android JSON in `theme_colors`, so exports move
  between phone and PC; on Windows BACKGROUND/SURFACE/SURFACE_CONTAINER are the window, panels
  and cards (`Theme.window/panel/tile`), panels take `Theme.panelGradient`.
  Icons: `ui/MorphIcon` (QML element, C++ painted) draws the Lucide paths from `ui/IconPaths.cpp`
  (generated from the Compose app's Icons.kt; morphicons.com is the source for new ones), morphs
  between them and turns into the dot orb while `active`. Flags are `resources/flags`: circle-flags (MIT, round like Happ's own), a few regional ones from flag-icons; `ui/FlagIcon` clips them to a circle.
  `LIMCORE_GRAB=<folder>` walks every screen and saves PNGs of them (checking the UI unattended).
  `LIMCORE_SELFTEST=<report>` (ctest `selftest`, `src/app/SelfTest`): the app clicks every switch,
  radio row, dropdown choice, number arrow, text field, row, menu and menu entry on every screen,
  runs whole tasks (CIDR, routing profile, per-app, reset, delete) on a scratch copy of the data
  and fails on any QML warning; actions that leave the app (UAC, browser, quit, clipboard, core)
  are stubbed by `AppController::setTestMode`. `LIMCORE_QUIT_AFTER=<ms>` checks a clean quit.
  Installer (no Inno Setup): `windows\package.ps1` stages LimCore.exe, Qt (windeployqt), the MSVC
  runtime, resources\ and `Uninstall.exe`, then `limcore-pack` appends them (LZMS, Windows'
  Compression API) to the setup stub → `windows/build/installer/LimCore-Setup-<ver>.exe`. The stub
  (`windows/setup/SetupStub.cpp`, own CRT, requireAdministrator) unpacks into %TEMP% behind a
  stand-in window and runs `LimCore.exe --setup`: `app/Setup` + `qml/setup/SetupWindow.qml`, the
  installer in the app's look (user palette, rows, MorphIcon orb → tick). It closes LimCore, copies
  into Program Files, makes shortcuts, registers limcore:// and the Apps entry under Inno's old AppId
  (`{6F3E2A41-…}_is1`, so it replaces the Compose/Inno installs), runs `limcore-core.exe -install`
  and starts LimCore as the user. `/SILENT` (progress only) and `/VERYSILENT` still work for the
  updaters of older versions. The stub without a payload is `Uninstall.exe`: it copies the app (minus
  resources\ and core\) into %TEMP% and opens the same window with `--uninstall <folder>` (`Setup::removal`);
  /SILENT uninstalls without a window. Keep the window size
  and logo spot in SetupWindow.qml and SetupStub.cpp (kWidth/kHeight/kLogoTop) equal.
  Clock check: every subscription answer's `Date` header goes through
  `ProfileRepository::clockSkewSeconds`; over 3 minutes off, `ClockDialog` says the system clock is
  wrong (VMess/REALITY refuse such clients), once per run, off with setting `clock_warning`.
  Ctrl+wheel (`ZoomWheel` event filter in main.cpp → `App.zoomRequested`, `screens/ZoomOverlay`)
  steps `desktop_ui_scale` and offers `App.restart()`: the new process (`--restart-after <pid>`)
  waits for this one to quit, `resume_after_update` reconnects. QR codes: `core/QrReader` (quirc,
  ISC, fetched by CMake with a SHA-256) reads image files (Add → QR code) and clipboard pictures
  (`clipboardText()` falls back to them, so every Paste button takes screenshots).
  byedpi ("AntiFilter" in Happ, settings `byedpi`/`byedpi_args`): ciadpi from byedpi's releases
  (CoreFiles.cmake, SHA-256) sits next to the core; the config carries `limcoreByedpi` (the args)
  and a socks outbound `limcore-byedpi` the proxy outbounds dial through (instead of the fragment
  helper); the core (`cmd/limcore-core/byedpi.go`) checks the args against a whitelist (no file
  options: the service is SYSTEM), runs ciadpi on a free loopback port (in TUN on Windows bound to
  the physical adapter's address, `--conn-ip`), fills in the port and stops it with the tunnel
  (`stopCore`). Linux TUN isn't supported yet (the core says so).
  Desktop provider headers: `per-app-proxy-mode-windows|linux`, `per-app-proxy-list-<os>-add|-set`
  (the plain per-app ones are Android package ids and are ignored here), `tun-enable`/`proxy-enable`.
  Happ Desktop notes: `docs/happ-spec/`.
  Promo cards (`core/Promo`, `screens/PromoRow`, `components/PromoBadge`): promo.json from the public
  repo github.com/l-limon-l/LimCore-Promo, shared with Android (format:
  `docs/promo-repo/README.md`), cached in `%APPDATA%\LimCore\promo`, shown above the server list.
  Background gradients are `components/BackgroundFill` (a Shape along the palette's
  `backgroundAngle`); `components/Page` masks scrolling content with the cards' rounded corners.
- `linux/` — the Linux version. It is the same Qt project (`windows/CMakeLists.txt` picks per system);
  what only Linux has is in `linux/src`, which implements the Windows headers: `LinuxSystem.cpp`
  (`WindowsSystem.h`: machine-id, os-release, autostart and menu entries in ~/.config/autostart and
  ~/.local/share/applications, Steam Deck / Game Mode detection, Steam's keyboard), `SystemProxy.cpp`
  (KDE kioslaverc via kwriteconfig, GNOME gsettings, backup as on Windows), `ServiceManager.cpp`
  (pkexec), `WindowChrome.cpp` (QML moves/resizes the frameless window with startSystemMove/
  startSystemResize), `Setup.cpp`, `AppControllerLinux.cpp`, `AppIconProvider.cpp`
  (no Steam library shortcut: Game Mode runs one game at a time, so the VPN there belongs to a
  Decky Loader plugin, not the app). Shared files have `#ifdef Q_OS_WIN` where they differ; QML
  checks `Qt.platform.os` and `App.gameMode`. Typeface: Inter (OFL, `linux/resources/fonts`); colour
  emoji from `NotoColorEmoji.ttf` there, renamed "LimCore Emoji" (the system's Noto Color Emoji would
  win by name) and without ASCII/digits in its cmap (else digits in mono text came out as emoji
  glyphs), an application fallback font for Common/Latin/Cyrillic. Tray: `linux/src/StatusNotifierItem`,
  LimCore's own item on the session bus (QSystemTrayIcon drops the click position): Plasma's right
  click calls ContextMenu(x, y), GNOME's AppIndicator only opens D-Bus menus, so there the middle
  click (SecondaryActivate) opens TrayMenu; double click opens the window. TrayMenu has no transient
  parent (KWin centred it over the main window) and bypasses the window manager on xcb.
  Service: `limcore-core -service` as root in the systemd unit `/etc/systemd/system/limcore.service`
  (`native/libcore/cmd/limcore-core/service_linux.go`), unix socket `/run/limcore/core.sock` (only
  root and the uids in `/var/lib/limcore/users`, checked with SO_PEERCRED), core copied by
  `-install <dir> <uid>` into `/var/lib/limcore/bin` on SteamOS (its updates replace /usr and /opt,
  keep /var and /etc), else /usr/local/lib/limcore or /opt/limcore; logs and geo files in
  /var/lib/limcore. Xray's tun inbound sets the address and routes itself; DNS goes to
  systemd-resolved per link (`resolvectl dns/default-route`), added to the network's own servers
  as Windows does. The service puts a first rule into every config (`loopguard.go`): UDP entering
  the tun from the machine's own addresses is blackholed — on a Steam Deck Xray's direct QUIC came
  back into the tunnel and looped until the ports ran out. The cause was zapret (nfqws resends the queued
  packets without the core's interface binding). The core's `interceptors`/`stopInterceptors`
  (`interceptors*.go`: zapret's winws/nfqws/tpws, GoodbyeDPI, the WinDivert driver; their service is
  stopped, else the process) back a warning with a Stop button in the connection panel and the Decky
  plugin (`interceptor` in the control socket's state), as in Happ. The tunnel never outlives the app: `CoreClient` keeps a `hold` connection to the
  service open from the first start, and when it closes (quit, crash, kill -9, the session ending
  on a Steam Deck's switch to Game Mode) the service stops the tunnel at once; the 20 s watchdog
  stays for apps that don't hold. A tunnel left from an earlier run is stopped when the app starts.
  An outdated service blocks connecting only in Desktop Mode, where the panel offers "Update the
  service" (a password); Game Mode and the plugin's headless LimCore connect with the old one. Packaging: `linux/build.sh [--tests]`, `linux/package.sh` → AppImage
  (linuxdeploy + its Qt plugin, own `AppRun` so no Qt variables leak into programs the app starts;
  the core in usr/share/limcore, out of linuxdeploy's reach). The AppImage is the installer: run
  from anywhere but ~/.local/share/LimCore/LimCore.AppImage it opens SetupWindow (menu entry,
  desktop shortcut, service via pkexec — on a Steam Deck the deck user needs a password,
  `passwd`); `--uninstall` (the menu entry's action) removes it; `--portable` just runs. CI builds
  it (`.github/workflows/linux.yml`, Ubuntu 22.04, artifacts LimCore-AppImage and LimCore-packages);
  the PC also boots Ubuntu (GNOME and Plasma sessions), where `linux/build.sh` works with Qt in
  ~/.limcore-tools/qt (download.qt.io is blocked from Russia: aqt through a mirror). Releases: `tools/publish-linux-release.sh` → public
  repo github.com/l-limon-l/LimCore-Linux (`update.json`, `appimage/LimCore-x86_64.AppImage`,
  `deb/LimCore-x86_64.deb`, `rpm/LimCore-x86_64.rpm`); the
  updater swaps the installed AppImage and restarts it. `linux/packages.sh` (after package.sh, nfpm)
  packs the same AppDir as a .deb and an .rpm: /usr/lib/limcore + /usr/bin/limcore link, entry and
  icon in /usr/share, `linux/package/postinstall.sh` runs `limcore-core -install` for PKEXEC_UID /
  SUDO_UID (else every uid ≥ 1000, comma list), preremove uninstalls on removal. Such an install
  has `share/limcore/package` ("deb"/"rpm", `WindowsSystem::systemPackage()`): no installer window,
  `launcher()` is /usr/bin/limcore, and Updater downloads update.json's `packages.<kind>` and runs
  `pkexec dpkg -i` / `rpm -U` (a refused password isn't asked again for that version).
  `limcore --headless` (main.cpp `runHeadless`): no window/tray, offscreen platform (package.sh adds
  libqoffscreen), always TUN (`ConnectionOptions::forceTunnelMode`), no updates or connect-on-open;
  quits when its stdin (a pipe) closes. Every Linux LimCore serves `linux/src/ControlServer`
  (`/run/user/<uid>/limcore-control.sock`, JSON lines: state/servers/select/connect/disconnect/
  toggle/ping/refresh/handover); the window, on start, asks a headless one to `handover` (it quits
  and the window reconnects via `resume_after_update`).
- `decky/` — Decky Loader plugin (Steam Deck Game Mode, Quick Access menu): `main.py` (backend, runs
  as the deck user, no root flag) talks to that control socket and, if no LimCore answers, starts
  the installed AppImage (or /usr/bin/limcore) `--headless` holding its stdin, so the VPN ends with
  the plugin; it stops an idle disconnected headless after 2 min. `src/index.tsx` (@decky/ui):
  VPN toggle, status/speed, server dropdown with pings, delay test, subscription update; language
  follows LimCore's (`ru` in state). `decky/build.sh` (pnpm) → `decky/out/LimCore-decky.zip`; CI
  artifact LimCore-decky; `tools/publish-linux-release.sh` puts it in LimCore-Linux `decky/`.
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
