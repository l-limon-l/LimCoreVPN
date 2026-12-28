# LimCore for Decky Loader

Controls the installed LimCore Linux client from Steam Deck Game Mode. The plugin
contains no VPN core: install LimCore and its service once in Desktop Mode first.

For AmneziaWG, import the .conf file or share link in LimCore in Desktop Mode.
In Game Mode, select the saved server in the VPN tab and turn on VPN. The plugin
uses the saved server ID. The Linux client handles the tunnel and its keys.

Controller-friendly tabs:

- **VPN**: connection, servers, pings and subscription refresh.
- **Apps**: switch between the server's normal routing and saved custom rules.
  Selected programs can bypass the VPN, or be the only programs using it. Add an
  executable name, choose a file, or choose a running process. Turning custom
  rules off preserves the app list and mode. Changes to active rules reconnect VPN.
- **VPN service**: inspect and repair the installed service when system permissions
  are required.
- **Support**: send feedback and logs.

The client checks releases on every start and hourly, installs a new AppImage
automatically, restarts headlessly and resumes an active VPN. Plugin releases are
checked when Decky loads the plugin; opening the panel hands an available release
to Decky's native installer with SHA-256 verification and its required confirmation.
Updating the plugin unloads it; reconnect VPN afterwards.

App rules require a LimCore version with the control
API. Older clients show an upgrade instruction. Per-app rules support Xray and
sing-box TUN; tun2proxy cannot select processes. The plugin and Desktop Mode share
the same settings. Service updates and system-package updates need a password in
Desktop Mode; Game Mode has no polkit authentication agent.

## Local checks and ZIP

```sh
python3 -m unittest discover -s decky -p 'test_*.py' -v
bash decky/build.sh
```

The ZIP is `decky/out/LimCore-decky.zip`. Install through Decky Settings →
Developer → Install plugin from ZIP. Native control-API tests are in
`windows/tests/tst_controlserver.cpp` and run on Linux.


## Native tab navigation

Steam's native `Tabs` handles
L1/R1, touch, gamepad focus and tab transitions. LimCore does not synthesize bumper
events or call DOM focus methods on Steam component refs.

Browser layout checks use a small native-tabs DOM adapter. They validate the
shell, scrolling, long content and focus-dependent styles, not Steam's controller
engine or animations. The content mask is on the stationary viewport so tab
transforms cannot change its geometry; native Steam transitions remain enabled.
Those transitions require testing in Steam Deck Game Mode.
