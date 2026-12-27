/** FEAT-075 — VF des films : catalogues et silences contre light-core (LIGHT_WEB_REFERENCE, LIGHT_FILMS), son contre ffmpeg (LIGHT_FLAC). */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { filmOf, merge, voiceOf } from "../src/core/catalog.ts";
import type { SoundBlock } from "../src/core/decoder.ts";
import { Blocks, flacFrom, openFlac } from "../src/core/flac.ts";
import { FADE, withSilences } from "../src/core/silence.ts";
import { Skipper, TimeMap } from "../src/core/timemap.ts";

const dir = process.env.LIGHT_FILMS ?? "", reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.films`, voice = process.env.LIGHT_FLAC ?? "";
const skip = existsSync(dir) && existsSync(reference) ? false : "catalogues des films ou référence light-core absents";
const near = (a: number, us: number, what: string) => assert.ok(Math.abs((a * 100) / 9 - us) <= 1000, `${what} : ${(a * 100) / 9} au lieu de ${us} µs`);

test("FEAT-075 A1, A2 : FLAC, silences, instants et images des 13 films = light-core", { skip }, () => {
  const catalog = merge(readdirSync(dir).filter((f) => f.endsWith(".catalog.json")).sort().map((name) => ({ name, text: readFileSync(`${dir}/${name}`, "utf8") })));
  const files = catalog.discs.flatMap((d) => (d.episodes ?? []).flatMap((e) => (e.external_audio_tracks ?? []).map((t) => ({ id: t.audio_file, name: t.audio_file, size: 1 }))));
  let map = new TimeMap(null), silences = 0, films = 0, points = 0, where = "", from = -1;
  for (const [k, ...v] of readFileSync(reference, "utf8").split("\n").filter(Boolean).map((l) => l.split("\t"))) {
    if (k === "film") {
      const key = { id: v[0]!, label: "", volume: null }, title = Number(v[2]), got = filmOf(catalog, key, title, files, "fr_vf"); where = `${v[1]} titre ${title}`;
      assert.equal(got?.file.name ?? "", v[3], where); assert.deepEqual(filmOf(catalog, { id: "", label: v[1]!.toLowerCase(), volume: null }, title, files, "fr_vf"), got);
      if (!got) { assert.equal(filmOf(catalog, key, title, files, "jp_broadcast_tv"), null); continue; }
      films++; assert.equal(from, -1, "silences tous vus"); map = new TimeMap(got.steps, got.film); from = 0;
      let gone = 0; assert.equal(filmOf(catalog, key, title, files.filter((f) => f !== got.file), "fr_vf", () => gone++), null); assert.equal(gone, 1);
    } else if (k === "silence") {
      const s = map.silences[from]!, before = map.silences.slice(0, from).reduce((a, b) => a + b.length, 0); from++; silences++;
      near(s.file, Number(v[0]), where); near(s.file + before, Number(v[1]), where); near(s.length, Number(v[2]), where);
    } else if (k === "at") {
      const t = Number(v[0]) * 90, sound = map.toSound(t); points++;
      near(sound, Number(v[1]), `${where} à ${v[0]}`); near(map.toVideo(sound), Number(v[2]), `${where} retour à ${v[0]}`); near(map.toFile(sound), Number(v[3]), `${where} FLAC à ${v[0]}`);
    } else {
      assert.equal(map.silences.length, from, where); from = -1;
      const skipper = new Skipper(), hidden: number[] = [];
      for (let f = 0; f < 86_314; f++) if (!skipper.show(map.toSound(f * 3753.75), 3753.75)) hidden.push(Math.floor((f * 1_001_000) / 24));
      assert.deepEqual(hidden, v[0] ? v[0].split(" ").map(Number) : [], where);
    }
  }
  assert.equal(films, 13); console.log(`A1, A2 : ${films} films, ${silences} silences, ${points} instants et 13 × 86 314 images identiques`);
});

test("FEAT-075 S6, S7 : ni épisode pris pour un film, ni film pris pour un épisode", () => {
  const t = (id: string, audio_file: string) => ({ id, label: "x", lang: "fr", audio_file });
  const catalog = merge([{ name: "a.catalog.json", text: JSON.stringify({ schema_version: 1, discs: [
    { volume_id: "FILMS", episodes: [{ episode: 1004, dvd_title: 1, external_audio_tracks: [t("fr_vf", "VF/Essai - Movie 04.flac")] }, { episode: 1005, dvd_title: 2, external_audio_tracks: [t("fr_vf", "absent.flac")] }] },
    { volume_id: "VOL", layout: "pony_canyon", episodes: [{ episode: 4, dvd_title: 6, external_audio_tracks: [t("fr_vf", "DBZ_004_FR.flac")] }] }] }) }]);
  const files = ["Essai - Movie 04.flac", "DBZ_004_FR.flac"].map((name) => ({ id: name, name, size: 1 })), on = (label: string, title: number) => filmOf(catalog, { id: "", label, volume: null }, title, files, "fr_vf")?.file.name;
  assert.equal(on("films", 1), "Essai - Movie 04.flac"); assert.equal(on("FILMS", 2), undefined); assert.equal(on("FILMS", 3), undefined); assert.equal(on("VOL", 6), undefined); assert.equal(on("AUTRE", 1), undefined);
  const pony = { id: "", label: "VOL", volume: 1 };
  assert.equal(voiceOf(catalog, pony, 4, files)!.file.name, "DBZ_004_FR.flac"); assert.equal(voiceOf(merge([]), pony, 4, files.slice(0, 1)), null);
  // un épisode garde ses images sautées : aucun silence sans [film]
  assert.deepEqual(new TimeMap([[0, -13_000], [60_000, -14_000]]).silences, []); assert.equal(new TimeMap([[0, -400]]).toSound(0), 0);
});

test("FEAT-075 A3 : VF d'un film décodée avec ses silences : chaque échantillon à sa place, une fois, bords adoucis", { skip: existsSync(voice) ? false : "FLAC absent" }, async () => {
  (globalThis as Record<string, unknown>).self ??= { location: { href: "file:///" } };
  (globalThis as Record<string, unknown>).WorkerGlobalScope ??= class {};
  const { Decoder } = await import("../src/core/decoder.ts"), wasm = readFileSync(new URL("../build/decoder.wasm", import.meta.url));
  const dec = await Decoder.open(wasm.buffer.slice(wasm.byteOffset, wasm.byteOffset + wasm.byteLength) as ArrayBuffer), bytes = readFileSync(voice);
  const blocks = new Blocks({ size: bytes.length, read: async (p, n) => new Uint8Array(bytes.subarray(p, p + n)) }), info = await openFlac(blocks), K = info.channels;
  const raw = execFileSync("ffmpeg", ["-v", "error", "-i", voice, "-t", "130", "-f", "f32le", "-c:a", "pcm_f32le", "pipe:1"], { maxBuffer: 1 << 28 }), want = new Float32Array(raw.buffer.slice(raw.byteOffset, raw.byteOffset + raw.length));
  // 13,7 s au début, 1,4 s à 40 s, 0,45 s à 70 s ; un palier de 0,2 s ne fait pas de silence
  const map = new TimeMap([[0, -13_697], [40_000, -15_113], [60_000, -15_313], [70_000, -15_763]], true), at = (t: number) => Math.round((t * 48_000) / 90_000), cuts = map.silences.map((s) => ({ file: at(s.file), length: at(s.length) }));
  assert.deepEqual(map.silences.map((s) => s.length / 90), [13_697, 1_416, 450]);
  const none = async function* (): AsyncGenerator<SoundBlock> {};
  for await (const _ of withSilences(none(), cuts)) assert.fail("rien à dire");
  for (const start of [0, 5, 13.697, 20, 39.99, 40, 40.7, 41.5, 69.9, 70.3, 90]) {                  // saut avant, dans et après chaque silence
    const from = at(start * 90_000), end = from + 48_000 * 12, stop = new AbortController(), out = Array.from({ length: K }, () => new Float32Array(end - from)), filled = new Uint8Array(end - from); let last = -1;
    for await (const b of withSilences(flacFrom(dec, blocks, info, at(map.toFile(start * 90_000)), stop.signal), cuts)) {
      const n = b.channels[0]!.length; assert.ok(b.sample >= last, "dans l'ordre, sans chevauchement"); last = b.sample + n;
      for (let i = 0; i < n; i++) { const o = b.sample + i - from; if (o < 0 || o >= filled.length) continue; assert.equal(filled[o], 0); filled[o] = 1; out.forEach((c, k) => { c[o] = b.channels[k]![i]!; }); }
      if (last >= end) break;
    }
    let sum = 0, bad = 0, silent = 0, jump = 0; const zones = cuts.map((c) => { const a = c.file + sum; sum += c.length; return [a, a + c.length] as const; });
    for (let o = 0; o < filled.length; o++) {
      const t = from + o, zone = zones.find(([a, b]) => t >= a && t < b), after = zones.find(([, b]) => t >= b && t < b + FADE), file = t - zones.reduce((n, [a, b]) => n + (t >= b ? b - a : 0), 0);
      for (let k = 0; k < K; k++) {
        const x = out[k]![o]!, w = want[file * K + k]!;
        if (zone) { if (t >= zone[0] + FADE && x !== 0) bad++; silent++; } else if (after) { if (Math.abs(x) > Math.abs(w) + 1e-6) bad++; } else if (!filled[o] || Math.abs(x - w) > 1e-6) bad++;
        if (o && (zone || after)) jump = Math.max(jump, Math.abs(x - out[k]![o - 1]!) - Math.abs(w - (want[(file - 1) * K + k] ?? 0)));
      }
    }
    assert.equal(bad, 0, `départ à ${start} s : ${bad} échantillons faux`); assert.ok(jump < 0.02, `départ à ${start} s : claquement de ${jump}`);
  }
});
