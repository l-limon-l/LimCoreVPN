// Score for the LimCore film v4: a soft groove (96 BPM, A minor) with UI hits on the beat.
// node audio.mjs -> music.wav (48 kHz stereo).
import { writeFileSync } from 'fs';

const SR = 48000, DUR = 30, N = SR * DUR;
const B = 60 / 72, BAR = 4 * B;
const dryL = new Float32Array(N), dryR = new Float32Array(N), wetL = new Float32Array(N), wetR = new Float32Array(N);
let seed = 7;
const rnd = () => { seed = (seed * 1664525 + 1013904223) >>> 0; return seed / 4294967296; };
const noise = () => rnd() * 2 - 1;
const hz = m => 440 * 2 ** ((m - 69) / 12);
const TAU = Math.PI * 2;

/** Adds a mono voice (Float32Array) at t0 with pan p (-1..1), dry gain and reverb send. */
function put(buf, t0, p = 0, gain = 1, send = 0.3) {
  const i0 = Math.round(t0 * SR), a = (p + 1) * Math.PI / 4, gl = Math.cos(a) * gain, gr = Math.sin(a) * gain;
  for (let i = 0; i < buf.length; i++) {
    const j = i0 + i; if (j < 0) continue; if (j >= N) break;
    const v = buf[i]; dryL[j] += v * gl; dryR[j] += v * gr; wetL[j] += v * gl * send; wetR[j] += v * gr * send;
  }
}
function lowpass(buf, fc) { const a = 1 - Math.exp(-TAU * fc / SR); let y = 0; for (let i = 0; i < buf.length; i++) { y += a * (buf[i] - y); buf[i] = y; } return buf; }
function highpass(buf, fc) { const a = 1 - Math.exp(-TAU * fc / SR); let y = 0; for (let i = 0; i < buf.length; i++) { y += a * (buf[i] - y); buf[i] -= y; } return buf; }

// ---------------------------------------------------------------- instruments
/** Felt piano: slightly inharmonic partials, two detuned strings, soft hammer. */
function piano(m, vel = 0.5, dur = 4.5) {
  const n = Math.round(dur * SR), out = new Float32Array(n), f = hz(m), Bi = 0.00032;
  const decay = 1 + Math.max(0, m - 60) / 30;
  for (const det of [1, 1.0011]) {
    for (let k = 1; k <= 12; k++) {
      const fk = f * det * k * Math.sqrt(1 + Bi * k * k); if (fk > 9000) break;
      const amp = Math.pow(k, -1.35) * Math.pow(vel, 0.35 + k * 0.12) * 0.5;
      const dk = (0.55 + 0.42 * k) * decay, ph = rnd() * TAU, w = TAU * fk / SR;
      for (let i = 0; i < n; i++) out[i] += amp * Math.sin(ph + w * i) * Math.exp(-dk * i / SR);
    }
  }
  for (let i = 0; i < Math.min(n, 400); i++) out[i] += noise() * 0.03 * vel * Math.exp(-i / 60);
  for (let i = 0; i < n; i++) { const t = i / SR; out[i] *= Math.min(1, t / 0.004) * (t > dur - 0.4 ? (dur - t) / 0.4 : 1); }
  return lowpass(out, 1400 + 4200 * vel);
}
/** Glassy bell: inharmonic partials, long ring. */
function bell(m, vel = 0.4, dur = 3.5) {
  const n = Math.round(dur * SR), out = new Float32Array(n), f = hz(m);
  for (const [r, a, d] of [[1, 1, 2.2], [2, .35, 1.4], [2.76, .22, .9], [5.4, .1, .45], [8.93, .05, .25]]) {
    const w = TAU * f * r / SR; for (let i = 0; i < n; i++) out[i] += a * Math.sin(w * i) * Math.exp(-i / SR / d);
  }
  for (let i = 0; i < n; i++) out[i] *= vel * 0.22 * Math.min(1, i / SR / 0.003);
  return out;
}
/** Warm pad: additive saws, three detuned voices per note, slow attack and release. */
function pad(notes, dur, att = 1.4, rel = 1.6, bright = 1) {
  const n = Math.round((dur + rel) * SR), L = new Float32Array(n), R = new Float32Array(n);
  for (const m of notes) for (const [cents, pan] of [[-7, -.7], [0, 0], [7, .7]]) {
    const f = hz(m) * 2 ** (cents / 1200), gl = Math.cos((pan + 1) * Math.PI / 4), gr = Math.sin((pan + 1) * Math.PI / 4);
    for (let k = 1; k <= 14; k++) {
      const fk = f * k; const cut = 1100 * bright; const amp = (1 / k) / Math.sqrt(1 + (fk / cut) ** 4); if (amp < 0.004) break;
      const w = TAU * fk / SR, ph = rnd() * TAU, vib = 0.0006 * (rnd() + .5);
      for (let i = 0; i < n; i++) { const v = amp * Math.sin(ph + w * i * (1 + vib * Math.sin(i / SR * 0.9 + k))); L[i] += v * gl; R[i] += v * gr; }
    }
  }
  const g = 0.06 / Math.sqrt(notes.length);
  for (let i = 0; i < n; i++) { const t = i / SR; const e = Math.min(1, t / att) ** 2 * (t > dur ? Math.exp(-(t - dur) / (rel / 3)) : 1); L[i] *= e * g; R[i] *= e * g; }
  return [L, R];
}
function putStereo([L, R], t0, gain = 1, send = 0.5) {
  const i0 = Math.round(t0 * SR);
  for (let i = 0; i < L.length; i++) { const j = i0 + i; if (j < 0 || j >= N) continue;
    dryL[j] += L[i] * gain; dryR[j] += R[i] * gain; wetL[j] += L[i] * gain * send; wetR[j] += R[i] * gain * send; }
}
function sub(m, dur = 3.2, vel = 0.5) {
  const n = Math.round(dur * SR), out = new Float32Array(n), w = TAU * hz(m) / SR;
  for (let i = 0; i < n; i++) { const t = i / SR; out[i] = Math.sin(w * i) * vel * Math.min(1, t / 0.05) * Math.exp(-t / 1.6) * (t > dur - .3 ? (dur - t) / .3 : 1); }
  return out;
}
function kick(vel = 0.35) {
  const n = Math.round(0.6 * SR), out = new Float32Array(n); let ph = 0;
  for (let i = 0; i < n; i++) { const t = i / SR; ph += TAU * (46 + 50 * Math.exp(-t / 0.04)) / SR; out[i] = Math.sin(ph) * Math.exp(-t / 0.28) * vel; }
  return lowpass(out, 300);
}
function shaker(vel = 0.05) {
  const n = Math.round(0.12 * SR), out = new Float32Array(n);
  for (let i = 0; i < n; i++) { const t = i / SR; out[i] = noise() * Math.min(1, t / 0.012) * Math.exp(-t / 0.035) * vel; }
  return highpass(lowpass(out, 9000), 4500);
}
function click(vel = 0.3, f = 2200) {
  const n = Math.round(0.08 * SR), out = new Float32Array(n), w = TAU * f / SR;
  for (let i = 0; i < n; i++) { const t = i / SR; out[i] = (Math.sin(w * i) * 0.6 + noise() * 0.4) * Math.exp(-t / 0.008) * vel; }
  return lowpass(out, 6000);
}
/** Breathy swell: noise through a resonant band that sweeps, rising or falling. */
function swell(dur, f0, f1, vel = 0.2, shape = 2) {
  const n = Math.round(dur * SR), out = new Float32Array(n); let lp = 0, bp = 0;
  for (let i = 0; i < n; i++) {
    const u = i / n, fc = f0 * (f1 / f0) ** u, F = 2 * Math.sin(Math.PI * Math.min(fc, 12000) / SR), q = 0.35;
    const x = noise(); lp += F * bp; const hp = x - lp - q * bp; bp += F * hp;
    out[i] = bp * vel * (f1 > f0 ? u ** shape : (1 - u) ** shape) * Math.min(1, i / (SR * .02));
  }
  return out;
}

// ---------------------------------------------------------------- groove instruments
function kickP(vel = 0.8) {
  const n = Math.round(0.5 * SR), out = new Float32Array(n); let ph = 0;
  for (let i = 0; i < n; i++) { const t = i / SR; ph += TAU * (48 + 85 * Math.exp(-t / 0.03)) / SR;
    out[i] = Math.tanh(1.4 * Math.sin(ph) * Math.exp(-t / 0.26)) * vel + noise() * Math.exp(-t / 0.003) * 0.12 * vel; }
  return lowpass(out, 2500);
}
function clap(vel = 0.5) {
  const n = Math.round(0.35 * SR), out = new Float32Array(n);
  for (let i = 0; i < n; i++) { const t = i / SR; let e = 0;
    for (const [o, d] of [[0, .006], [.011, .006], [.022, .13]]) if (t >= o) e += Math.exp(-(t - o) / d);
    out[i] = noise() * e * vel; }
  return highpass(lowpass(out, 3800), 900);
}
function hat(vel = 0.12, open = false) {
  const n = Math.round((open ? 0.3 : 0.08) * SR), out = new Float32Array(n);
  for (let i = 0; i < n; i++) { const t = i / SR; out[i] = noise() * Math.exp(-t / (open ? 0.09 : 0.022)) * vel; }
  return highpass(lowpass(out, 14000), 7000);
}
/** Electric piano: two-operator FM with a decaying index, a little tremolo. */
function rhodes(m, vel = 0.4, dur = 1.6) {
  const n = Math.round(dur * SR), out = new Float32Array(n), f = hz(m);
  for (let i = 0; i < n; i++) { const t = i / SR, I = 1.6 * vel * Math.exp(-t / 0.35) + 0.15;
    const v = Math.sin(TAU * f * t + I * Math.sin(TAU * f * t)) + 0.25 * Math.sin(TAU * 2 * f * t) * Math.exp(-t / 0.6);
    out[i] = v * vel * 0.25 * Math.exp(-t / 1.1) * Math.min(1, t / 0.004) * (1 + 0.12 * Math.sin(TAU * 4.5 * t)) * (t > dur - .15 ? (dur - t) / .15 : 1); }
  return lowpass(out, 3200);
}
function bass(m, dur, vel = 0.5) {
  const n = Math.round((dur + 0.04) * SR), out = new Float32Array(n), f = hz(m);
  for (let i = 0; i < n; i++) { const t = i / SR;
    const e = Math.min(1, t / 0.008) * (t < dur ? 1 : Math.exp(-(t - dur) / 0.012)) * (0.8 + 0.2 * Math.exp(-t / 0.1));
    out[i] = Math.tanh(1.6 * (Math.sin(TAU * f * t) + 0.3 * Math.sin(TAU * 2 * f * t))) * e * vel; }
  return lowpass(out, 900);
}
function impact(vel = 0.8, d = 1.2) {
  const n = Math.round(2.2 * SR), out = new Float32Array(n); let ph = 0;
  for (let i = 0; i < n; i++) { const t = i / SR; ph += TAU * (30 + 70 * Math.exp(-t / 0.1)) / SR;
    out[i] = (Math.sin(ph) * Math.exp(-t / d) + noise() * 0.35 * Math.exp(-t / 0.18)) * vel; }
  return lowpass(out, 1800);
}

// ---------------------------------------------------------------- arrangement (96 BPM, A minor: Am7 – Fmaj7 – C – G6)
const BT = 60 / 96, BR = 4 * BT, BEAT = k => k * BT;
const CHORDS = [[[57, 60, 64, 67], 33], [[53, 57, 60, 64], 29], [[55, 60, 64, 67], 36], [[55, 59, 62, 64], 31]];
const T_POP = BEAT(.5), T_IRIS = BEAT(3), PRESS = BEAT(9), CONN = BEAT(11), WHIP1 = BEAT(12), FOLD = BEAT(13), UNFOLD = BEAT(15),
  WHIP2 = BEAT(16), SPLIT = BEAT(17), SPLIT2 = BEAT(20), BACKD = BEAT(22), TO_SET = BEAT(24), SW1 = BEAT(26), SW2 = BEAT(27),
  BREAK = BEAT(28), A_SIDE = BEAT(32), PLUS = BEAT(33), A_CLOSE = BEAT(35), A_PRESS = BEAT(36), A_CONN = BEAT(38), MONT = BEAT(40), END = BEAT(44);
const section = b => b === 0 ? 'intro' : b <= 3 ? 'groove' : b <= 5 ? 'theme' : b <= 9 ? 'groove2' : b === 10 ? 'mont' : 'end';

for (let b = 0; b < 12; b++) {
  const t0 = b * BR, [notes, root] = CHORDS[b % 4], sec = section(b);
  // pads everywhere, darker in the theme bars
  putStereo(pad(sec === 'end' ? [57, 60, 64, 71, 76] : notes, sec === 'end' ? 2.6 : BR + .1, b === 0 ? 1.8 : .5, sec === 'end' ? 1.4 : .8, sec === 'theme' ? .7 : 1),
    t0 - (b ? .1 : 0), sec === 'intro' ? .45 : sec === 'end' ? .9 : .6, .45);
  if (sec === 'intro' || sec === 'end') continue;
  const full = sec === 'groove' || sec === 'groove2' || sec === 'mont';
  for (let k = 0; k < 16; k++) {           // 16th steps
    const t = t0 + k * BT / 4 + (k % 2 ? 0.022 : 0);   // a little swing
    // kick: 1, 3 and the "and" of 2 in the groove; only 1 in the theme bars
    if (full && (k === 0 || k === 8 || k === 6 || (sec === 'groove2' && k === 14))) put(kickP(k === 6 || k === 14 ? .55 : .85), t, 0, .9, .03);
    if (sec === 'theme' && k === 0) put(kickP(.6), t, 0, .9, .05);
    // clap on 2 and 4 (from the second groove bar)
    if (full && (k === 4 || k === 12) && (b >= 2)) put(clap(.42), t, .05, 1, .25);
    // hats: closed 16ths with accents, an open one on the "and" of 4
    if (full) put(hat(k % 4 === 2 ? .13 : k % 2 ? .05 : .08, sec === 'groove2' && k === 14), t, k % 2 ? .3 : -.2, 1, .05);
    if (sec === 'theme' && k % 4 === 2) put(hat(.05), t, .3, 1, .2);
    // bass
    const pat = sec === 'theme' ? [0] : [0, 3, 6, 10, 11, 14];
    if (pat.includes(k)) put(bass(root + (k === 11 ? 12 : 0), sec === 'theme' ? BR * .9 : BT * (k === 0 ? .7 : .4), sec === 'theme' ? .38 : .45), t, 0, 1, .02);
    // electric piano stabs on the offbeats, held chords in the theme bars
    if (!(sec === 'theme') && (k === 2 || k === 7 || k === 10)) notes.forEach((m, j) => put(rhodes(m + 12, .32, .9), t + j * .008, -.3 + j * .2, .8, .35));
  }
  if (sec === 'theme') notes.forEach((m, j) => put(rhodes(m + 12, .38, BR), t0 + j * .03, -.3 + j * .2, .9, .5));
}

// intro: the icon appears, its name, the window opens out of it
put(impact(.45, .8), T_POP, 0, 1, .3); [81, 88].forEach((m, i) => put(bell(m, .45, 2.5), T_POP + i * .05, i ? .3 : -.3, .9, .6));
put(click(.2, 2600), T_POP + .4, .2, 1, .2);
put(swell(1.2, 400, 6000, .1, 1.8), T_IRIS - 1.0, 0, 1, .5);
put(swell(.6, 5000, 600, .08, 1.5), T_IRIS + .05, 0, 1, .4);
// Windows: press, connect, whip, fold
put(click(.35, 1500), PRESS, .1, 1, .2); put(swell(CONN - PRESS, 300, 4000, .07, 1.6), PRESS, 0, 1, .5);
[76, 81, 84, 88].forEach((m, i) => put(bell(m, .5 - i * .06), CONN + i * .025, -.3 + i * .2, .9, .6));
for (const [t, a, b] of [[WHIP1 - .1, 800, 7000], [WHIP2 - .1, 7000, 700], [BREAK - .15, 600, 6000]]) put(swell(.5, a, b, .12, 1.2), t, 0, 1, .3);
put(click(.25, 1900), FOLD, .2, 1, .1); [76, 72].forEach((m, i) => put(bell(m, .3, 1.2), FOLD + i * .07, .2, .8, .4));
put(click(.25, 2100), UNFOLD, .2, 1, .1); [72, 76].forEach((m, i) => put(bell(m, .3, 1.2), UNFOLD + i * .07, .2, .8, .4));
// the two themes: the slider sweeps
for (const [t, d] of [[SPLIT, .6], [SPLIT2, .5], [BACKD, .7]]) { put(swell(d + .2, 1200, 6000, .07, 1.2), t - .1, -.3, 1, .4); put(click(.18, 2400), t, 0, 1, .2); }
// settings: the page change and two switches
put(swell(.5, 3000, 800, .07, 1.2), TO_SET - .05, 0, 1, .3);
for (const t of [SW1, SW2]) { put(click(.32, 2300), t, .3, 1, .15); put(bell(88, .2, .8), t + .02, .3, .7, .3); }
// the window comes apart, the phone rises
put(impact(.6, .9), BREAK, 0, 1, .3);
// Android: menu, press, connect
put(click(.3, 2100), PLUS, .3, 1, .2); put(bell(83, .25, 1.5), PLUS + .03, .3, .8, .5);
put(click(.22, 2100), A_CLOSE, .3, 1, .15);
put(click(.35, 1500), A_PRESS, .1, 1, .2); put(swell(A_CONN - A_PRESS, 300, 4000, .07, 1.6), A_PRESS, 0, 1, .5);
[72, 76, 79, 84].forEach((m, i) => put(bell(m, .5 - i * .06), A_CONN + i * .025, -.3 + i * .2, .9, .6));
// montage: a hit on every cut, then a rise into the end
for (let k = 0; k < 4; k++) { put(impact(.35, .4), MONT + BEAT(k), 0, 1, .2); put(swell(.3, 900, 8000, .08, .6), MONT + BEAT(k) - .28, 0, 1, .2); }
put(swell(BEAT(4), 300, 9000, .1, 2.4), MONT, 0, 1, .4);
for (let k = 0; k < 8; k++) put(clap(.18 + k * .03), END - BEAT(1) + k * BT / 8, k % 2 ? .2 : -.2, 1, .2);
// end: the icon again, a last chord
put(impact(.8, 1.4), END, 0, 1, .35);
[45, 57, 64, 67, 71, 76].forEach((m, i) => put(piano(m, .5, 2.4), END + i * .04, -.4 + i * .16, .8, .6));
[88, 93].forEach((m, i) => put(bell(m, .35, 2.4), END + .25 + i * .1, i ? .3 : -.3, .8, .7));

// ---------------------------------------------------------------- reverb (Freeverb) and mix
function freeverb(inp, spread) {
  const sc = SR / 44100, combs = [1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617].map(d => Math.round((d + spread) * sc));
  const aps = [556, 441, 341, 225].map(d => Math.round((d + spread) * sc));
  const out = new Float32Array(N), room = 0.9, damp = 0.35;
  for (const d of combs) { const buf = new Float32Array(d); let idx = 0, store = 0;
    for (let i = 0; i < N; i++) { const y = buf[idx]; store = y * (1 - damp) + store * damp; buf[idx] = inp[i] * 0.015 + store * room; out[i] += y; idx = (idx + 1) % d; } }
  for (const d of aps) { const buf = new Float32Array(d); let idx = 0;
    for (let i = 0; i < N; i++) { const b = buf[idx]; const x = out[i]; buf[idx] = x + b * 0.5; out[i] = b - x; idx = (idx + 1) % d; } }
  return out;
}
const rL = freeverb(wetL, 0), rR = freeverb(wetR, 23);
const L = new Float32Array(N), R = new Float32Array(N);
let peak = 0;
for (let i = 0; i < N; i++) { L[i] = dryL[i] + rL[i] * 1.6; R[i] = dryR[i] + rR[i] * 1.6; }
highpass(L, 30); highpass(R, 30);
for (let i = 0; i < N; i++) { const t = i / SR, f = Math.min(1, (DUR - t) / 1.4); L[i] *= f; R[i] *= f; peak = Math.max(peak, Math.abs(L[i]), Math.abs(R[i])); }
const g = 0.89 / peak;
const pcm = Buffer.alloc(44 + N * 4);
pcm.write('RIFF', 0); pcm.writeUInt32LE(36 + N * 4, 4); pcm.write('WAVE', 8); pcm.write('fmt ', 12);
pcm.writeUInt32LE(16, 16); pcm.writeUInt16LE(1, 20); pcm.writeUInt16LE(2, 22); pcm.writeUInt32LE(SR, 24);
pcm.writeUInt32LE(SR * 4, 28); pcm.writeUInt16LE(4, 32); pcm.writeUInt16LE(16, 34); pcm.write('data', 36); pcm.writeUInt32LE(N * 4, 40);
for (let i = 0; i < N; i++) {
  pcm.writeInt16LE(Math.max(-32767, Math.min(32767, Math.round(Math.tanh(L[i] * g * 1.05) * 32767))), 44 + i * 4);
  pcm.writeInt16LE(Math.max(-32767, Math.min(32767, Math.round(Math.tanh(R[i] * g * 1.05) * 32767))), 46 + i * 4);
}
writeFileSync('music.wav', pcm);
console.log('music.wav written, peak', peak.toFixed(3));
