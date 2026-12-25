/** FEAT-070 A1 / A2 — sur l'ISO de référence (LIGHT_ISO) : ép. 103 contre light-core (LIGHT_WEB_REFERENCE) et ffmpeg. */
import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { existsSync, readFileSync } from "node:fs";
import { open } from "node:fs/promises";
import { after, before, test } from "node:test";
import { crc32 } from "node:zlib";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { Demuxer, type Picture } from "../src/core/demux.ts";
import { Disc } from "../src/core/disc.ts";
import { Timeline } from "../src/core/timeline.ts";

const iso = process.env.LIGHT_ISO ?? "", reference = process.env.LIGHT_WEB_REFERENCE ?? "";
const skip = existsSync(iso) && existsSync(reference) ? false : "ISO ou référence light-core absents";
let source: ByteSource, close = async () => {}, timeline: Timeline;
const cells: number[][] = [], frames: number[][] = [];
const sector = (s: number) => source.read(s * SECTOR, SECTOR);

before(async () => {
  if (skip) return;
  const f = await open(iso);
  source = { size: (await f.stat()).size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  close = () => f.close();
  for (const l of readFileSync(reference, "utf8").trimEnd().split("\n")) { const [k, ...v] = l.split("\t"); (k === "cell" ? cells : frames).push(v.map(Number)); }
  const d = await Disc.open(source);
  assert.equal(d.volume, 18);
  assert.deepEqual(d.episodes.map((e) => e.number), [103, 104, 105, 106, 107, 108]);
  timeline = await Timeline.build(await d.cells(d.episodes[0]!), sector);
});
after(() => close());

async function* demux(from: number): AsyncGenerator<Picture> {
  const out: Picture[] = [], d = new Demuxer(timeline, (p) => out.push(p));
  d.resync();
  let v = from;
  for (const [start, count] of timeline.runsFrom(from))
    for (let o = 0; o < count; o += 512) {
      const n = Math.min(512, count - o), b = await source.read((start + o) * SECTOR, n * SECTOR);
      for (let i = 0; i < n; i++) d.feed(v + i, b, i * SECTOR);
      v += n;
      yield* out.splice(0);
    }
  d.flush();
  assert.equal(d.badPacks + d.scrambled, 0);
  yield* out;
}

test("A2 : cellules, instants, durées et octets des images = light-core", { skip }, async () => {
  assert.deepEqual(timeline.cells.map((c) => [c.cell.first, c.cell.lastVobu, c.cell.last, c.start, c.duration]), cells);
  let i = 0;
  for await (const p of demux(0)) {
    const r = frames[i++]!;
    if (p.pts !== r[0] || p.duration !== r[1] || p.type !== r[2] || p.cell !== r[3] || p.data.length !== r[4])
      assert.deepEqual([p.pts, p.duration, p.type, p.cell, p.data.length], r, `image ${i - 1}`);
  }
  assert.equal(i, frames.length);
  console.log(`A2 : ${i} images identiques`);
});

test("A2 : sauts précis, images d'après le saut = mêmes instants", { skip }, async () => {
  const known = new Set(frames.map((f) => f[0]));
  for (const s of [65, 312.4, 754, 1111.1, timeline.duration / 90_000 - 5]) {
    const want = s * 90_000, at = await timeline.seek(want, sector);
    assert.ok(at.time <= want && want - at.time < 2 * 90_000, `${s} s : départ à ${at.time / 90_000}`);
    assert.ok(at.reads <= 4);
    let n = 0, first = Infinity;
    for await (const p of demux(at.sector)) { assert.ok(known.has(p.pts), `${s} s : instant ${p.pts} inconnu`); first = Math.min(first, p.pts); if (++n >= 100) break; }
    assert.ok(first <= want, `${s} s : 1re image à ${first / 90_000}`);
    console.log(`A2 saut ${s.toFixed(1)} s : départ ${((want - at.time) / 90_000).toFixed(2)} s avant, ${at.reads} lectures`);
  }
});

test("A1 : images du décodeur WebAssembly = ffmpeg, au bit près", { skip }, async () => {
  (globalThis as Record<string, unknown>).self ??= { location: { href: "file:///" } };
  (globalThis as Record<string, unknown>).WorkerGlobalScope ??= class {};
  const { Decoder } = await import("../src/core/decoder.ts");
  const wasm = readFileSync(new URL("../build/decoder.wasm", import.meta.url));
  const dec = await Decoder.open(wasm.buffer.slice(wasm.byteOffset, wasm.byteOffset + wasm.byteLength) as ArrayBuffer);
  const ff = spawn("ffmpeg", ["-hide_banner", "-loglevel", "error", "-f", "mpegvideo", "-i", "pipe:0", "-map", "0:v", "-fps_mode", "passthrough",
    "-f", "framehash", "-hash", "crc32", "pipe:1"], { stdio: ["pipe", "pipe", "inherit"] });
  let text = "";
  ff.stdout.on("data", (b) => { text += b; });
  const done = once(ff, "close");
  const mine: string[] = [], pts: number[] = [];
  let ms = 0, worst = 0;
  const take = (d: { data: Uint8Array; pts: number } | null) => { if (d) { mine.push(crc32(d.data).toString(16).padStart(8, "0")); pts.push(d.pts); } };
  for await (const p of demux(0)) {
    if (!ff.stdin.write(p.data)) await once(ff.stdin, "drain");
    const t = performance.now(), d = dec.decode(p.data, p.pts), dt = performance.now() - t;
    ms += dt; worst = Math.max(worst, dt);
    take(d);
  }
  for (let d = dec.drain(); d; d = dec.drain()) take(d);
  ff.stdin.end();
  await done;
  const theirs = text.split("\n").filter((l) => l && !l.startsWith("#")).map((l) => l.split(",").at(-1)!.trim());
  assert.equal(dec.errors, 0);
  assert.equal(mine.length, frames.length); assert.equal(theirs.length, mine.length);
  assert.equal(mine.findIndex((h, i) => h !== theirs[i]), -1, "1re image différente");
  assert.ok(pts.every((p, i) => i === 0 || p > pts[i - 1]!), "instants croissants à l'affichage");
  console.log(`A1 : ${mine.length} images identiques, ${(ms / mine.length).toFixed(2)} ms par image ici (max ${worst.toFixed(1)}), mémoire ${dec.memory / 1e6} Mo`);
});
