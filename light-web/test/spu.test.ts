/** FEAT-077 A1 à A3 — sous-titres dessinés du DVD et épisodes de la Dragon Box US contre light-core (LIGHT_WEB_REFERENCE, LIGHT_EXTRACTS). */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { crc32 } from "node:zlib";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { merge, usVoice } from "../src/core/catalog.ts";
import { Demuxer } from "../src/core/demux.ts";
import { Disc } from "../src/core/disc.ts";
import { decodeSpu, SpuAssembler, SpuTrack, type SpuPacket } from "../src/core/spu.ts";
import { Timeline } from "../src/core/timeline.ts";
import { chooseSubtitles, nameSubtitles, subPreference } from "../src/core/tracks.ts";
import { subtitlesOf } from "../src/core/subtitles.ts";
import { usDisc, usLayout, type UsTitle } from "../src/core/us.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", reference = process.env.LIGHT_WEB_REFERENCE ?? "", skip = existsSync(dir) && existsSync(`${reference}.passages`) ? false : "extraits des disques ou référence light-core absents";
const lines = (file: string) => readFileSync(file, "utf8").split("\n").filter(Boolean).map((l) => l.split("\t"));
async function withDisc<T>(name: string, use: (d: Disc, source: ByteSource) => Promise<T>): Promise<T> {
  const f = await open(`${dir}/${name}.iso`), size = (await f.stat()).size, source: ByteSource = { size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  try { return await use(await Disc.open(source, `${name}.iso`), source); } finally { await f.close(); }
}

test("FEAT-077 A1 : pistes, sous-flux et couleurs des sous-titres de tous les disques = light-core", { skip }, async () => {
  let name = "", titles = 0, tracks = 0, odd = 0; const discs = new Map<string, string[][]>();
  for (const [k, ...v] of lines(`${reference}.discs`)) if (k === "disc") discs.set((name = v[0]!), []); else if (k === "title") discs.get(name)!.push(v);
  for (const [disc, all] of discs) await withDisc(disc, async (d) => {
    for (const t of all) {
      const { subtitles, palette } = await d.tracks({ title: Number(t[0]) }); titles++; tracks += subtitles.length;
      const mine = subtitles.map((s) => `${s.lang}:${s.stream}`).join(" ");
      // Light lit les sous-flux du 1er PGC du jeu, la page ceux du titre : les vrais paquets de Kai sont dans 0x20 (A2) ; quelques titres US
      if ((/KAI/.test(disc) && t[10] === "fr:33" && mine === "fr:32") || (/^DRAGON_BOX/.test(disc) && t[10] === "en:32 en:33" && mine === "en:32 en:32")) odd++; else assert.equal(mine, t[10] ?? "", `${disc} titre ${t[0]}`);
      assert.equal(palette.join(" "), t[11], `${disc} titre ${t[0]}`);
    }
  });
  console.log(`A1 : ${titles} titres, ${tracks} pistes de sous-titres ; ${odd} titres aux sous-flux corrigés`); assert.ok(tracks > 100 && odd > 9);
});

test("FEAT-077 A2 : dessins, places et instants des vrais sous-titres = light-core", { skip }, async () => {
  const passages: { name: string; title: number; from: number; spus: string[] }[] = []; let total = 0;
  for (const [k, ...v] of lines(`${reference}.passages`)) if (k === "passage") passages.push({ name: v[0]!.split(":")[0]!, title: Number(v[0]!.split(":")[1]), from: Number(v[1]), spus: [] }); else if (k === "spu") passages.at(-1)!.spus.push(v.join(" "));
  for (const p of passages) await withDisc(p.name, async (d, source) => {
    const e = d.episodes.find((x) => x.title === p.title)!, t = await Timeline.build(await d.cells(e), (s) => source.read(s * SECTOR, SECTOR)), { palette } = await d.tracks(e), got: string[] = [];
    const demux = new Demuxer(t, () => {}, undefined, new SpuAssembler((x) => {
      const i = decodeSpu(x.data, palette); if (!i) return; const at = Math.floor(x.pts / 90);
      got.push([x.stream, at + i.start, at + i.end, i.x, i.y, i.width, i.height, crc32(i.pixels)].join(" "));
    })); demux.resync();
    let v = p.from, left = 10_000;
    for (const [start, count] of t.runsFrom(p.from)) for (let o = 0; o < count && left > 0; ) { const n = Math.min(512, count - o, left), b = await source.read((start + o) * SECTOR, n * SECTOR); for (let i = 0; i < n; i++) demux.feed(v++, b, i * SECTOR); o += n; left -= n; }
    assert.deepEqual(got, p.spus, `${p.name} titre ${p.title} depuis ${p.from}`); total += got.length;
  });
  console.log(`A2 : ${total} sous-titres identiques, dans ${passages.filter((p) => p.spus.length).length} passages sur ${passages.length}`); assert.ok(total >= 10 && ["DBZ_KAI_C1D1", "DRAGON_BOX_S1_D1"].every((n) => passages.some((p) => p.name === n && p.spus.length)));
});

/** Paquet d'une image 4 × 2 : lignes « 1122 » et « 3333 », montrée de [on] à [off] (unités de 1024 / 90 000 s). */
function packet(on: number, off: number | null): Uint8Array {
  // 2 pixels de 1 (0x9), 2 de 2 (0xa) ; ligne entière de 3 (0x0003)
  const data = [0x9a, 0x00, 0x03], top = 4, bottom = 5, control = 4 + data.length, first = [on >> 8, on & 255, 0, 0, 1, 3, 0x32, 0x10, 4, 0xff, 0xf0, 5, 0x00, 0xa0, 0x0d, 0x01, 0x40, 0x15, 6, 0, top, 0, bottom, 0xff];
  const next = control + first.length, last = off === null ? [] : [off >> 8, off & 255, next >> 8, next & 255, 2, 0xff];
  const link = off === null ? control : next; first[2] = link >> 8; first[3] = link & 255;
  const size = control + first.length + last.length; return Uint8Array.from([size >> 8, size & 255, control >> 8, control & 255, ...data, ...first, ...last]);
}
const PALETTE = [0x108080, 0xeb8080, 0x51f05a, 0x29f06e, ...Array<number>(12).fill(0)];

test("FEAT-077 A3 : montré à l'heure, remplacé, effacé au saut, paquet abîmé ignoré", () => {
  const i = decodeSpu(packet(10, 100), PALETTE)!; assert.deepEqual([i.x, i.y, i.width, i.height, i.start, i.end], [10, 20, 4, 2, 113, 1137]);
  const dot = (n: number) => [...i.pixels.subarray(n * 4, n * 4 + 4)]; assert.deepEqual(dot(0), [255, 255, 255, 255]); assert.deepEqual(dot(0), dot(1)); assert.deepEqual(dot(2), dot(3)); assert.notDeepEqual(dot(1), dot(2)); assert.deepEqual(dot(4), dot(7)); assert.notDeepEqual(dot(4), dot(2));
  assert.equal(decodeSpu(packet(0, null), PALETTE)!.end, 8_000);                                                 // sans fin écrite : 8 s
  for (let n = 0; n < 60; n++) { const b = packet(10, 100), k = (n * 7) % b.length; b[k] = (n * 37) & 255; decodeSpu(b, PALETTE); decodeSpu(b.subarray(0, k), PALETTE); }   // jamais d'exception
  const t = new SpuTrack(), put = (stream: number, ms: number, off: number | null = 100) => t.add({ stream, pts: ms * 90, data: packet(0, off) }), at = (ms: number, stream = 32) => t.at(stream, ms * 90, PALETTE);
  put(32, 1000); put(33, 1500); put(32, 1800); put(32, 9000, null);
  assert.equal(at(999), null); assert.ok(at(1000)); assert.equal(at(1000), at(1700)); assert.notEqual(at(1799), at(1800)); assert.equal(at(3000), null); assert.ok(at(1600, 33)); assert.equal(at(1400, 33), null); assert.ok(at(16_999)); assert.equal(at(17_001), null);
  t.clear(); assert.equal(at(1000), null);
  // morceaux de deux pistes mêlés ; instant écrit au premier seulement ; saut au milieu d'un paquet
  const got: SpuPacket[] = [], a = new SpuAssembler((p) => got.push(p)), p = packet(1, 5);
  a.feed(32, 900, p, 0, 9, 0); a.feed(33, -1, p, 0, p.length, 77); a.feed(32, -1, p, 9, p.length, 0); assert.deepEqual(got.map((x) => [x.stream, x.pts]), [[33, 77], [32, 900]]); assert.deepEqual(got[1]!.data, p);
  a.feed(32, 1, p, 0, 9, 0); a.reset(); a.feed(32, 5, p, 0, p.length, 0); assert.equal(got.length, 3); assert.deepEqual(got[2]!.data, p);
});

test("FEAT-077 S3 : fichier et piste du DVD, un seul à la fois, choix gardé", () => {
  const own = nameSubtitles([{ stream: 32, lang: "fr" }, { stream: 33, lang: "en" }, { stream: 34, lang: "fr" }, { stream: 35, lang: "" }]);
  assert.deepEqual(own.map((s) => s.label), ["FR (DVD) 1", "EN (DVD)", "FR (DVD) 2", "Piste 4 (DVD)"]);
  assert.equal(chooseSubtitles(["fr"], own, "fr"), "fr"); assert.equal(chooseSubtitles([], own, "fr"), 0); assert.equal(chooseSubtitles(["fr"], own, "dvd:fr:2"), 2); assert.equal(chooseSubtitles(["en"], own.slice(0, 1), "dvd:en:1"), "en"); assert.equal(chooseSubtitles(["fr"], own, null), null); assert.equal(chooseSubtitles(["fr"], own, "ja"), null);
  assert.equal(chooseSubtitles([], own.slice(0, 1), "dvd:fr:2"), 0); for (const i of own.keys()) assert.equal(chooseSubtitles(["fr", "en"], own, subPreference(own, i)), i); assert.equal(subPreference(own, "ja"), "ja");
});

test("FEAT-077 A4 : Dragon Box US, 291 épisodes, disposition contrôlée, VF seulement si elle est calée", () => {
  const all: number[] = []; for (let b = 1; b <= 7; b++) for (let d = 1; d <= 6; d++) { const x = usDisc(`DRAGON_BOX_S${b}_D${d}.iso`)!; for (let n = x.first; n <= x.last; n++) all.push(n); }
  assert.deepEqual(all, Array.from({ length: 291 }, (_, i) => i + 1)); for (const no of ["DRAGON_BOX_S8_D1", "DBZ_VOL_18", "DBGT_01", "DSSD10372"]) assert.equal(usDisc(no), null);
  let at = 0; const cell = (s: number) => ({ ms: s * 1000, first: at, last: (at += 10) - 1 }), episode = () => [[cell(1), cell(110)], [cell(600)], [cell(560)], [cell(95)], [cell(30)]], disc = usDisc("DRAGON_BOX_S1_D1")!;
  const good: UsTitle = { title: 25, chapters: Array.from({ length: 7 }, episode).flat() }, decoy: UsTitle = { title: 3, chapters: [...good.chapters].reverse() };
  const parts = usLayout(disc, [decoy, good]); assert.ok(typeof parts !== "string"); assert.deepEqual(parts[1], { title: 25, first: 6, last: 10, skip: 1 }); assert.equal(parts.length, 7);
  assert.match(usLayout(disc, [decoy]) as string, /aucun titre complet \(1 titres/); assert.match(usLayout(disc, [{ title: 25, chapters: good.chapters.slice(0, 34) }]) as string, /chapitre 35 absent/);
  const long = structuredClone(good); long.chapters[7]![0]!.ms = 1000; assert.match(usLayout(disc, [long]) as string, /épisode 2 : partie B de 1 s/); assert.match(usLayout({ ...disc, last: 6 }, [good]) as string, /plus de 6 épisodes/);
  const e = { kind: "us" as const, number: 5, title: 1005 }, flacs = ["DBZ_005_FR_essai.flac", "US_005.flac"].map((name) => ({ id: name, name, size: 1 })), key = { id: "ab", label: "DBZ_VOL_1", volume: null };
  const catalog = (id: string) => merge([{ name: "x.catalog.json", text: JSON.stringify({ schema_version: 1, discs: [{ disc_id: id, volume_id: "DBZ_VOL_1", episodes: [{ episode: 5, dvd_title: 25, external_audio_tracks: [{ id: "fr_vf", audio_file: "US_005.flac", label: "", lang: "fr", offset_ms: 40 }] }] }] }) }]);
  assert.equal(usVoice(catalog("cd"), key, 5, flacs, "fr_vf"), null); assert.deepEqual(usVoice(catalog("ab"), key, 5, flacs, "fr_vf")!.steps, [[0, 40]]); assert.equal(usVoice(catalog("ab"), key, 6, flacs, "fr_vf"), null);
  assert.equal(subtitlesOf(e, "DRAGON_BOX_S1_D1.iso", [{ id: "s", name: "DBZ_005_FR.srt", size: 1 }]).fr!.id, "s");
});
