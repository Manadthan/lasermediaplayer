/** FEAT-075 A4, A5 — un film en VF dans la page construite, dans Chromium : silence du début, silence au milieu, sauts, passage au japonais, reprise. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { SECTOR } from "../src/core/bytes.ts";
import { Demuxer } from "../src/core/demux.ts";
import { Disc } from "../src/core/disc.ts";
import { Timeline } from "../src/core/timeline.ts";
import { likeness, session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", iso = `${dir}/DSSD10374.iso`, voice = process.env.LIGHT_FLAC!, skip = noPage || (existsSync(iso) ? false : "extraits des disques absents");
/** Début du film montré sans VF, comme le vrai film 6 ; une longue absence avant le milieu, pour que la VF d'essai (24 min) couvre le passage du milieu. */
const START = 13_980, LONG = 400_000, SHORT = 1_400;

test("FEAT-075 A4, A5 : film en VF, silences, sauts, japonais, reprise", { skip, timeout: 240_000 }, async () => {
  const f = await open(iso), source = { size: (await f.stat()).size, read: async (p: number, n: number) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  const d = await Disc.open(source, "DSSD10374.iso"), t = await Timeline.build(await d.cells({ title: 1 }), (s) => source.read(s * SECTOR, SECTOR)), half = Math.floor(t.sectors / 2);
  let first = Infinity; const demux = new Demuxer(t, (p) => { first = Math.min(first, p.pts); }); demux.resync();
  let v = half; for (const [start, count] of t.runsFrom(half)) for (let i = 0; i < count && v < half + 1500; i++) demux.feed(v++, await source.read((start + i) * SECTOR, SECTOR), 0);
  await f.close();
  const mid = first / 90_000, hush = Math.round((mid + 22) * 1000), total = t.duration / 90_000;                 // silence court 22 s après le début du passage du milieu
  const steps = [{ from_video_ms: 600_000, offset_ms: -START - LONG }, { from_video_ms: hush, offset_ms: -START - LONG - SHORT }];
  const track = (audio_file: string) => [{ id: "fr_vf", label: "VF", lang: "fr", audio_file, offset_ms: -START, segment_offsets: steps }];
  const library: Fake[] = [{ name: "DSSD10374.iso", path: iso }, { name: "Essai - Movie 06.flac", path: voice }, { name: "DBZ_006_FR_essai.flac", path: voice },
    { name: "DSSD10374.catalog.json", body: JSON.stringify({ schema_version: 1, layout: "generic", discs: [{ volume_id: "DSSD10374", episodes: [{ episode: 1006, dvd_title: 1, external_audio_tracks: track("Essai - Movie 06.flac") }, { episode: 1007, dvd_title: 2, external_audio_tracks: track("Essai - Movie 07.flac") }] }] }) }];
  const s = await session({ mbit: 40, library, first: null }), { page } = s;
  const raw = execFileSync("ffmpeg", ["-v", "error", "-i", voice, "-map_channel", "0.0.0", "-f", "s16le", "pipe:1"], { maxBuffer: 1 << 29 }), pcm = new Int16Array(raw.buffer.slice(raw.byteOffset, raw.byteOffset + raw.length));
  const playing = () => s.until("image", async () => (await page.isHidden("#message")), 30_000);
  /** Lecture repartie : l'heure avance. */
  const moving = async () => { const at = await s.seconds(); await s.until("lecture repartie", async () => (await s.seconds()) >= at + 2); };
  /** Le son entendu est celui de la VF à l'heure attendue. */
  const said = async (what: string, away: number) => { await s.until(what, async () => (await s.loud()) > 0.02, 20_000); const at = await s.seconds(), [left] = await s.clip(); const l = likeness(left!, pcm, at - away / 1000); assert.ok(l > 0.99, `${what} : ressemblance ${l}`); return l; };
  await page.waitForSelector("#iso-list .card"); await page.click("#iso-list .card"); await page.waitForSelector("#episodes button");
  const rows = await page.locator("#episodes button").allTextContents(); assert.match(rows[0]!, /^Cent mille guerriers de métal · 46 min · VF · Japonais \(DVD\)$/); assert.ok(!rows.slice(1).some((x: string) => /VF/.test(x)));
  // début : l'image avance en silence, puis la VF
  await page.click("#episodes >> text=/^Cent mille/"); await playing(); assert.equal(await page.textContent("#track"), "Piste : VF");
  const quiet: number[] = []; for (let k = 0; k < 20; k++) { const at = await s.seconds(), l = await s.loud(); if (at < 13) quiet.push(l); await page.waitForTimeout(400); }
  assert.ok(quiet.length >= 15 && quiet.every((x) => x === 0), `silence du début : ${quiet}`); assert.ok((await s.seconds()) >= 6, "l'image avance pendant le silence");
  await s.until("VF", async () => (await s.seconds()) >= 16, 20_000); const a = await said("VF après le début", START);
  // saut juste avant le silence du milieu, puis traversée
  await s.slide((1000 * (mid + 8)) / total); await s.until("saut", async () => (await s.seconds()) >= mid + 5 && (await s.seconds()) < mid + 14); await moving(); await playing(); const b = await said("VF avant le silence", START + LONG);
  let zero = 0, was = 0; const t0 = Date.now(); while (Date.now() - t0 < 25_000 && (await s.seconds()) < hush / 1000 + 4) { const l = await s.loud(), now = Date.now(); if (l === 0) { if (was) zero += now - was; was = now; } else was = 0; await page.waitForTimeout(20); }
  assert.ok(zero > SHORT - 300 && zero < SHORT + 200, `silence de ${zero} ms au lieu de ${SHORT}`); const c = await said("VF après le silence", START + LONG + SHORT);
  // japonais du DVD et retour, au même endroit ; choix gardé pour ce film seul
  const before = await s.seconds(); await s.track("Japonais (DVD)"); await s.heard("japonais"); assert.ok(Math.abs((await s.seconds()) - before) <= 3); assert.equal(await page.evaluate(() => localStorage.getItem("lmp.track")), null);
  await page.waitForTimeout(1500); const [left] = await s.clip(); assert.ok(likeness(left!, pcm, (await s.seconds()) - (START + LONG + SHORT) / 1000) < 0.9);
  await s.track("VF"); await moving(); await s.heard("VF de nouveau"); await said("VF de nouveau", START + LONG + SHORT);
  // reprise avec la même piste, dans le silence du début
  await s.track("Japonais (DVD)"); await s.heard("japonais"); await s.slide(0); await s.until("5 s", async () => { const at = await s.seconds(); return at >= 11 && at < 13; }, 30_000); await s.tap("quit"); await page.reload();
  await page.click("text=/Reprendre « Cent mille guerriers de métal » à 0:1/"); await page.waitForSelector("#player", { state: "visible" }); await moving(); await playing(); assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)"); await page.waitForTimeout(1000);
  await s.track("VF"); await moving(); await playing(); await said("VF après la reprise", START); await s.tap("quit");
  const j = await s.journal(), end = [...j.matchAll(/BILAN.*?(\d+) perdues.*méd ([\d.]+)/g)].map((m) => [Number(m[1]), Number(m[2])]);
  console.log(`A4, A5 : ressemblance à la VF ${[a, b, c].map((x) => x.toFixed(4))}, silence mesuré ${zero} ms pour ${SHORT}, images perdues et écart médian ${JSON.stringify(end)}`);
  assert.ok(end.every(([lost, med]) => lost === 0 && med! <= 15), `${end}`); assert.match(j, /VF : 1 FLAC sur \d+, 1 calés/); assert.match(j, /titre 2 : le FLAC cité par le catalogue n'est pas sur ce Drive/); assert.ok(!/Movie/.test(j)); assert.ok(!/ERREUR/.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});
