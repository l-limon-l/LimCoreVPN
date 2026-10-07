// Calm score for the LimCore film: felt piano, warm pads, a soft pulse and glassy UI notes,
// placed on the film's timeline (72 BPM, F major). node audio.mjs -> music.wav (48 kHz stereo).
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

// ---------------------------------------------------------------- arrangement
const CH = [
  [[53, 57, 60, 64], 29], [[52, 57, 60, 67], 33], [[50, 53, 57, 60, 64], 38], [[46, 53, 57, 62], 34],
  [[50, 55, 58, 62, 69], 31], [[52, 57, 60, 67], 33], [[53, 57, 60, 62], 34], [[53, 55, 60, 65], 36], [[53, 57, 60, 64, 67], 29],
];
CH.forEach(([notes, bass], b) => {
  const t0 = b * BAR, last = b === CH.length - 1;
  const bright = [.7, .8, .9, 1, .75, .95, 1.05, 1.1, 1.2][b], gain = [.55, .7, .8, .85, .9, .9, .95, .9, 1][b];
  putStereo(pad(notes, last ? 2.6 : BAR + .2, b === 0 ? 2.2 : 1.1, last ? 1.6 : 1.4, bright), t0 - (b ? .25 : 0), gain, .55);
  if (b >= 2) put(sub(bass + 12, last ? 3.3 : 3.2, b === 4 ? .5 : .32), t0, 0, 1, 0.05);
});

// opening: the window's outlines draw themselves, one soft high note each
[72, 76, 77, 81, 84, 88, 91].forEach((m, i) => put(piano(m, .22, 3), .25 + i * .2, (i % 2 ? .35 : -.35), .55, .6));
put(swell(1.4, 600, 5000, .05, 1.5), 1.4, 0, 1, .7);
[65, 69, 72, 76].forEach((m, i) => put(piano(m, .32), 2.6 + i * .045, -.2 + i * .13, .7, .5));
// bar 1: a phrase, then the subscription folds (falling) and unfolds (rising)
put(piano(69, .4), 3.333, -.1, .8, .45);
const FOLD = 5.5 * B, UNFOLD = 6.5 * B, PRESS = 8 * B, CONN = 10 * B;
put(click(.22, 1800), FOLD, .2, 1, .2);
[79, 76, 72].forEach((m, i) => put(piano(m, .3, 2.5), FOLD + .02 + i * .09, .25 - i * .1, .6, .55));
put(click(.22, 2000), UNFOLD, .2, 1, .2);
[72, 76, 79].forEach((m, i) => put(piano(m, .3, 2.5), UNFOLD + .02 + i * .09, .05 + i * .1, .6, .55));
// connect: a press, a gentle rise, a warm chord
put(click(.3, 1500), PRESS, .15, 1, .2); put(piano(50, .45), PRESS, -.1, .8, .4);
put(swell(CONN - PRESS, 300, 3500, .07, 1.6), PRESS, 0, 1, .6);
[74, 76, 77].forEach((m, i) => put(piano(m, .28 + i * .05, 2.4), PRESS + .42 * (i + 1), .1 * (i - 1), .6, .55));
[77, 81, 84, 88].forEach((m, i) => put(bell(m, .55 - i * .07), CONN + i * .03, -.3 + i * .2, .9, .7));
[65, 69, 72].forEach((m, i) => put(piano(m, .45), CONN + i * .04, -.15 + i * .15, .7, .45));
// settings: page change, the theme menu, then the dark spreads (bar 4)
const TO_SET = 12.5 * B, MENU = 15 * B, HOVER = 15.6 * B, PICK = 16 * B;
put(swell(.7, 3500, 900, .05, 1.2), TO_SET - .05, -.2, 1, .5); put(piano(74, .3), TO_SET + .1, .2, .6, .5);
put(click(.2, 2400), MENU, .3, 1, .2); put(bell(93, .18, 1.2), MENU + .02, .4, .8, .5);
put(click(.12, 2600), HOVER, .3, 1, .1);
put(click(.3, 1900), PICK, .3, 1, .2);
put(swell(1.3, 200, 2600, .1, 2.2), PICK - 1.3, 0, 1, .7);
[43, 50, 58, 62].forEach((m, i) => put(piano(m, .5 - i * .05, 6), PICK + i * .06, -.3 + i * .2, .5, .55));
put(sub(31, 4, .45), PICK, 0, 1, .05);
put(swell(2.6, 7000, 1200, .04, 1.4), PICK, .3, 1, .8);
// a soft pulse carries the second half
for (let t = PICK; t < 23.3; t += 2 * B) put(kick(.32), t, 0, 1, .05);
for (let t = 16.67; t < 23.3; t += B / 2) put(shaker(((t - 16.67) / (B / 2)) % 2 ? .035 : .055), t + (((t - 16.67) / (B / 2)) % 2 ? .03 : 0), .35, 1, .15);
// Android: the window drifts off, the phone rises
put(swell(1.1, 2600, 500, .05, 1.5), 16.3, -.4, 1, .5);
[[69, 16.667], [72, 17.5], [76, 18.333]].forEach(([m, t], i) => put(piano(m, .38), t, -.2 + i * .2, .75, .5));
const PLUS = 22.2 * B, A_CLOSE = 24.5 * B, A_PRESS = 25 * B, A_CONN = 26.5 * B, OUTRO = 28 * B;
put(click(.25, 2100), PLUS, .3, 1, .2); put(bell(79, .25, 2), PLUS + .03, .3, .8, .6);
put(click(.18, 2100), A_CLOSE, .3, 1, .15);
put(click(.28, 1500), A_PRESS, .2, 1, .2); put(piano(46, .4), A_PRESS, -.1, .7, .4);
put(swell(A_CONN - A_PRESS, 400, 3000, .05, 1.6), A_PRESS, 0, 1, .6);
[74, 77, 81, 84].forEach((m, i) => put(bell(m, .5 - i * .07), A_CONN + i * .03, -.3 + i * .2, .9, .7));
// outro: the wordmark, the line, the last chord
[60, 65, 67, 72].forEach((m, i) => put(piano(m, .4, 5), OUTRO + .35 + i * .07, -.3 + i * .2, .75, .55));
put(bell(84, .2, 3), OUTRO + 1.3, .2, .8, .7);
[41, 53, 60, 64, 67, 72].forEach((m, i) => put(piano(m, .48, 4), 8 * BAR + i * .05, -.4 + i * .16, .8, .6));
[84, 88, 91].forEach((m, i) => put(bell(m, .3 - i * .05, 3.2), 8 * BAR + .3 + i * .12, -.3 + i * .3, .8, .8));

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
