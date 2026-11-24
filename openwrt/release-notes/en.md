Subscription updates and the firewall rules were rewritten. Nodes, their order, groups and the selected node are kept on an update; a node the provider only renamed stays the same node.
DNS queries over TCP now go through the router too, as those over UDP do: "LimCore → DNS".
The folder you put a subscription's node in is no longer reset by an update.
Fixed: WireGuard and TUIC nodes from sing-box subscriptions lost their public key and 0-RTT.
Fixed: the certificate upload buttons on the node and server pages.
