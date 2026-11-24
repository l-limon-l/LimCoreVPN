Server links are now read the same way when pasted on the node page and in subscriptions. `socks5://` links are accepted, and a link without a port gets the protocol's usual one.
Fixed: user names and passwords with special characters (such as `@`, `:`, `/` as %-codes) were lost when a link was imported.
Fixed: Trojan links pasted on the node page lost REALITY, ALPN and the TLS fingerprint; XHTTP links from subscriptions lost their padding settings; TUIC and Hysteria2 ignored the permission for insecure TLS.
