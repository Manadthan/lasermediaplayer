/** FEAT-074 A5 à A7 — Dragon Ball GT, films et autres DVD dans la page construite, dans Chromium, sur des extraits des vrais disques (LIGHT_EXTRACTS). */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import type { Ac3Frame } from "../src/core/ac3.ts";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { Demuxer } from "../src/core/demux.ts";
import { Disc } from "../src/core/disc.ts";
import { Timeline } from "../src/core/timeline.ts";
import { likeness, made, said, session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", skip = noPage || (existsSync(dir) ? false : "extraits des disques absents");
const GT = "DBGT_01", FILM = "DSSD10374", KAI = "DBZ_KAI_C1D1", SPIN = "SPIN_CITY_SEASON_1_DISC_1";
const disc = (name: string, more: Partial<Fake> = {}): Fake => ({ name: `${name}.iso`, path: `${dir}/${name}.iso`, ...more });
const stamp = (ms: number) => `00:${String(Math.floor(ms / 60_000)).padStart(2, "0")}:${String(Math.floor(ms / 1000) % 60).padStart(2, "0")},${String(ms % 1000).padStart(3, "0")}`;
const srt = (what: string) => Array.from({ length: 740 }, (_, k) => `${k + 1}\n${stamp(k * 2000 + 300)} --> ${stamp(k * 2000 + 1300)}\n${said(k * 2000 + 300, what)}\n`).join("\n");
const library = (): Fake[] => [
  disc(SPIN), disc(KAI), disc(FILM), disc(GT), disc("DRAGON_BOX_S1_D1"), disc("ESSAI_CHIFFRE", { path: `${dir}/${SPIN}.iso`, scrambled: true }), { name: "UN_JEU.iso", body: Buffer.alloc(100_000, 7) },
  { name: "DBGT_001_FR_essai_non_recale.flac", path: process.env.LIGHT_FLAC! }, { name: "DBGT_001_FR_synced_essai.flac", path: `${made}/s.flac` }, { name: "DBZ_001_FR_essai.flac", path: process.env.LIGHT_FLAC! }, { name: "essai DBZ - Movie 04 - French.flac", path: process.env.LIGHT_FLAC! },
  { name: "DBGT_001_FR.srt", body: srt("GT") }, { name: `${FILM}_T01_FR.srt`, body: srt("FILM") }, { name: "DBZ_001_EN.srt", body: srt("DBZ") },
];

/** Passage du milieu d'un titre : instant (s) de sa 1re image, et sons du DVD à partir de là (échantillons de la voie gauche). */
async function middle(name: string, title: number, sectors = 20_000) {
  const f = await open(`${dir}/${name}.iso`), source: ByteSource = { size: (await f.stat()).size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  const d = await Disc.open(source, name), t = await Timeline.build(await d.cells({ title }), (s) => source.read(s * SECTOR, SECTOR)), { sounds } = await d.tracks({ title });
  const all = sounds.map((): Ac3Frame[] => []); let at = Infinity;
  for (const [k, s] of sounds.entries()) {
    const demux = new Demuxer(t, (p) => { at = Math.min(at, p.pts); }, { stream: s.stream!, emit: (x) => all[k]!.push(x) }); demux.resync();
    let v = Math.floor(t.sectors / 2), left = sectors;
    for (const [start, count] of t.runsFrom(v)) for (let o = 0; o < count && left > 0; ) { const n = Math.min(512, count - o, left), b = await source.read((start + o) * SECTOR, n * SECTOR); for (let i = 0; i < n; i++) demux.feed(v++, b, i * SECTOR); o += n; left -= n; }
  }
  await f.close();
  const voices = all.map((frames) => { const b = execFileSync("ffmpeg", ["-v", "error", "-downmix", "stereo", "-f", "ac3", "-i", "pipe:0", "-map_channel", "0.0.0", "-f", "s16le", "pipe:1"], { input: Buffer.concat(frames.map((x) => x.data)), maxBuffer: 1 << 28 });
    return { at: frames[0]!.pts / 90_000, pcm: new Int16Array(b.buffer.slice(b.byteOffset, b.byteOffset + b.length)) }; });
  return { at: at / 90_000, part: (1000 * at) / t.duration, duration: t.duration / 90_000, voices };
}
type Session = Awaited<ReturnType<typeof session>>;
const labels = (s: Session, list: string) => s.page.locator(`${list} .go`).allTextContents() as Promise<string[]>;
const cards = (s: Session) => s.page.locator("#iso-list .card").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label"))) as Promise<string[]>;
const enter = async (s: Session, text: string) => { await s.page.click(`#iso-list .card[aria-label*="${text}"]`); await s.page.waitForSelector("#episodes .go"); };
const shape = (s: Session) => s.page.evaluate(() => { const c = document.getElementById("video")!.getBoundingClientRect(); return c.width / c.height; }) as Promise<number>;
const bilan = (j: string) => [...j.matchAll(/BILAN.*?(\d+) perdues.*méd ([\d.]+)/g)].map((m) => [Number(m[1]), Number(m[2])] as const);

test("FEAT-074 A6 : accueil par groupe, listes de titres, disques refusés", { skip, timeout: 90_000 }, async () => {
  const seen: string[] = [], s = await session({ mbit: 60, library: library(), first: null, seen }), { page } = s;
  await page.waitForSelector("#iso-list button"); await page.click("#views >> text=Rangées");
  assert.deepEqual(await page.locator("#iso-list h2").allTextContents(), ["DBZ Kai", "Dragon Ball GT", "Dragon Ball, les films", "Dragon Box US", "Spin City", "Autres DVD"]);
  assert.deepEqual(await cards(s), ["DBZ Kai, Coffret 1, disque 1, DVD", "Dragon Ball GT, Disque 1, ép. 1-6", "Dragon Ball, les films, Disque 4, Cent mille guerriers de métal · L'Offensive des cyborgs", "Dragon Box US, Coffret 1, disque 1, ép. 1-7", "Spin City, Saison 1, disque 1, DVD", "Autres DVD, Essai Chiffre, DVD", "Autres DVD, Un Jeu, DVD"]);
  assert.deepEqual(seen, [], "aucun ISO ouvert pour ranger la liste");
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-074-accueil.png"), fullPage: true });
  await page.fill("#filter", "spin city"); assert.deepEqual(await cards(s), ["Spin City, Saison 1, disque 1, DVD"]); await page.fill("#filter", "");
  await enter(s, "Dragon Ball GT, Disque 1"); assert.equal(await page.textContent("#disc-name"), "Dragon Ball GT, disque 1");
  const gt = await labels(s, "#episodes"); assert.equal(gt.length, 6); assert.ok(await page.isHidden("#all-titles"));
  assert.equal(gt[0], "Épisode 1 — Les mystérieuses Dragon Balls apparaissent !! Goku redevient un enfant !? · VF · Japonais (DVD) · ST FR"); assert.match(gt[1]!, /^Épisode 2 — .* · Japonais \(DVD\)$/);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-074-gt.png"), fullPage: true });
  await page.click("#back"); await enter(s, "Disque 4"); assert.equal(await page.textContent("#disc-name"), "Dragon Ball, les films, disque 4");
  const films = await labels(s, "#episodes"); assert.deepEqual(films.slice(0, 2), ["Cent mille guerriers de métal · 46 min · Japonais (DVD) · ST FR", "L'Offensive des cyborgs · 46 min · Japonais (DVD)"]); assert.match(films[2]!, /^Génériques sans texte : Cent mille guerriers de métal · \d+ min · Japonais \(DVD\)$/);
  await page.click("#back"); await enter(s, "DBZ Kai");
  assert.ok((await labels(s, "#episodes")).includes("Épisode 1 — Le début du combat ! Le retour de Son Goku ! · 22 min · Français (DVD) · Japonais (DVD) · ST FR (DVD)"));
  await page.click("#back"); await enter(s, "Spin City"); assert.equal(await page.textContent("#disc-name"), "SPIN CITY SEASON 1 DISC 1");
  const spin = await labels(s, "#episodes"); assert.deepEqual(spin.slice(0, 2), ["Épisode 1 — Pilot · 22 min · Anglais (DVD) 1 · Anglais (DVD) 2 · Anglais (DVD) 3", "Épisode 2 — The Great Pretender · 22 min · Anglais (DVD)"]); assert.equal(spin.length, 10);
  await page.click("#all-titles"); assert.equal((await labels(s, "#episodes")).length, 15); assert.ok(await page.isHidden("#all-titles"));
  await page.click("#back"); await page.click('[aria-label*="Un Jeu"]'); await s.until("refus", async () => /pas un ISO de DVD/.test(await page.textContent("#notice")));
  await enter(s, "Essai"); await s.start(/^Épisode 2 /); await s.until("chiffré", async () => /encore chiffré/.test(await page.textContent("#message")), 30_000);
  await s.tap("quit"); await page.click("#back"); await enter(s, "Spin City"); await s.start(/^Épisode 2 /); await s.heard("un autre disque après les refus");
  const j = await s.journal(); assert.ok(!/essai|UN_JEU|\.iso|\.flac/i.test(j.replace(/disque \S+ ouvert/g, "")), j);
  assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-074 A5, A6 : épisode de GT en VF calée sur le disque, sous-titres, japonais, suivant, reprise", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 25, library: library(), first: null }), { page } = s;
  await page.waitForSelector("#iso-list button"); await enter(s, "Dragon Ball GT, Disque 1"); await page.evaluate(() => localStorage.setItem("lmp.subtitles", '"fr"'));
  await s.start(/^Épisode 1 /); await s.heard("VF"); assert.equal(await page.textContent("#track"), "Piste : VF"); await page.waitForTimeout(2_000);
  const crossings = (await s.clip()).map((c) => c.filter((x, i) => i > 0 && x >= 0 !== c[i - 1]! >= 0).length);          // 440 et 660 Hz : la version « synced », pas la non recalée
  assert.ok(Math.abs(crossings[0]! - 75) <= 1 && Math.abs(crossings[1]! - 113) <= 1, `${crossings}`);
  await s.until("sous-titre", async () => /^GT n° \d+$/.test(await page.textContent("#subtitle"))); assert.ok(Math.abs((await shape(s)) - 4 / 3) < 0.0134);
  await s.track("Japonais (DVD)"); await s.heard("japonais"); await page.waitForTimeout(8_000);
  await s.slide(998); await s.until("carte", async () => /^Épisode 2 dans/.test(await page.textContent("#message")), 30_000);
  await s.until("2 lancé seul", async () => (await page.textContent("#title")) === "Épisode 2", 20_000); await s.heard("2"); assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)"); assert.equal(await page.textContent("#subtitles"), "ST : Aucun");
  await s.until("12 s", async () => (await s.seconds()) >= 12, 30_000); await s.tap("quit"); await page.reload();
  await page.click("text=/Reprendre l'épisode 2 de Dragon Ball GT à 0:1/"); await s.heard("reprise"); assert.ok((await s.seconds()) >= 10);
  const j = await s.journal(), [first] = bilan(j); assert.ok(first![1] <= 15, `écart ${first}`); assert.match(j, /VF : 1 FLAC sur 6/); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-074 A5 : Kai en PAL 16:9, français et japonais, avant et après un saut", { skip, timeout: 150_000 }, async () => {
  const mid = await middle(KAI, 6), s = await session({ mbit: 25, library: library(), first: null }), { page } = s, names = ["Français (DVD)", "Japonais (DVD)"];
  await page.waitForSelector("#iso-list button"); await enter(s, "DBZ Kai"); await s.start(/^Épisode 1 /); await s.heard("français d'abord"); assert.equal(await page.textContent("#track"), `Piste : ${names[0]}`);
  assert.ok(Math.abs((await shape(s)) - 16 / 9) < 0.0178, `${await shape(s)}`);
  if (process.env.SHOT) { await page.waitForTimeout(3000); await page.screenshot({ path: process.env.SHOT.replace(".png", "-074-kai.png") }); }
  await s.track(names[1]!); await s.heard("japonais"); await page.waitForTimeout(1500); await s.track(names[0]!); await s.heard("français"); await page.waitForTimeout(1500);
  await s.slide(mid.part + (1000 * 6) / mid.duration); await s.until("saut", async () => Math.abs((await s.seconds()) - mid.at - 6) < 5); await s.heard("après le saut");
  const found: number[][] = [];
  for (const k of [0, 1, 0, 1]) {
    if ((await page.textContent("#track")) !== `Piste : ${names[k]}`) { await s.track(names[k]!); await s.heard(names[k]!); }
    await page.waitForTimeout(2_000); await s.until("voix", async () => (await s.loud()) > 0.02, 20_000);
    const [left] = await s.clip(), at = await s.seconds(); found.push([k, ...mid.voices.map((v) => likeness(left!, v.pcm, at - v.at))]);
  }
  await page.waitForTimeout(6_000); await s.tap("quit");
  const j = await s.journal(), starts = [...j.matchAll(/démarrage en (\d+) ms/g)].map((m) => Number(m[1])), swaps = [1, 2, 4, 5, 6].map((i) => starts[i]!).sort((a, b) => a - b), [end] = bilan(j);
  console.log(`A5 : Kai, ressemblance au français et au japonais ${JSON.stringify(found.map((f) => f.map((x) => +x.toFixed(3))))} ; changements de son ${swaps} ms ; écart image/son médian ${end![1]} ms`);
  for (const [k, fr, ja] of found) assert.ok([fr, ja][k!]! > 0.99, `${found}`);
  assert.ok(found.some(([k, fr, ja]) => (k ? fr! : ja!) < 0.9), "un passage distingue les deux sons");
  assert.equal(starts.length, 7); assert.ok(swaps[2]! <= 3_000); assert.ok(end![1] <= 15); assert.ok(!/ERREUR/.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-074 A5, A6 : film et sous-titres du titre ; Spin City, titre suivant, reprise, ancien point de reprise", { skip, timeout: 150_000 }, async () => {
  const mid = await middle(FILM, 1, 2_000), s = await session({ mbit: 40, library: library(), first: null }), { page } = s;
  await page.waitForSelector("#iso-list button"); await enter(s, "Disque 4"); await page.evaluate(() => localStorage.setItem("lmp.subtitles", '"fr"'));
  await s.start(/^Cent mille/); await s.heard("film"); assert.equal(await page.textContent("#title"), "Cent mille guerriers de métal"); assert.ok(Math.abs((await shape(s)) - 16 / 9) < 0.0178);
  await s.slide(mid.part + 5); await s.until("saut", async () => (await s.seconds()) > mid.at); await s.heard("film au milieu"); await s.until("sous-titre du film", async () => /^FILM n° \d+$/.test(await page.textContent("#subtitle")));
  await s.tap("track"); assert.equal(await page.textContent("#panel"), "Japonais (DVD)Pas d'autre piste pour ce titre."); await page.waitForTimeout(6_000); await s.tap("quit");
  assert.match(await page.textContent("#resume-button"), /^Reprendre « Cent mille guerriers de métal » à 2\d:/);
  await page.click("#back"); await enter(s, "Spin City"); await s.start(/^Épisode 1 /); await s.heard("titre 1"); await s.track("Anglais (DVD) 2"); await s.heard("2e son"); assert.equal(await page.textContent("#track"), "Piste : Anglais (DVD) 2");
  await s.tap("subtitles"); assert.match(await page.textContent("#panel"), /^Aucun sous-titre pour ce titre/); await s.tap("subtitles");
  assert.ok(Math.abs((await shape(s)) - 4 / 3) < 0.0134);
  await s.slide(998); await s.until("carte", async () => /^Épisode 2 dans/.test(await page.textContent("#message")), 30_000); await page.click("text=Lire maintenant"); await s.heard("titre 3"); assert.equal(await page.textContent("#track"), "Piste : Anglais (DVD)");
  await s.until("12 s", async () => (await s.seconds()) >= 12, 30_000); await s.tap("quit"); await page.reload();
  await page.click("text=/Reprendre SPIN CITY SEASON 1 DISC 1, épisode 2, à 0:1/"); await s.heard("reprise du titre 3"); await s.tap("quit");
  // point de reprise écrit par la version d'avant
  await page.evaluate((id: string) => localStorage.setItem("lmp.saved", JSON.stringify({ file: { id, name: "DBGT_01.iso", size: Number(localStorage.getItem("n")) || 0 }, episode: { number: 1, title: 3, flacs: {}, dvd: 128, subtitles: {}, dvdSubtitles: [] }, position: 20 * 90_000, track: "dvd" })), "x3");
  await page.evaluate((n: number) => { const v = JSON.parse(localStorage.getItem("lmp.saved")!); v.file.size = n; localStorage.setItem("lmp.saved", JSON.stringify(v)); }, (await open(`${dir}/${GT}.iso`).then(async (f) => { const n = (await f.stat()).size; await f.close(); return n; })));
  await page.reload(); await page.click("text=/Reprendre l'épisode 1 à 0:20/"); await s.heard("ancienne reprise"); assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)"); assert.ok((await s.seconds()) >= 19);
  assert.ok(!/ERREUR/.test(await s.journal())); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-074 A7 : Kai et GT en VF, 3 × 25 s chacun sans image perdue", { skip, timeout: 240_000 }, async () => {
  const s = await session({ mbit: 40, library: library(), first: null }), { page } = s;
  await page.waitForSelector("#iso-list button");
  for (const [name, title] of [["DBZ Kai", "Épisode 1 "], ["Dragon Ball GT, Disque 1", "Épisode 1 "]] as const) {
    await enter(s, name);
    for (let k = 0; k < 3; k++) { await s.start(new RegExp(`^${title}`)); await s.heard(title); await s.until("25 s", async () => (await s.seconds()) >= 25, 60_000); await s.tap("quit"); }
    await page.click("#back");
  }
  const j = await s.journal(), runs = bilan(j); console.log(`A7 : images perdues et écart médian par passage (Kai, puis GT) ${JSON.stringify(runs)}`); console.log(j.split("\n").filter((l) => /10 s à/.test(l)).slice(0, 2).join("\n"));
  assert.equal(runs.length, 6); assert.ok(runs.every(([lost, med]) => lost === 0 && med <= 15)); assert.deepEqual(s.errors, []); await s.close();
});
