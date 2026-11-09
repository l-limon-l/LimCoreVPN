ByeDPI and Zapret are removed: LimCore on the router is now a VPN app only. The "DPI bypass" page, the ByeDPI and Zapret tiles on the Overview and their installer steps are gone.
If ByeDPI or Zapret was the main node, LimCore switches by itself to "Best node" (when it is set up) or to the first node in the list. Site lists that went through ByeDPI or Zapret now go through the main node, and custom routing rules that used them go direct.
The byedpi and zapret2 packages stay on the router, but LimCore no longer starts them. If you don't need them, remove them in "System → Software".
