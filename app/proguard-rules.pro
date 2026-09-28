# gomobile-generated bindings are called from native code via JNI.
-keep class go.** { *; }
-keep class libcore.** { *; }
# hev-socks5-tunnel finds this class by name in JNI_OnLoad and registers its natives.
-keep class com.limcore.vpn.tunnel.HevTunnel { native <methods>; }
