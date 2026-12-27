/** FEAT-079 A1, A2 — chapitres, « Passer », gestes et minuteur contre light-core (LIGHT_WEB_REFERENCE) ; vitesse : durée, hauteur, trous, heure. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { chapterName, following, indexAt, previous, skipAt, Sleep, Taps } from "../src/core/comfort.ts";
import { SoundClock } from "../src/core/soundclock.ts";
import { SoundQueue } from "../src/core/soundqueue.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.comfort`, skip = existsSync(reference) ? false : "référence light-core absente";
const numbers = (s: string) => s.split(" ").map(Number);

test("FEAT-079 A1 : chapitres, « Passer », gestes, minuteur = light-core", { skip }, () => {
  let starts: number[] = [], jumps = 0, prompts = 0, taps = 0, sleeps = 0;
  for (const [k, ...v] of readFileSync(reference, "utf8").split("\n").filter(Boolean).map((l) => l.split("\t"))) {
    if (k === "chapters") starts = numbers(v[0]!);
    if (k === "at") {
      const at = Number(v[0]), s = skipAt(starts, at); jumps++; if (s) prompts++;
      assert.deepEqual([indexAt(starts, at), previous(starts, at), following(starts, at), s?.label ?? null, s?.to ?? null].map(String), v.slice(1), `${starts} à ${at}`);
    }
    if (k === "taps") { const t = new Taps(); assert.equal(v[0]!.split(" ").map((x) => x.split("@").map(Number)).map(([x, at]) => t.tap(x! / 100, at! + 1e6) ?? "hud").join(" "), v[1], v[0]); taps++; }
    if (k === "sleep") {
      const s = new Sleep(), at = Number(v[2]); s.set(v[0] === "null" ? null : Number(v[0]), 1_000);
      assert.deepEqual([String(s.over(1_000 + at)), String(s.label(1_000 + at))], v.slice(3), v.join(" ")); sleeps++;
    }
  }
  assert.ok(jumps > 500 && prompts > 20 && taps >= 7 && sleeps >= 40); assert.equal(chapterName([0, 1, 2, 3, 4], 3), "Ending"); assert.equal(chapterName([0, 1], 1), "Chapitre 2");
});

const RATE = 48_000;
/** File remplie de [make], par blocs de 4 096, et ce qu'elle joue en [seconds] s à chaque vitesse de [plan]. */
function played(make: (i: number) => number, seconds: number, plan: [from: number, speed: number][], start = 0) {
  const q = new SoundQueue(); q.reset(start); q.playing = true;
  for (let at = 0; at < RATE * seconds * 2 + RATE; at += 4096) q.push({ sample: at, channels: [Float32Array.from({ length: 4096 }, (_, i) => make(at + i))] });
  const out = new Float32Array(Math.floor((RATE * seconds) / 128) * 128), where: number[] = [];
  for (let o = 0; o < out.length; o += 128) {
    const p = plan.filter(([from]) => o >= from * RATE).at(-1); if (p) q.speed = p[1];
    where.push(q.position); assert.ok(q.fill([out.subarray(o, o + 128), new Float32Array(128)]), "son manquant");
  }
  return { out, where, q };
}
const tone = (hz: number) => (i: number) => 0.5 * Math.sin((2 * Math.PI * hz * i) / RATE);
/** Hauteur (Hz) : passages par zéro. */
const pitch = (x: Float32Array) => { let n = 0, first = 0, last = 0; for (let i = 1; i < x.length; i++) if (x[i - 1]! < 0 && x[i]! >= 0) { const at = i - x[i]! / (x[i]! - x[i - 1]!); if (!n) first = at; last = at; n++; } return ((n - 1) * RATE) / (last - first); };
/** Sinus pur de même fréquence le plus proche : ce qui reste est du bruit. */
function noise(x: Float32Array, hz: number) { let s = 0, c = 0, e = 0; x.forEach((v, i) => { const a = (2 * Math.PI * hz * i) / RATE; s += v * Math.sin(a); c += v * Math.cos(a); e += v * v; }); return Math.sqrt(Math.max(0, 1 - (2 * (s * s + c * c)) / x.length / e)); }

test("FEAT-079 A2 : vitesse — heure exacte, même hauteur, volume égal, aucun trou ; à 1× rien ne change", () => {
  for (const speed of [0.75, 1.25, 1.5]) for (const hz of [110, 220, 440.7, 1_000]) {
    const { out, q } = played(tone(hz), 5, [[0, speed]]), body = out.subarray(RATE / 2);
    assert.ok(Math.abs(q.position / out.length / speed - 1) < 0.0001, `durée à ${speed}`); assert.ok(Math.abs(pitch(body) / hz - 1) < 0.01, `${hz} Hz à ${speed} : ${pitch(body)}`);
    for (let i = 0; i + 480 < body.length; i += 480) { let e = 0; for (let k = 0; k < 480; k++) e += body[i + k]! ** 2; const level = Math.sqrt(e / 480) / (0.5 / Math.SQRT2); assert.ok(level > 0.7 && level < 1.3, `${hz} Hz à ${speed}, ${i} : volume ${level}`); }
  }
  assert.ok(noise(tone(440.7) && played(tone(440.7), 2, [[0, 1.5]]).out.subarray(RATE), 440.7) < 0.4);
  // l'instant annoncé est celui qui s'entend : claquements toutes les 0,5 s
  for (const speed of [0.75, 1.25, 1.5]) {
    const click = (i: number) => { const k = i % (RATE / 2); return k < 240 ? 0.9 * Math.sin((2 * Math.PI * 1_000 * k) / RATE) : 0; }, { out, where } = played(click, 6, [[0, speed]]);
    let seen = 0, worst = 0;
    for (let i = 0; i < out.length; i++) if (Math.abs(out[i]!) > 0.4) { const at = where[Math.floor(i / 128)]! + (i % 128) * speed, near = Math.round(at / (RATE / 2)) * (RATE / 2); worst = Math.max(worst, Math.abs(at - near) / 48); seen++; i += RATE / 10; }
    assert.ok(seen >= 5 && worst < 25, `${speed} : ${seen} claquements, écart ${worst.toFixed(1)} ms`);
  }
  const flat = played((i) => ((i * 7919) % 2003) / 2003 - 0.5, 1, [[0, 1]]); assert.ok(flat.out.every((v, i) => v === Math.fround(((i * 7919) % 2003) / 2003 - 0.5)));
  // changer en cours de route : pas de claquement, puis de nouveau l'original à sa place
  const { out, where } = played(tone(300), 4, [[0, 1], [1, 1.5], [2, 1], [3, 0.75]]);
  let step = 0; for (let i = 1; i < out.length; i++) step = Math.max(step, Math.abs(out[i]! - out[i - 1]!)); assert.ok(step < 0.03, `saut de ${step}`);
  const from = Math.floor((2.5 * RATE) / 128); for (let i = 0; i < 128; i++) assert.ok(Math.abs(out[from * 128 + i]! - tone(300)(where[from]! + i)) < 1e-6);
});

test("FEAT-079 A2 : l'horloge suit la vitesse, sans avancer avant que le son change au haut-parleur", () => {
  const c = new SoundClock(RATE, 0), out = (t: number) => ({ currentTime: t, contextTime: 0, performanceTime: 0, latency: 0.1 }), at = (t: number) => c.raw(t * 1000, out(t));
  c.set({ frame: 0, sample: 0, playing: true, speed: 1 }); assert.ok(Math.abs(at(1) - 0.9 * RATE) < 1);
  c.set({ frame: RATE, sample: RATE, playing: true, speed: 1.5 });
  assert.ok(Math.abs(at(1.05) - 0.95 * RATE) < 1); assert.ok(Math.abs(at(1.3) - (1 + 0.2 * 1.5) * RATE) < 1);
  let was = 0; for (let t = 1.3; t < 3; t += 0.0167) { const p = c.position(t * 1000, out(t)); if (t > 2) assert.ok(Math.abs(p - was - 0.0167 * 1.5 * RATE) < 30); was = p; }
  assert.ok(Math.abs(was - at(2.99)) < 0.02 * RATE);
});
