/*
 * LimCore: per-connection byte counters of hev-socks5-tunnel (see hev-flows.h).
 *
 * Sessions run on hev's task thread and only add to atomic counters; the
 * list itself is guarded by a mutex because the app reads it from its own
 * thread. Flows are freed only by that reader (or by a reset while the tunnel
 * is stopped), so a session never touches freed memory.
 */

#include <errno.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "hev-flows.h"

/* A tunnel that nobody reads stops tracking past this, it keeps working. */
#define MAX_FLOWS 16384

struct _HevFlow
{
    HevFlow *prev;
    HevFlow *next;
    int64_t id;
    int proto;
    int v6;
    uint8_t src[16];
    uint8_t dst[16];
    unsigned short sport;
    unsigned short dport;
    _Atomic uint64_t tx;
    _Atomic uint64_t rx;
    atomic_int closed;
};

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t added = PTHREAD_COND_INITIALIZER;
static HevFlow *head;
static int count;
static int pending;
/* Never reset: ids stay unique across tunnel restarts. */
static int64_t next_id = 1;

static void
copy_addr (uint8_t out[16], const ip_addr_t *addr, int *v6)
{
    memset (out, 0, 16);
#if LWIP_IPV6
    if (IP_IS_V6 (addr)) {
        memcpy (out, ip_2_ip6 (addr)->addr, 16);
        *v6 = 1;
        return;
    }
#endif
#if LWIP_IPV4
    memcpy (out + 12, &ip_2_ip4 (addr)->addr, 4);
#endif
    *v6 = 0;
}

static void
unlink_flow (HevFlow *flow)
{
    if (flow->prev)
        flow->prev->next = flow->next;
    else
        head = flow->next;
    if (flow->next)
        flow->next->prev = flow->prev;
    count--;
}

HevFlow *
hev_flow_open (int proto, const ip_addr_t *src, unsigned short sport,
               const ip_addr_t *dst, unsigned short dport)
{
    HevFlow *flow;
    int v6;

    flow = calloc (1, sizeof (HevFlow));
    if (!flow)
        return NULL;

    flow->proto = proto;
    copy_addr (flow->src, src, &v6);
    copy_addr (flow->dst, dst, &flow->v6);
    flow->v6 |= v6;
    flow->sport = sport;
    flow->dport = dport;

    pthread_mutex_lock (&lock);
    if (count >= MAX_FLOWS) {
        /* Nobody reads: let go of finished flows first. */
        HevFlow *f = head;
        while (f) {
            HevFlow *next = f->next;
            if (atomic_load (&f->closed)) {
                unlink_flow (f);
                free (f);
            }
            f = next;
        }
    }
    if (count >= MAX_FLOWS) {
        pthread_mutex_unlock (&lock);
        free (flow);
        return NULL;
    }
    flow->id = next_id++;
    flow->next = head;
    if (head)
        head->prev = flow;
    head = flow;
    count++;
    pending = 1;
    pthread_cond_signal (&added);
    pthread_mutex_unlock (&lock);

    return flow;
}

void
hev_flow_add_tx (HevFlow *flow, size_t bytes)
{
    if (flow)
        atomic_fetch_add_explicit (&flow->tx, bytes, memory_order_relaxed);
}

void
hev_flow_add_rx (HevFlow *flow, size_t bytes)
{
    if (flow)
        atomic_fetch_add_explicit (&flow->rx, bytes, memory_order_relaxed);
}

void
hev_flow_close (HevFlow *flow)
{
    if (flow)
        atomic_store_explicit (&flow->closed, 1, memory_order_release);
}

void
hev_flows_reset (void)
{
    HevFlow *flow;

    pthread_mutex_lock (&lock);
    flow = head;
    while (flow) {
        HevFlow *next = flow->next;
        free (flow);
        flow = next;
    }
    head = NULL;
    count = 0;
    pending = 0;
    pthread_cond_broadcast (&added);
    pthread_mutex_unlock (&lock);
}

#ifdef ANDROID

#define STRIDE 10

static int64_t
be64 (const uint8_t *p)
{
    uint64_t v = 0;
    int i;

    for (i = 0; i < 8; i++)
        v = (v << 8) | p[i];
    return (int64_t)v;
}

jlongArray
hev_flows_jni_get (JNIEnv *env, jobject thiz, jint wait_ms)
{
    jlong *buf = NULL;
    jlongArray res;
    HevFlow *flow;
    int n = 0;

    pthread_mutex_lock (&lock);
    if (!pending && wait_ms > 0) {
        struct timespec until;

        clock_gettime (CLOCK_REALTIME, &until);
        until.tv_sec += wait_ms / 1000;
        until.tv_nsec += (long)(wait_ms % 1000) * 1000000L;
        if (until.tv_nsec >= 1000000000L) {
            until.tv_sec++;
            until.tv_nsec -= 1000000000L;
        }
        while (!pending) {
            if (pthread_cond_timedwait (&added, &lock, &until) == ETIMEDOUT)
                break;
        }
    }
    pending = 0;

    if (count > 0)
        buf = malloc (sizeof (jlong) * STRIDE * count);
    flow = head;
    while (buf && flow) {
        HevFlow *next = flow->next;
        /* Read closed first: a closed flow's counters are final. */
        int closed = atomic_load_explicit (&flow->closed, memory_order_acquire);
        jlong *row = buf + STRIDE * n++;

        row[0] = flow->id;
        row[1] = flow->proto | (flow->v6 << 8) | (closed << 9);
        row[2] = be64 (flow->src);
        row[3] = be64 (flow->src + 8);
        row[4] = flow->sport;
        row[5] = be64 (flow->dst);
        row[6] = be64 (flow->dst + 8);
        row[7] = flow->dport;
        row[8] = (jlong)atomic_load_explicit (&flow->tx, memory_order_relaxed);
        row[9] = (jlong)atomic_load_explicit (&flow->rx, memory_order_relaxed);

        if (closed) {
            unlink_flow (flow);
            free (flow);
        }
        flow = next;
    }
    pthread_mutex_unlock (&lock);

    res = (*env)->NewLongArray (env, STRIDE * n);
    if (res && n)
        (*env)->SetLongArrayRegion (env, res, 0, STRIDE * n, buf);
    free (buf);

    return res;
}

#endif /* ANDROID */
