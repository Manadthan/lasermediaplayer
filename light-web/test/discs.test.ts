/** FEAT-074 — autres DVD : genre, titres et fichiers contre light-core (LIGHT_WEB_REFERENCE), sur les index des vrais disques (LIGHT_EXTRACTS). */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { crc32 } from "node:zlib";
import type { Ac3Frame } from "../src/core/ac3.ts";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { merge, voiceOf } from "../src/core/catalog.ts";
import { Demuxer, type Picture } from "../src/core/demux.ts";
import { Disc, shelf, type Episode } from "../src/core/disc.ts";
import { LANGS, subtitlesOf } from "../src/core/subtitles.ts";
import { Timeline } from "../src/core/timeline.ts";
import { choose, labelOf, nameSounds, preference, tracksOf } from "../src/core/tracks.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", reference = process.env.LIGHT_WEB_REFERENCE ?? "";
const skip = existsSync(dir) && existsSync(`${reference}.discs`) ? false : "extraits des disques ou référence light-core absents";
const skipNames = existsSync(`${reference}.names`) ? false : "référence light-core absente";
const lines = (file: string) => readFileSync(file, "utf8").split("\n").filter(Boolean).map((l) => l.split("\t"));
const word = (x: string | undefined) => (x === "null" ? null : Number(x));

async function withDisc<T>(name: string, use: (d: Disc, source: ByteSource) => Promise<T>): Promise<T> {
  const f = await open(`${dir}/${name}.iso`), size = (await f.stat()).size;
  const source: ByteSource = { size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  try { return await use(await Disc.open(source, `${name}.iso`), source); } finally { await f.close(); }
}

test("FEAT-074 A1 : genre, épisodes, titres, sons, cellules des disques = light-core", { skip }, async () => {
  const discs: { head: string[]; episodes: string[][]; titles: string[][] }[] = [];
  for (const [k, ...v] of lines(`${reference}.discs`)) if (k === "disc") discs.push({ head: v, episodes: [], titles: [] }); else (k === "episode" ? discs.at(-1)!.episodes : discs.at(-1)!.titles).push(v);
  assert.equal(discs.length, readdirSync(dir).filter((f) => f.endsWith(".iso")).length);
  const odd: string[] = []; let titles = 0, twins = 0;
  for (const { head, episodes, titles: want } of discs) await withDisc(head[0]!, async (d) => {
    const [name, id, label, volume, gt, film, us] = head as [string, string, string, string, string, string, string];
    assert.equal(await d.id(), id, name); assert.equal(d.label, label); assert.equal(d.volume, word(volume));
    // Dragon Box US : Light saute des titres d'une demi-seconde que la page lit
    const known = new Set(want.map((t) => Number(t[0]))), all = (await d.allTitles()).filter((t) => us !== "true" || known.has(t.title)); titles += all.length;
    assert.deepEqual(all.map((t) => [t.title, t.chapters, t.ms, t.wide, t.pal, t.sounds.map((s) => `${s.lang}:${s.stream ?? 0}`).join(" ")]),
      want.map((t) => [Number(t[0]), Number(t[1]), Number(t[2]), Number(t[3]) > 1.5, t[4] === "true", t[5]]), name);
    for (const t of want) {
      const cells = await d.cells({ title: Number(t[0]) }).catch(() => []);
      assert.equal(cells.map((c) => `${c.first}:${c.lastVobu}:${c.last}`).join(" "), t[9] ?? "", `${name} titre ${t[0]}`);
      const { sounds, subtitles, aspect } = await d.tracks({ title: Number(t[0]) });
      assert.equal(sounds.length, t[5] ? t[5].split(" ").length : 0); assert.equal(subtitles.length, t[6] ? t[6].split(" ").length : 0); assert.ok(Math.abs(aspect - Number(t[3])) < 1e-6);
    }
    if (name === "DBGT_11") { odd.push("GT 11"); assert.deepEqual(d.episodes.map((e) => [e.kind, e.number, e.title]), [60, 61, 62, 63, 64].map((n, i) => ["gt", n, 3 + i])); return; }
    if (us === "true") { odd.push(name); assert.equal(d.episodes[0]!.kind, "title"); return; }             // partie suivante
    if (episodes.length) {
      assert.equal(d.episodes[0]!.kind, volume !== "null" ? "dbz" : "gt");
      assert.deepEqual(d.episodes.map((e) => [e.number, e.title, e.name]), episodes.map((e) => [Number(e[0]), Number(e[1]), e[2] ?? ""]), name);
      assert.deepEqual(d.episodes.map((e) => e.next), d.episodes.map((_, i) => d.episodes[i + 1]?.title ?? null));
      if (gt !== "null") assert.equal(d.name, `Dragon Ball GT, disque ${gt}`);
      return;
    }
    assert.equal(d.problem, null, name); assert.equal(d.episodes.length, want.length);
    assert.deepEqual(d.episodes.map((e) => e.name), want.map((t) => t[8] ?? ""), name);
    if (film !== "null") assert.equal(d.name, `Dragon Ball, les films, disque ${film}`);
    // montrés : ceux de Light, moins les jumeaux d'un titre d'avant : mêmes cellules, à des cellules d'une demi-seconde près
    const same = (a: string[], b: string[]) => { const [x, y] = [a[9]!.split(" "), b[9]!.split(" ")].sort((p, q) => q.length - p.length); let k = 0; for (const c of x!) if (c === y![k]) k++; return k === y!.length; };
    const twin = (a: string[], b: string[]) => same(a, b) && Math.abs(Number(a[2]) - Number(b[2])) <= 1000;
    const mine = d.episodes.filter((e) => !e.minor).map((e) => e.title), theirs = want.filter((t) => t[7] === "true"), kept = theirs.filter((t, i) => !theirs.slice(0, i).some((x) => twin(x, t)));
    if (kept.length !== theirs.length) { odd.push(`${name} (${theirs.length - kept.length} jumeaux)`); twins += theirs.length - kept.length; }
    assert.deepEqual(mine, kept.map((t) => Number(t[0])), name);
  });
  console.log(`A1 : ${discs.length} disques, ${titles} titres identiques ; écarts voulus : ${odd.join(", ")}`);
  assert.ok(twins > 0);
});

test("FEAT-074 S8 : titres qui s'enchaînent", { skip }, async () => {
  const chain = (name: string) => withDisc(name, async (d) => d.episodes.filter((e) => e.next).map((e) => `${e.title}>${e.next}`).join(" "));
  assert.equal(await chain("DBZ_KAI_C1D1"), "6>7 7>8 8>9 9>10 10>11");                    // pas « tout lire » vers l'épisode 1
  assert.equal(await chain("SPIN_CITY_SEASON_1_DISC_1"), "1>3 3>5 5>7 7>9 9>11");          // T12 rejoue T11
  assert.equal(await chain("DSSD10371"), "1>2 2>3"); assert.equal(await chain("DBGT_SP"), "");
});

test("FEAT-074 A2 : accueil rangé d'après les noms", () => {
  const names = ["DBGT_10.iso", "DBGT_2.iso", "Vol inconnu.iso", "DRAGONBALL_Z_42.iso", "DBZ_KAI_C1D10.iso", "DBZ_KAI_C1D2.iso", "DBZKAI_03.iso", "DSSD10374.iso", "DSTD-10371.iso", "DBZ_VOL_7.iso", "Dragon Ball Z 18.iso",
    "DRAGON_BOX_S1_D1.iso", "DBZ_VOL_18.iso", "SERIE_VOL_3.iso", "DBGT_SP.iso", "Dragon Ball GT disque 12.iso", "SERIE_SEASON_1_DISC_1.iso"];
  assert.deepEqual(shelf(names.map((name) => ({ name }))).map((g) => [g.name, ...g.discs.map((d) => (d.playable ? "" : "× ") + d.label)]), [
    ["Dragon Ball Z", "Vol. 7 · épisodes 37 à 42", "Vol. 18 · épisodes 103 à 108 · DBZ_VOL_18.iso", "Vol. 18 · épisodes 103 à 108 · Dragon Ball Z 18.iso", "Vol. 42 · épisodes 244 à 249"],
    ["Dragon Ball GT", "Disque 2 · épisodes 7 à 12", "Disque 10 · épisodes 55 à 59", "Disque 12 · bonus", "DBGT SP"],
    ["Dragon Ball, les films", "Disque 1 · La Légende de Shenron · Le Château du démon · L'Aventure mystique", "Disque 4 · Cent mille guerriers de métal · L'Offensive des cyborgs"],
    ["Autres DVD", "DBZ KAI C1D2", "DBZ KAI C1D10", "DBZKAI 03", "SERIE SEASON 1 DISC 1", "SERIE VOL 3", "Vol inconnu"],
    ["Dragon Box US", "× DRAGON BOX S1 D1"]]);
  assert.deepEqual(shelf([]), []);
});

test("FEAT-074 A3 : FLAC et sous-titres de GT et des titres = light-core, jamais une VF non recalée", { skip: skipNames }, () => {
  const read = (f: string) => readFileSync(new URL(`names/${f}.txt`, import.meta.url), "utf8").split("\n").filter(Boolean).map((name) => ({ id: name, name, size: 1 }));
  const flacs = read("flacs").sort((a, b) => (a.name < b.name ? -1 : 1)), srts = read("srts"), empty = merge([]); let found = 0;
  assert.ok(flacs.findIndex((f) => /005.*non_recale/.test(f.name)) >= 0);
  for (const [kind, iso, number, title, tracks, subs] of lines(`${reference}.names`)) {
    const e = { kind: kind as Episode["kind"], number: Number(number), title: Number(title) }, where = `${iso} ${number}`;
    const s = subtitlesOf(e, iso!, srts);
    assert.equal([...LANGS].sort().flatMap((l) => (s[l] ? [`${l}=${s[l].name.replace(/ /g, "?")}`] : [])).join(" "), subs ?? "", where);
    if (kind === "gt") { const [vf, jp] = (["fr_vf", "jp_broadcast_tv"] as const).map((id) => voiceOf(empty, { id: "", label: "", volume: null }, e.number, flacs, id, true)?.file.name ?? ""); assert.equal(`${vf}|${jp}`, tracks, where); }
    if (subs || tracks !== "|") found++;
  }
  assert.ok(found >= 10, `${found} réponses non vides`);
  // GT et DBZ ne se prennent rien ; un film n'est à aucun épisode ; seule une VF non recalée : rien
  const key = { id: "", label: "", volume: 1 };
  assert.equal(voiceOf(empty, key, 5, flacs)!.file.name, "DBZ_005_FR_essai.flac"); assert.equal(voiceOf(empty, key, 5, flacs, "fr_vf", true)!.file.name, "DBGT_005_FR_dragon_box_synced_essai.flac");
  assert.equal(voiceOf(empty, key, 6, flacs, "fr_vf", true), null); assert.equal(voiceOf(empty, key, 4, flacs), null);
});

test("FEAT-074 S5 : sons du DVD nommés, choix gardé", () => {
  const sounds = nameSounds([{ stream: 128, lang: "fr" }, { stream: 129, lang: "ja" }]), kai = { flacs: {}, sounds }, dbz = { flacs: { fr_vf: 1, jp_broadcast_tv: 1 }, sounds: nameSounds([{ stream: 128, lang: "ja" }]) };
  const spin = { flacs: {}, sounds: nameSounds([{ stream: 128, lang: "en" }, { stream: null, lang: "en" }, { stream: 130, lang: "en" }, { stream: 131, lang: "" }]) };
  assert.deepEqual(tracksOf(kai).map((t) => labelOf(kai, t)), ["Français (DVD)", "Japonais (DVD)"]);
  assert.deepEqual(spin.sounds.map((s) => s.label), ["Anglais (DVD) 1", "Anglais (DVD) 2", "Anglais (DVD) 3", "Son (DVD)"]); assert.deepEqual(tracksOf(spin), ["dvd:128", "dvd:130", "dvd:131"]);
  assert.equal(choose(kai, null, "fr_vf"), "dvd:128"); assert.equal(choose(kai, null, "dvd"), "dvd:129"); assert.equal(choose(kai, null, "jp_broadcast_tv"), "dvd:129"); assert.equal(choose(kai, "dvd:128", "dvd:ja"), "dvd:128");
  assert.equal(choose(spin, null, "dvd:ja"), "dvd:128"); assert.equal(choose(spin, "dvd:130", "fr_vf"), "dvd:130");
  assert.equal(preference(kai, "dvd:129"), "dvd:ja"); assert.equal(choose(dbz, null, "dvd:fr"), "fr_vf"); assert.equal(choose(dbz, null, "dvd:ja"), "dvd:128"); assert.equal(choose(dbz, "dvd", "fr_vf"), "dvd:128");
  assert.equal(choose({ flacs: { jp_broadcast_tv: 1 }, sounds: dbz.sounds }, null, "fr_vf"), "jp_broadcast_tv"); assert.equal(choose({ flacs: {}, sounds: nameSounds([{ stream: null, lang: "en" }]) }, "fr_vf"), null);
});

async function decoder() {
  (globalThis as Record<string, unknown>).self ??= { location: { href: "file:///" } };
  (globalThis as Record<string, unknown>).WorkerGlobalScope ??= class {};
  const { Decoder } = await import("../src/core/decoder.ts"), wasm = readFileSync(new URL("../build/decoder.wasm", import.meta.url));
  return Decoder.open(wasm.buffer.slice(wasm.byteOffset, wasm.byteOffset + wasm.byteLength) as ArrayBuffer);
}

test("FEAT-074 A4 : images = ffmpeg, sons = ffmpeg, instants = light-core, au début et au milieu", { skip }, async () => {
  const passages: { name: string; title: number; from: number; duration: number; frames: number[][]; audio: number[][] }[] = [];
  for (const [k, ...v] of lines(`${reference}.passages`))
    if (k === "passage") passages.push({ name: v[0]!.split(":")[0]!, title: Number(v[0]!.split(":")[1]), from: Number(v[1]), duration: Number(v[2]), frames: [], audio: [] });
    else (k === "frame" ? passages.at(-1)!.frames : passages.at(-1)!.audio).push(v.map(Number));
  assert.ok(passages.length >= 8);
  const dec = await decoder();
  for (const p of passages) await withDisc(p.name, async (d, source) => {
    const t = await Timeline.build(await d.cells(p), (s) => source.read(s * SECTOR, SECTOR)), where = `${p.name} titre ${p.title} depuis ${p.from}`, { sounds } = await d.tracks(p);
    assert.equal(t.duration, p.duration);
    const streams = sounds.map((s) => s.stream!), voices = streams.map((): Ac3Frame[] => []), pictures: Picture[] = [];
    for (const [k, stream] of streams.entries()) {
      const demux = new Demuxer(t, (x) => { if (!k) pictures.push(x); }, { stream, emit: (f) => voices[k]!.push(f) }); demux.resync();
      let v = p.from, left = 10_000;
      for (const [start, count] of t.runsFrom(p.from)) for (let o = 0; o < count && left > 0; ) { const n = Math.min(512, count - o, left), b = await source.read((start + o) * SECTOR, n * SECTOR); for (let i = 0; i < n; i++) demux.feed(v++, b, i * SECTOR); o += n; left -= n; }
      assert.equal(demux.badPacks + demux.scrambled, 0, where);
    }
    assert.deepEqual(pictures.map((x) => [x.pts, x.duration, x.type, x.cell, x.data.length]), p.frames, where); assert.ok(pictures.length > 300, where);
    let worst = 0;
    for (const [k, stream] of streams.entries()) {
      const dated = [...new Set(p.audio.filter((a) => a[0] === stream).map((a) => a[1]!))].slice(1, -1); let i = 0; const mine = voices[k]!;
      for (const x of dated) { while (i + 1 < mine.length && Math.abs(mine[i + 1]!.pts - x) <= Math.abs(mine[i]!.pts - x)) i++; worst = Math.max(worst, Math.abs(mine[i]!.pts - x) / 90); }
      const some = mine.slice(0, 600), raw = execFileSync("ffmpeg", ["-v", "error", "-downmix", "stereo", "-f", "ac3", "-i", "pipe:0", "-f", "f32le", "-c:a", "pcm_f32le", "pipe:1"], { input: Buffer.concat(some.map((f) => f.data)), maxBuffer: 1 << 28 });
      const want = new Float32Array(raw.buffer.slice(raw.byteOffset, raw.byteOffset + raw.length)); let o = 0, off = 0; dec.resetAc3();
      for (const f of some) { const got = dec.ac3(f.data)!; for (let j = 0; j < got.channels[0]!.length; j++) for (const c of got.channels) off = Math.max(off, Math.abs(c[j]! - want[o++]!)); }
      assert.equal(o, want.length, where); assert.ok(off <= 2 / 32768, `${where}, son ${stream} : écart ${off * 32768} / 32768`);
    }
    assert.ok(worst <= 1, `${where} : son à ${worst} ms`);
    // GOP ouvert au milieu : les premières images dépendent d'images absentes, des deux côtés
    const es = Buffer.concat(pictures.map((x) => x.data)), { h } = { h: execFileSync("ffmpeg", ["-v", "quiet", "-f", "mpegvideo", "-i", "pipe:0", "-map", "0:v", "-fps_mode", "passthrough", "-f", "framehash", "-hash", "crc32", "pipe:1"], { input: es, maxBuffer: 1 << 26 }).toString() };
    const theirs = h.split("\n").filter((l) => l && !l.startsWith("#")).map((l) => l.split(",").at(-1)!.trim()), mine: string[] = [], sizes = new Set<string>(); let last = -1;
    dec.flush();
    const take = (x: ReturnType<typeof dec.drain>) => { if (x) { mine.push(crc32(x.data).toString(16).padStart(8, "0")); sizes.add(`${x.width}x${x.height}`); assert.ok(x.pts > last); last = x.pts; } };
    for (const x of pictures) take(dec.decode(x.data, x.pts));
    for (let x = dec.drain(); x; x = dec.drain()) take(x);
    const n = Math.min(mine.length, theirs.length) - 3, same = mine.slice(-n).filter((x, i) => x === theirs.slice(-n)[i]).length;
    assert.ok(n > 290 && same === n, `${where} : ${same} images identiques sur ${n} (${mine.length} ici, ${theirs.length} pour ffmpeg)`);
    console.log(`A4 : ${where} : ${n} images ${[...sizes]} et ${streams.length} son(s) identiques, son à ${worst.toFixed(3)} ms près`);
  });
});
