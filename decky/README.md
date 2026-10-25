# LimCore for Decky Loader

Controls the installed LimCore Linux client from Steam Deck Game Mode. The plugin
contains no VPN core: install LimCore and its service once in Desktop Mode first.

Three controller-friendly tabs:

- **VPN**: connection, servers, pings and subscription refresh.
- **Apps**: switch between the server's normal routing and saved custom rules.
  Selected programs can bypass the VPN, or be the only programs using it. Add an
  executable name, choose a file, or choose a running process. Turning custom
  rules off preserves the app list and mode. Changes to active rules reconnect VPN.
- **Updates**: explicitly check/install the Linux client and check the service
  against it; check/install plugin updates through Decky's native installer with
  SHA-256 verification. The client restarts headlessly and resumes an active VPN.
  Updating the plugin unloads it; reconnect VPN afterwards.

App rules and client-update controls require a LimCore version with the new control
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
