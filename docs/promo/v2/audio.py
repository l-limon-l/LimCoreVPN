"""Soundtrack for the LimCore promo, synthesized to the animation timeline (120 BPM, A minor).

python audio.py -> music.wav (48 kHz stereo, unnormalized; loudness is set by ffmpeg loudnorm at mux time)
"""
import wave
import numpy as np

SR = 48000
DUR = 25.0
N = int(SR * DUR)
rng = np.random.default_rng(42)
BEAT = 0.5

dry = np.zeros((2, N))
verb = np.zeros((2, N))      # reverb send
duck = np.zeros((2, N))      # music bus that is sidechained by the kick


def hz(m):
    return 440.0 * 2 ** ((m - 69) / 12)


def tt(n):
    return np.arange(n) / SR


def fft_filter(x, lo=None, hi=None, order=2):
    """zero-phase butterworth-like magnitude filter in the frequency domain"""
    X = np.fft.rfft(x)
    f = np.fft.rfftfreq(len(x), 1 / SR)
    H = np.ones_like(f)
    if hi:
        H *= 1 / np.sqrt(1 + (f / hi) ** (2 * order))
    if lo:
        H *= 1 / np.sqrt(1 + (lo / np.maximum(f, 1e-3)) ** (2 * order))
    return np.fft.irfft(X * H, len(x))


def pan2(x, p):
    """p in -1..1, constant power; p may be an array"""
    a = (np.asarray(p) + 1) * np.pi / 4
    return np.stack([x * np.cos(a), x * np.sin(a)])


def add(bus, t0, st):
    i = int(round(t0 * SR))
    if i >= N:
        return
    if i < 0:
        st = st[:, -i:]
        i = 0
    n = min(st.shape[1], N - i)
    bus[:, i:i + n] += st[:, :n]


def env_ad(n, a, d):
    t = tt(n)
    e = np.minimum(1, t / max(a, 1e-4)) * np.exp(-np.maximum(0, t - a) / d)
    return e


def saw(f, n, phase=0.0):
    ph = (phase + np.cumsum(np.full(n, f) if np.isscalar(f) else f) / SR) % 1.0
    return 2 * ph - 1


# ------------------------------------------------------------------ instruments
def kick(vel=1.0, dec=0.38):
    n = int(SR * 0.6)
    t = tt(n)
    f = 46 + 110 * np.exp(-t / 0.035)
    x = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-t / dec)
    click = fft_filter(rng.standard_normal(n), lo=1500, hi=6000) * np.exp(-t / 0.004) * 0.25
    return pan2(np.tanh(1.6 * (x + click)) * vel, 0)


def snare(vel=1.0, p=0.0, dec=0.16):
    n = int(SR * 0.5)
    t = tt(n)
    nz = fft_filter(rng.standard_normal(n), lo=900, hi=9000) * np.exp(-t / dec)
    tone = np.sin(2 * np.pi * 185 * t) * np.exp(-t / 0.05) * 0.5
    return pan2((nz * 0.55 + tone) * vel, p)


def clap(vel=1.0):
    n = int(SR * 0.4)
    t = tt(n)
    e = np.zeros(n)
    for k, o in enumerate([0, 0.011, 0.022]):
        e += np.where(t >= o, np.exp(-(t - o) / (0.008 if k < 2 else 0.12)), 0)
    nz = fft_filter(rng.standard_normal(n), lo=1100, hi=5000) * e
    return np.stack([nz * 0.9, nz * 0.85]) * vel * 0.6


def hat(vel=1.0, p=0.0, dec=0.035):
    n = int(SR * 0.2)
    t = tt(n)
    x = fft_filter(rng.standard_normal(n), lo=7000, hi=16000) * np.exp(-t / dec)
    return pan2(x * vel * 0.5, p)


def pluck(m, vel=1.0, p=0.0, bright=1.0, dur=0.9):
    n = int(SR * dur)
    t = tt(n)
    f = hz(m)
    x = np.zeros(n)
    for k in range(1, 10):
        if f * k > 15000:
            break
        x += np.sin(2 * np.pi * f * k * t + k) / k * np.exp(-t * (2.5 + k * 3.2 / bright))
    x *= np.minimum(1, t / 0.002)
    return pan2(x * vel * 0.35, p)


def bell(m, vel=1.0, p=0.0, dur=3.0):
    n = int(SR * dur)
    t = tt(n)
    f = hz(m)
    x = np.zeros(n)
    for r, a, d in [(1, 1, 1.6), (2.0, .5, 1.0), (2.76, .35, .7), (5.4, .2, .35), (8.93, .12, .18)]:
        x += a * np.sin(2 * np.pi * f * r * t) * np.exp(-t / d)
    x *= np.minimum(1, t / 0.003)
    return pan2(x * vel * 0.18, p)


def pad(notes, t0, t1, vel=1.0, cutoff=1800, att=0.25, rel=0.6):
    n = int(SR * (t1 - t0 + rel))
    t = tt(n)
    x = np.zeros((2, n))
    for m in notes:
        for d, p in [(-0.09, -0.6), (0.0, 0.0), (0.09, 0.6)]:
            f = hz(m + d)
            s = saw(f, n, phase=rng.random())
            x += pan2(s, p)
    e = np.minimum(1, t / att) * np.where(t < t1 - t0, 1, np.exp(-(t - (t1 - t0)) / (rel / 3)))
    for c in range(2):
        x[c] = fft_filter(x[c], hi=cutoff, order=2)
    return x * e * vel * 0.022 / max(1, len(notes) ** 0.5)


def bass(m, dur, vel=1.0):
    n = int(SR * (dur + 0.05))
    t = tt(n)
    f = hz(m)
    x = np.sin(2 * np.pi * f * t) + 0.35 * fft_filter(saw(f, n), hi=380)
    e = np.minimum(1, t / 0.006) * np.where(t < dur, 1, np.exp(-(t - dur) / 0.01)) * (0.75 + 0.25 * np.exp(-t / 0.08))
    return pan2(np.tanh(1.3 * x) * e * vel * 0.28, 0)


def whoosh(t0, dur, f0, f1, vel=1.0, p0=0.0, p1=0.0, curve=2.0):
    """noise through a moving band, rendered in short overlapped blocks"""
    n = int(SR * dur)
    nz = rng.standard_normal(n + 4096)
    out = np.zeros(n)
    blk = 1024
    win = np.hanning(blk * 2)
    for i in range(0, n, blk):
        u = i / n
        fc = f0 * (f1 / f0) ** u
        seg = nz[i:i + blk * 2]
        y = fft_filter(seg, lo=fc / 1.6, hi=fc * 1.6, order=2) * win
        out[i:i + blk * 2] += y[:max(0, min(blk * 2, n - i))] if i + blk * 2 > n else y
    u = np.linspace(0, 1, n)
    e = np.sin(np.pi * u ** (1 / curve)) ** 2
    return pan2(out * e * vel * 0.5, p0 + (p1 - p0) * u)


def impact(vel=1.0, sub_dec=1.2):
    n = int(SR * 2.5)
    t = tt(n)
    f = 32 + 60 * np.exp(-t / 0.12)
    sub = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-t / sub_dec)
    nz = fft_filter(rng.standard_normal(n), hi=2500) * np.exp(-t / 0.25) * 0.5
    crack = fft_filter(rng.standard_normal(n), lo=2000) * np.exp(-t / 0.03) * 0.3
    return pan2(np.tanh(1.4 * (sub + nz + crack)) * vel, 0)


def blip(f=2000, vel=1.0, p=0.0, dec=0.025):
    n = int(SR * 0.15)
    t = tt(n)
    x = np.sin(2 * np.pi * f * t) * np.exp(-t / dec) + fft_filter(rng.standard_normal(n), lo=3000) * np.exp(-t / 0.003) * 0.3
    return pan2(x * vel * 0.3, p)


def glitch(vel=1.0, p=0.0):
    n = int(SR * rng.uniform(0.02, 0.07))
    t = tt(n)
    f = rng.uniform(300, 2500)
    sq = np.sign(np.sin(2 * np.pi * f * t))
    crush = np.round(fft_filter(rng.standard_normal(n), lo=400) * 4) / 4
    x = (0.5 * sq + 0.5 * crush) * np.exp(-t / 0.03)
    return pan2(x * vel * 0.12, p)


# ------------------------------------------------------------------ arrangement
# chords per bar (2 s); in the features part one chord per second
AM, F, C, G = [57, 60, 64, 69], [53, 57, 60, 65], [55, 60, 64, 67], [55, 59, 62, 67]
ROOT = {id(AM): 33, id(F): 29, id(C): 36, id(G): 31}
prog_ = [(4, 6, AM), (6, 8, F), (8, 10, C), (10, 12, G), (12, 14, AM), (14, 16, F), (16, 18, C),
         (18, 19, AM), (19, 20, F), (20, 21, C), (21, 22, G)]

# --- intro 0–4: drone, glitches, riser
n = int(SR * 4.6)
t = tt(n)
dr = (np.sin(2 * np.pi * 55 * t) * 0.6 + fft_filter(saw(55.2, n) + saw(82.6, n) * 0.6, hi=420) * 0.5)
dr *= np.minimum(1, t / 1.2) * np.where(t < 4.0, 1, np.exp(-(t - 4.0) / 0.12))
dr *= 0.8 + 0.2 * np.sin(2 * np.pi * 0.7 * t)
add(dry, 0, pan2(dr * 0.4, 0))
add(verb, 0, pan2(dr * 0.1, 0))
for _ in range(26):
    tg = rng.uniform(0.4, 2.4)
    add(dry, tg, glitch(rng.uniform(0.5, 1.0), rng.uniform(-0.8, 0.8)))
# "heal" at 2.45 – network converges: soft rising tones
for i, m in enumerate([69, 72, 76, 81]):
    add(dry, 2.5 + i * 0.25, bell(m, 0.35, (-0.4, 0.4, -0.2, 0.2)[i], dur=1.5))
    add(verb, 2.5 + i * 0.25, bell(m, 0.5, 0, dur=1.5))
add(dry, 2.3, whoosh(2.3, 1.7, 300, 9000, 0.55, curve=0.6))
add(verb, 2.3, whoosh(2.3, 1.7, 300, 9000, 0.4, curve=0.6))
# pitch riser
n = int(SR * 1.6)
t = tt(n)
fr = 110 * (8 ** (t / 1.6))
rs = fft_filter(saw(fr, n), hi=3000) * (t / 1.6) ** 2
add(dry, 2.4, pan2(rs * 0.06, 0))

# --- drop 4.0
add(dry, 4.0, impact(0.95))
add(verb, 4.0, impact(0.35))

# --- pads
for t0, t1, ch in prog_:
    v = 0.55 if t0 < 8 else (0.8 if t0 < 18 else 0.9)
    cut = 1100 if t0 < 8 else (1700 if t0 < 12 else 2400)
    p = pad(ch, t0, t1, v, cutoff=cut, att=0.08 if t0 >= 18 else 0.3, rel=0.4)
    add(duck, t0, p)
    add(verb, t0, p * 0.5)

# --- arp plucks (16ths) 4–22
pat = [0, 2, 1, 3, 2, 0, 3, 1]
step = BEAT / 4
for t0, t1, ch in prog_:
    k = 0
    tk = t0
    while tk < t1 - 1e-6:
        if 5.45 <= tk < 7.0:       # ring fill: arp climbs instead
            tk += step
            k += 1
            continue
        m = ch[pat[k % 8]] + 12
        vel = (0.9 if k % 4 == 0 else 0.55) * (0.6 if tk < 8 else 1.0)
        br = 0.7 if tk < 8 else 1.2
        pl = pluck(m, vel, (-0.35, 0.35)[k % 2], bright=br)
        add(duck, tk, pl)
        add(verb, tk, pl * 0.45)
        tk += step
        k += 1

# --- kick 4–22 (quarter notes), sidechain envelope
kicks = [4.0 + i * BEAT for i in range(int((22 - 4) / BEAT))]
sc = np.ones(N)
for tk in kicks:
    v = 0.75 if tk < 8 else 1.0
    if 11.5 <= tk < 12.0:
        continue                  # gap before the match cut
    add(dry, tk, kick(v))
    i = int(tk * SR)
    m = min(N - i, int(SR * 0.45))
    sc[i:i + m] = np.minimum(sc[i:i + m], 1 - 0.4 * np.exp(-tt(m) / 0.11))

# --- bass 8–22 (8ths, offbeat-ish pulse)
for t0, t1, ch in prog_:
    if t0 < 8:
        continue
    r = ROOT[id(ch)]
    tk = t0
    k = 0
    while tk < t1 - 1e-6:
        if 11.5 <= tk < 12.0:
            tk += BEAT / 2
            k += 1
            continue
        oct_ = 12 if (k % 4 == 3 and t0 >= 12) else 0
        add(duck, tk, bass(r + oct_, BEAT / 2 * 0.85, 0.9 if k % 2 else 0.75))
        tk += BEAT / 2
        k += 1

# --- hats 8–22, claps 12–22
for i in range(int((22 - 8) / (BEAT / 2))):
    th = 8 + i * BEAT / 2
    if 11.5 <= th < 12.0:
        continue
    off = i % 2 == 1
    v = (0.55 if off else 0.3) * (0.7 if th < 12 else 1.0)
    add(dry, th, hat(v, 0.25 if off else -0.2))
    if th >= 12 and off and i % 4 == 3:
        add(dry, th + BEAT / 4, hat(0.18, 0.4))   # 16th ghost
for i in range(int((22 - 12) / BEAT)):
    tb = 12 + i * BEAT
    if i % 2 == 1:
        add(dry, tb, clap(0.8))
        add(verb, tb, clap(0.35))

# --- UI: tap at 5.5, ring fill 5.5–7.0, connected chime 7.0
add(dry, 5.5, blip(1800, 1.0, 0.1))
add(dry, 5.5, blip(900, 0.6, 0.1, dec=0.05))
for k in range(12):                     # climbing arp during the fill
    tk = 5.5 + k * step
    m = [57, 60, 64, 69, 72, 76][k % 6] + 12 * (k // 6)
    pl = pluck(m, 0.45 + 0.04 * k, (-0.3, 0.3)[k % 2], bright=1.3)
    add(duck, tk, pl)
    add(verb, tk, pl * 0.5)
n = int(SR * 1.5)
t = tt(n)
sw = fft_filter(saw(220 * (4 ** (t / 1.5)), n), hi=2500) * (t / 1.5) ** 1.5 * 0.05
add(dry, 5.5, pan2(sw, 0))
for i, m in enumerate([69, 76, 81, 88]):
    add(dry, 7.0 + i * 0.03, bell(m, 0.9 - i * 0.12, (-0.3, 0.3, -0.15, 0.15)[i]))
    add(verb, 7.0, bell(m, 0.7, 0))
add(dry, 7.0, impact(0.25, sub_dec=0.4))

# --- ping ticks: rows at 8.75 + i*0.25
for i in range(9):
    tp = 8.75 + i * 0.25
    add(dry, tp, blip(1400 + i * 110, 0.9, -0.3 + i * 0.075, dec=0.02))
    add(verb, tp, blip(1400 + i * 110, 0.3, 0))
# best server picked (10.6)
add(dry, 10.75, bell(81, 0.5, 0.2, dur=1.6))
add(verb, 10.75, bell(81, 0.5, 0, dur=1.6))

# --- match cut 12.0: swoosh L→R into a hit
add(dry, 11.45, whoosh(11.45, 0.6, 400, 7000, 0.8, -0.9, 0.2, curve=0.5))
add(dry, 12.0, whoosh(12.0, 0.7, 6000, 500, 0.5, 0.2, 0.9, curve=2.5))
add(dry, 12.0, impact(0.55, sub_dec=0.6))
add(verb, 12.0, impact(0.2))
# laptop move / phone slide-in
add(dry, 12.9, whoosh(12.9, 1.0, 250, 2500, 0.3, -0.5, -0.1))
add(dry, 13.45, whoosh(13.45, 0.6, 600, 6000, 0.4, 0.9, 0.4, curve=0.7))
add(dry, 14.4, whoosh(14.4, 0.8, 1500, 9000, 0.18, -0.2, 0.6, curve=0.8))  # link line draws
for i in range(3):                        # data packets travelling along the line
    add(dry, 15.0 + i, blip(2600, 0.35, 0.5, dec=0.04))

# --- features 18–22: a hit on every second
for i in range(4):
    th = 18 + i
    add(dry, th, impact(0.45 + 0.05 * i, sub_dec=0.35))
    add(dry, th, snare(0.55))
    add(verb, th, snare(0.4))
    add(dry, th - 0.28, whoosh(th - 0.28, 0.3, 800, 8000, 0.35, curve=0.4))
# fill into the outro
for k in range(8):
    tk = 21.5 + k * BEAT / 8
    add(dry, tk, snare(0.25 + 0.06 * k, (-0.3, 0.3)[k % 2], dec=0.08))

# --- outro 22: final impact + chord, then tail
add(dry, 22.0, impact(1.0, sub_dec=1.6))
add(verb, 22.0, impact(0.4))
fin = pad([45, 57, 64, 69, 71, 76], 22.0, 23.2, 1.1, cutoff=2600, att=0.02, rel=1.8)
add(dry, 22.0, fin)
add(verb, 22.0, fin * 0.8)
for i, m in enumerate([69, 76, 81, 83, 88]):
    add(dry, 22.0 + i * 0.04, bell(m, 0.8 - 0.1 * i, (-0.4, 0.4, -0.2, 0.2, 0)[i], dur=3.0))
    add(verb, 22.0, bell(m, 0.6, 0, dur=3.0))
add(dry, 22.6, bell(93, 0.35, 0.2, dur=1.6))     # check mark
add(dry, 23.3, blip(1200, 0.6, 0, dec=0.06))       # CTA
add(verb, 23.3, blip(1200, 0.4, 0, dec=0.06))

# ------------------------------------------------------------------ mix
dry += duck * sc
# reverb: stereo exponentially decaying noise IR
ir_n = int(SR * 2.8)
it = tt(ir_n)
ir = np.stack([rng.standard_normal(ir_n), rng.standard_normal(ir_n)]) * np.exp(-it / 0.55)
ir[:, :int(SR * 0.012)] = 0
for c in range(2):
    ir[c] = fft_filter(ir[c], lo=200, hi=6500)
ir /= np.sqrt((ir ** 2).sum(axis=1, keepdims=True))
L = N + ir_n
wet = np.stack([np.fft.irfft(np.fft.rfft(verb[c], L) * np.fft.rfft(ir[c], L), L)[:N] for c in range(2)])
mix = dry + wet * 0.55

# gentle glue: soft clip, highpass rumble, fade at the very end
for c in range(2):
    mix[c] = fft_filter(mix[c], lo=28, order=2)
mix /= np.percentile(np.abs(mix), 99.95) / 0.8
mix = np.tanh(mix)
te = np.arange(N) / SR
mix *= np.clip((DUR - te) / 0.35, 0, 1)       # silence exactly at 25.0
mix *= np.clip(te / 0.05, 0, 1)
mix /= np.max(np.abs(mix)) / 0.89

pcm = (mix.T * 32767).astype('<i2')
with wave.open('music.wav', 'wb') as w:
    w.setnchannels(2)
    w.setsampwidth(2)
    w.setframerate(SR)
    w.writeframes(pcm.tobytes())
print('music.wav', mix.shape, 'peak', np.max(np.abs(mix)))
