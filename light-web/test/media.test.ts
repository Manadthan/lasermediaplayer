/** FEAT-070 A1 / A2 — sur l'ISO de référence (LIGHT_ISO) : ép. 103 contre light-core (LIGHT_WEB_REFERENCE) et ffmpeg. */
import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { once } from "node:events";
import { existsSync, readFileSync } from "node:fs";
import { open } from "node:fs/promises";
import { after, before, test } from "node:test";
import { crc32 } from "node:zlib";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { Blocks, flacFrom, openFlac } from "../src/core/flac.ts";
import { merge, voiceOf } from "../src/core/catalog.ts";
import { AC3_FRAME, type Ac3Frame } from "../src/core/ac3.ts";
import { Skipper, TimeMap } from "../src/core/timemap.ts";
import { Demuxer, type Picture } from "../src/core/demux.ts";
import { Disc, original } from "../src/core/disc.ts";
import { Timeline } from "../src/core/timeline.ts";

const iso = process.env.LIGHT_ISO ?? "", reference = process.env.LIGHT_WEB_REFERENCE ?? "";
const flacPath = process.env.LIGHT_FLAC ?? "";
const skip = existsSync(iso) && existsSync(reference) ? false : "ISO ou référence light-core absents";
let source: ByteSource, close = async () => {}, timeline: Timeline, disc: Disc, discId = "";
const cells: number[][] = [], frames: number[][] = [], packets: number[][] = [];
const sector = (s: number) => source.read(s * SECTOR, SECTOR);

before(async () => {
  if (skip) return;
  const f = await open(iso);
  source = { size: (await f.stat()).size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  close = () => f.close();
  for (const l of readFileSync(reference, "utf8").trimEnd().split("\n")) { const [k, ...v] = l.split("\t"); if (k === "disc") discId = v[0]!; else (k === "cell" ? cells : k === "audio" ? packets : frames).push(v.map(Number)); }
  const d = (disc = await Disc.open(source));
  assert.equal(d.volume, 18);
  assert.deepEqual(d.episodes.map((e) => e.number), [103, 104, 105, 106, 107, 108]);
  timeline = await Timeline.build(await d.cells(d.episodes[0]!), sector);
});
after(() => close());

async function decoder() {
  (globalThis as Record<string, unknown>).self ??= { location: { href: "file:///" } };
  (globalThis as Record<string, unknown>).WorkerGlobalScope ??= class {};
  const { Decoder } = await import("../src/core/decoder.ts");
  const wasm = readFileSync(new URL("../build/decoder.wasm", import.meta.url));
  return Decoder.open(wasm.buffer.slice(wasm.byteOffset, wasm.byteOffset + wasm.byteLength) as ArrayBuffer);
}

/** Son du DVD depuis le secteur virtuel [from] : [n] trames au plus. */
async function japanese(from: number, n = Infinity): Promise<Ac3Frame[]> {
  const out: Ac3Frame[] = [], stream = original((await disc.tracks(disc.episodes[0]!)).sounds)!.stream!;
  const d = new Demuxer(timeline, () => {}, { stream, emit: (f) => out.push(f) });
  d.resync();
  let v = from;
  for (const [start, count] of timeline.runsFrom(from)) for (let o = 0; o < count && out.length < n; o += 512) {
    const k = Math.min(512, count - o), b = await source.read((start + o) * SECTOR, k * SECTOR);
    for (let i = 0; i < k; i++) d.feed(v + i, b, i * SECTOR);
    v += k;
  }
  return out.slice(0, n);
}

test("FEAT-071 A1 : son du DVD, identifiant du disque et instants = light-core", { skip }, async () => {
  assert.equal(await disc.id(), discId);
  assert.deepEqual((await disc.tracks(disc.episodes[0]!)).sounds, [{ stream: 0x80, codec: "AC-3", lang: "ja" }]);
  const mine = await japanese(0), dated = [...new Set(packets.map((p) => p[0]!))];
  assert.equal(mine.reduce((a, f) => a + f.data.length, 0), packets.reduce((a, p) => a + p[1]!, 0), "mêmes octets");
  let i = 0, worst = 0;
  for (const t of dated) {
    while (i + 1 < mine.length && Math.abs(mine[i + 1]!.pts - t) <= Math.abs(mine[i]!.pts - t)) i++;
    worst = Math.max(worst, Math.abs(mine[i]!.pts - t) / 90);
  }
  assert.ok(worst <= 1, `écart max ${worst} ms`);
  let gaps = 0; mine.forEach((f, k) => { if (k && Math.abs(f.pts - mine[k - 1]!.pts - AC3_FRAME) > 90) gaps++; });
  console.log(`A1 : ${mine.length} trames AC-3, ${dated.length} instants de light-core, écart max ${worst.toFixed(3)} ms, ${gaps} raccords`);
});

test("FEAT-071 A1 : échantillons du son du DVD = ffmpeg (≤ 1/16 bits), dès le début et après 3 sauts", { skip }, async () => {
  const dec = await decoder();
  for (const s of [0, 65, 754, 1300]) {
    const at = await timeline.seek(s * 90_000, sector), all = await japanese(at.sector, 2000);        // ≈ 64 s
    assert.ok(Math.abs(all[0]!.pts - at.time) < 90_000, "le son commence près de l'image");
    const raw = execFileSync("ffmpeg", ["-hide_banner", "-loglevel", "error", "-f", "ac3", "-i", "pipe:0", "-f", "f32le", "-c:a", "pcm_f32le", "pipe:1"],
      { input: Buffer.concat(all.map((f) => f.data)), maxBuffer: 1 << 30 });
    const want = new Float32Array(raw.buffer.slice(raw.byteOffset, raw.byteOffset + raw.length));
    let worst = 0, o = 0, loud = 0;
    dec.resetAc3();
    for (const f of all) {
      const got = dec.ac3(f.data)!;
      assert.equal(got.rate, 48_000); assert.equal(got.channels.length, 2);
      for (let i = 0; i < 1536; i++) for (let c = 0; c < 2; c++) { const x = got.channels[c]![i]!; loud = Math.max(loud, Math.abs(x)); worst = Math.max(worst, Math.abs(x - want[o++]!)); }
    }
    assert.equal(o, want.length); assert.ok(loud > 0.01, "le son n'est pas muet"); assert.ok(worst <= 1 / 32768, `${s} s : écart ${worst * 32768} / 32768`);
    console.log(`A1 : depuis ${s} s, ${all.length} trames, écart max ${(worst * 32768).toFixed(4)} / 32768, crête ${loud.toFixed(2)}`);
  }
});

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

for (const [id, column] of [["fr_vf", 5], ["jp_broadcast_tv", 7]] as const) test(`A2 : instant dans le FLAC et images présentées = light-core (${id})`, { skip }, () => {
  const plus = merge([{ name: "", text: readFileSync(new URL("../build/offsets.json", import.meta.url), "utf8"), embedded: true }]);
  const names = JSON.parse(readFileSync(new URL("../../plus/src/main/assets/default_catalog.json", import.meta.url), "utf8")), known: string =
    names.discs.flatMap((d: any) => d.episodes).find((e: any) => e.episode === 103).external_audio_tracks.find((t: any) => t.id === id).audio_file;
  const voice = voiceOf(plus, { id: "", label: disc.label, volume: 18 }, 103, [{ id: "", name: known, size: 1 }], id)!;
  assert.ok(voice.catalog);
  const map = new TimeMap(voice.steps), skipper = new Skipper();
  let worst = 0, hidden = 0;
  for (const f of [...frames].sort((a, b) => a[0]! - b[0]!)) {
    const pts = f[0]!, duration = f[1]!, flacUs = f[column]!, shown = f[column + 1]!;
    const t = map.toSound(pts);
    worst = Math.max(worst, Math.abs(t / 90 - flacUs / 1000));
    assert.equal(skipper.show(t, duration), shown === 1, `image à ${pts / 90} ms`);
    if (!shown) hidden++;
  }
  assert.ok(worst <= 1, `écart max ${worst} ms`);
  console.log(`A2 : ${frames.length} instants ${id}, ${voice.steps.length} paliers, écart max ${worst.toFixed(3)} ms, ${hidden} images non présentées`);
});

// la VF a une table de recherche, la JP TV n'en a pas
for (const [name, flacPath] of [["VF", process.env.LIGHT_FLAC ?? ""], ["JP TV", process.env.LIGHT_JP ?? ""]] as const) test(`A3 : FLAC au fil de l'eau = outil flac, dès le début et après des sauts (${name})`, { skip: existsSync(flacPath) ? false : "FLAC absent" }, async () => {
  const dec = await decoder(), f = await open(flacPath), size = (await f.stat()).size;
  let bytes = 0;
  const direct: ByteSource = { size, read: async (p, n) => { assert.ok(p >= 0 && n > 0 && p + n <= size, `lecture hors du fichier : ${p}, ${n}`); bytes += n; const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  let src = new Blocks(direct);
  const raw = execFileSync("flac", ["-d", "-c", "-s", "--force-raw-format", "--endian=little", "--sign=signed", flacPath], { maxBuffer: 1 << 30 });
  const info = await openFlac(src), want = new Int16Array(raw.buffer, raw.byteOffset, raw.length / 2);
  assert.equal(want.length, info.total * info.channels); assert.equal(info.channels, 1);
  const spread = [...[1.01, 1.4, 2, 3, 5, 8].map((x) => Math.round(x * 48_000)), ...Array.from({ length: 40 }, (_, i) => Math.floor((info.total * (i + 0.37)) / 40))];      // partout dans l'épisode
  let most = 0;
  for (const from of [...spread, 0, 1, 4096, 65 * 48_000 + 17, 754 * 48_000, 1111 * 48_000 + 1, info.total - 48_000, info.total - 5]) {
    let at = from; bytes = 0; let first = 0; src = new Blocks(direct);
    for await (const b of flacFrom(dec, src, info, from, new AbortController().signal)) {
      first ||= bytes;
      assert.equal(b.sample, at);
      const c = b.channels[0]!;
      for (let i = 0; i < c.length; i++) if (c[i]! * 32768 !== want[at + i]) assert.fail(`échantillon ${at + i}`);
      at += c.length;
      if (from && at > from + (spread.includes(from) ? 1 : 20) * 48_000) break;
    }
    if (!from || from > info.total - 50_000) assert.equal(at, info.total);
    assert.ok(first <= (name === "VF" ? 1_000_000 : 1_500_000), `${first} octets lus avant le 1er échantillon`);
    most = Math.max(most, first);
    if (!spread.includes(from)) console.log(`A3 : ${name}, depuis ${(from / 48_000).toFixed(2)} s, ${at - from} échantillons identiques, ${Math.round(first / 1024)} Ko demandés avant le premier`);
  }
  console.log(`A3 : ${name}, ${spread.length} autres sauts identiques, au plus ${Math.round(most / 1024)} Ko demandés avant le premier échantillon`);
  assert.equal(dec.flacErrors, 0);
  await f.close();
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
  const dec = await decoder();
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
