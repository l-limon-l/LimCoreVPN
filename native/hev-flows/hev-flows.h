/*
 * LimCore: per-connection byte counters of hev-socks5-tunnel, for the
 * "App traffic" screen. Not part of hev itself: app/build.gradle.kts copies
 * this file and hev-flows.c into a build copy of hev's sources and hooks the
 * sessions into them (task prepareHevSources).
 *
 * Every TCP/UDP session gets a flow with the app's side of the connection
 * (source address and port inside the tun) and its destination; the app asks
 * Android which uid owns that pair (ConnectivityManager.getConnectionOwnerUid).
 */

#ifndef __HEV_FLOWS_H__
#define __HEV_FLOWS_H__

#include <stddef.h>

#include <lwip/ip_addr.h>

typedef struct _HevFlow HevFlow;

/* Proto is 6 (TCP) or 17 (UDP); src is the app's side. NULL when full. */
HevFlow *hev_flow_open (int proto, const ip_addr_t *src, unsigned short sport,
                        const ip_addr_t *dst, unsigned short dport);
/* App → network bytes. */
void hev_flow_add_tx (HevFlow *flow, size_t bytes);
/* Network → app bytes. */
void hev_flow_add_rx (HevFlow *flow, size_t bytes);
/* The session is gone; the flow is freed after the app has read it once more. */
void hev_flow_close (HevFlow *flow);

/* Drops every flow (a new tunnel starts). */
void hev_flows_reset (void);

#ifdef ANDROID
#include <jni.h>
/*
 * HevTunnel.TProxyGetFlows(waitMs): waits up to waitMs for a new flow (0: no
 * wait), then returns every flow, 10 longs each:
 * id, proto | v6 << 8 | closed << 9, source (2 longs, big-endian address;
 * IPv4 in the low 32 bits of the second), source port, destination (2 longs),
 * destination port, tx bytes, rx bytes. Closed flows are returned once.
 */
jlongArray hev_flows_jni_get (JNIEnv *env, jobject thiz, jint wait_ms);
#endif

#endif /* __HEV_FLOWS_H__ */
