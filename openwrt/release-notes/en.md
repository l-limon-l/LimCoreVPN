- In 2.6.0 you can choose the classic overview or the desktop layout. Torrent websites follow your usual VPN rules. With “Do not proxify torrents” enabled, detected peer traffic and known tracker connections go direct, exposing your ISP address to peers and trackers.

- The following history covers 24 betas. The individual rules for 37 AI services in 2.5.27 were a beta-channel feature.

- 2.5.17 — New OpenWrt interface with server search across subscriptions, connection controls and a ping test for the selected server. Both panes stay side by side on landscape phones.
- Settings brings routing, DNS, devices, subscriptions, ping and updates together. Open statistics and logs from the sidebar, or use LuCI to return to the router dashboard.

- 2.5.18 — The server screen follows the desktop layout with collapsible subscriptions, usage and expiry, a connection button and a separate selected server panel.
- Use the arrow on a server row for its actions or the menu beside search for the shared pool and speed test. Search includes collapsed subscriptions.

- 2.5.19 — Desktop-style settings with a dedicated Router group for devices, access policies and the server. Jump straight to proxy mode and IPv6 from Tunnel.
- Expandable groups for routing, DNS and subscriptions, a list of ping methods, and updated server import, statistics, diagnostics and About screens.
- Accent color, row spacing and hints are local to the browser. Network changes still use LuCI save and apply.

- 2.5.20 — LimCore now opens in a panel inside LuCI. The router header and navigation remain available. The “← LuCI” link opens the system overview.
- The panel stays compact on large monitors and adapts to the available space beside the sidebar and on short landscape screens.
- Opening LimCore from the VPN menu now highlights Servers correctly.

- 2.5.21 — Refined the LimCore panel in LuCI for desktop and mobile. Connection, router, maintenance and appearance settings now share one page.
- Removed duplicate actions and separated selecting a server from opening its tools. Search now matches groups and restores their previous state when cleared.
- Fixed tab navigation, clipped fields and overlapping controls while scrolling. Save and Cancel stay visible in long node and server forms.
- Edits on adjacent tabs stay in the form while you work on nodes and rules, ready to apply later.
- Simplified device controls, diagnostics and logs. Empty logs no longer offer a Clear action.

- 2.5.22 — Fixed timeouts and lost LuCI sessions with large subscriptions. LimCore reads settings in smaller chunks both on entry and after saving.
- Made the server list and manual node editor faster to open. The panel displays saved latency results without starting another test.
- Removed the old row of LuCI tabs. Failed reads now offer a retry and permission errors explain what happened.

- 2.5.23 — Added Routing, DNS and Devices to the main menu. Access policies are under Devices. Existing bookmarks still work.
- Add nodes, manage subscriptions and folders, set up Best node and switch supported proxy modes on the Servers screen. The connected view shows the active group, speed, uptime and traffic totals.
- About now includes versions, updates, the update channel, core builds and an option to send logs. About, Settings and Logs open without downloading the node list.
- Fixed clipped tabs, buttons and routing rules. Folders and subscription URLs use the full width. Updated the ping selector and added a clear “No answer” status.
- Long descriptions open on demand by default. Existing display preferences are preserved and important warnings stay visible.

- 2.5.24 — On the Servers page in LuCI, paste a regular Happ, Incy or LimCore link into the subscription URL field. LuCI saves the subscription URL without the app prefix. Encrypted links are unsupported.
- Fixed log redaction before sending diagnostics. LimCore hides Cookie and API-Key values and keeps error messages alongside redacted subscription links.

- 2.5.25 — Fixed restarting the VPN and selecting a server on the Servers page after stopping the service.
- Fixed dismissing the notification after saving settings in the LimCore theme.

- 2.5.26 — On the Servers page, use the sort icon next to search to show the lowest ping or highest download speed first, or sort by name or protocol. Sorting applies within each subscription and folder. Choose Original order to reset it.
- The list updates after each ping or speed check. Servers without results stay at the bottom. Your browser remembers the sort order.
- Fixed a missing dependency for TCP ping. OpenWrt 24.10 and later now install the required module with LimCore.

- 2.5.27 — On the Servers page, click the speedometer next to the ping button to test download and upload speeds for all nodes. Enter a search term to test only matching servers.
- In the beta channel, open Routing → Proxy rules to choose a separate node for each of 37 AI services. Existing groups still work. Adding an individual rule removes that service from its previous group even if you disable the rule.
- In the LimCore theme, the service search field stays in place as you scroll. Rows no longer show through behind it or respond to clicks along its edges.

- 2.5.28 — The Servers page now has a single Best node button at the top. We removed duplicate buttons from subscription and folder cards. You can still select all servers in a subscription with one click in the Best node dialog.

- 2.5.29 — Expanded AmneziaWG support. Go to Servers → Add → Import share links and paste an awg://, amneziawg:// or vpn:// link, or paste the configuration text. To load a file from your device, choose Import .conf file.
- WireGuard and AmneziaWG imports and exports now preserve all peers, their allowed IPs and keepalive intervals. You can edit the first peer and view the addresses of the others.
- Subscriptions now recognize AmneziaWG links and configurations with AWG settings. Compressed vpn:// links in subscriptions require the ucode-mod-zlib package. You can still import them manually without it.

- 2.5.30 — “Do not proxify torrents” now works in Global mode too. Detected BitTorrent, common peer ports and known trackers go direct even with a dedicated device or UDP exit.
- Intercepted DHT packets on arbitrary UDP ports are dropped before they enter the tunnel. Explicit blocks remain in force.
- Direct connections expose your ISP address to peers. Encrypted connections on arbitrary ports may go undetected.

- 2.5.31 — Temporary change, reversed for websites in 2.5.32. With “Do not proxify torrents” enabled, known torrent sites, trackers and their subdomains go direct. Sites and peers can see your ISP address. The DNS over VPN setting is respected.
- The installer reports when apk keeps a locally modified routing module instead of the update.

- 2.5.32 — Torrent websites follow the usual VPN rules again. “Do not proxify torrents” keeps detected peer traffic and known tracker connections direct even when the website is on the proxy list.

- 2.5.33 — Restored the classic overview layout. You can switch layouts in Settings.
- Fixed scrolling, traffic quota display and the routing mode selector on narrow screens.
- Click the active server name at the top to locate its card. Search now shows the match count.
- Server selection and automatic pool setup now pause and warn you when LuCI has pending changes.

- 2.5.34 — Navigate the LimCore menu and Settings links without reloading the page. Browser Back and Forward work across sections.
- Routing and DNS share a form. Switching between them preserves edits, and saving applies to both sections.
- The classic layout follows the selected LuCI theme. Removed the tab blur and the extra outline around the overview.

- 2.5.35 — Confirmation dialogs now open inside LimCore and follow your LuCI theme when you switch servers, turn off the VPN, update a subscription or perform other actions.
- Each button names its action. Choose Cancel or press Esc to close the dialog without making changes.

- 2.5.36 — Fixed ambiguous LuCI translations for switching servers, modes, update channels and core builds.

- 2.5.37 — Classic overview opens the active server’s folder or subscription and shows the number of online devices. Drag folder and subscription tabs to reorder them.
- A green highlight marks the active server. Ping and speed controls are larger, classic card actions stay in place, and the device picker shows colour-coded latency.
- DNS menus fit inside the LuCI form, scrollbars are easier to see, and the server confirmation can use an older translation catalogue.
- Speed checks show their current stage and move on sooner when a server does not respond.

- 2.5.38 — Fixed Xray subscriptions with a loopback fallback. Several countries could end up using the same fallback address and show “No response” on providers such as Sworkle. Refresh the subscription after installing this update, then run the ping test again.
- Removed the extra background behind server actions in the classic overview. Cards in each row now have the same height, and the divider stays in place on hover.

- 2.5.39 — If the default ping check times out or returns an error, LimCore tries another test site through the same server. This helps when only the test site is unreachable.
- VLESS XHTTP cards show the TCP connection time separately when the VPN check fails. TCP-only results do not affect best-server selection.

- 2.5.40 — In the classic layout, server lists and proxy rules scroll with the LuCI page. The desktop layout keeps its scrollable panels.
- Run ping and speed tests for any folder or subscription, even one with a single server. When searching, only matching nodes are tested.
- Low latency values appear in white on a brighter green background in both light and dark themes.
- Overview shows the LimCore and core versions immediately. The arrow opens About for manual update checks.
- The device VPN dialog uses compact cards again, with a green border around the selected mode.
