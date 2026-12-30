/** FEAT-077 A5, A6 — sous-titres dessinés du DVD et Dragon Box US dans la page construite, dans Chromium, sur des extraits des vrais disques. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { Demuxer } from "../src/core/demux.ts";
import { Disc, type Episode } from "../src/core/disc.ts";
import { decodeSpu, SpuAssembler } from "../src/core/spu.ts";
import { Timeline } from "../src/core/timeline.ts";
import { session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", skip = noPage || (existsSync(dir) ? false : "extraits des disques absents");
const US = "DRAGON_BOX_S1_D1", KAI = "DBZ_KAI_C1D1", disc = (name: string): Fake => ({ name: `${name}.iso`, path: `${dir}/${name}.iso` });

/** Répliques de la 1re piste à partir d'une part de l'épisode : début et fin (s), place dans l'image. */
async function drawn(name: string, pick: (e: Episode) => boolean, part: number, sectors: number) {
  const f = await open(`${dir}/${name}.iso`), source: ByteSource = { size: (await f.stat()).size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
  const d = await Disc.open(source, name), e = d.episodes.find(pick)!, t = await Timeline.build(await d.cells(e), (s) => source.read(s * SECTOR, SECTOR)), { subtitles, palette } = await d.tracks(e), out: { start: number; end: number; dots: number }[] = [];
  let first = Infinity;
  const demux = new Demuxer(t, (p) => { first = Math.min(first, p.pts / 90_000); }, undefined, new SpuAssembler((x) => { if (x.stream !== subtitles[0]!.stream) return; const i = decodeSpu(x.data, palette)!; out.push({ start: x.pts / 90_000 + i.start / 1000, end: x.pts / 90_000 + i.end / 1000, dots: i.pixels.filter((v, k) => k % 4 === 3 && v > 0).length }); })); demux.resync();
  let v = Math.floor(t.sectors * part), left = sectors;
  for (const [start, count] of t.runsFrom(v)) for (let o = 0; o < count && left > 0; ) { const n = Math.min(512, count - o, left), b = await source.read((start + o) * SECTOR, n * SECTOR); for (let i = 0; i < n; i++) demux.feed(v++, b, i * SECTOR); o += n; left -= n; }
  await f.close();
  out.forEach((x, i) => { const n = out[i + 1]; if (n) x.end = Math.min(x.end, n.start); });
  return { cues: out, first, duration: t.duration / 90_000 };
}
type Session = Awaited<ReturnType<typeof session>>;
/** Dessin à l'écran : points visibles, place par rapport à l'image. */
const picture = (s: Session) => s.page.evaluate(() => {
  const c = document.getElementById("dvd-subtitle") as HTMLCanvasElement, r = (id: string) => { const b = document.getElementById(id)!.getBoundingClientRect(); return [b.left, b.top, b.width, b.height]; };
  if (c.hidden) return null;
  // FEAT-080 S4 : en SMPTE l'image perd 6 colonnes de chaque côté (708 sur 720) ; le dessin déborde d'autant, pour rester sur les mêmes points
  const placed = () => { const [x, y, w, h] = r("video"), [l, t, ww, hh] = r("dvd-subtitle"), side = localStorage.getItem("lmp.smpte") === "false" ? 0 : (w! * 6) / 708; return Math.abs(l! - (x! - side)) < 0.1 && Math.abs(ww! - (w! + 2 * side)) < 0.1 && Math.abs(t! - y!) < 0.1 && Math.abs(hh! - h!) < 0.1; };
  const d = c.getContext("2d")!.getImageData(0, 0, c.width, c.height).data; let dots = 0; for (let i = 3; i < d.length; i += 4) if (d[i]) dots++;
  return { dots, size: `${c.width}x${c.height}`, same: placed() };
}) as Promise<{ dots: number; size: string; same: boolean } | null>;
/** Suit l'écran pendant [ms] : instant affiché (à la seconde) et points du dessin, à chaque changement. */
const follow = (s: Session, ms: number) => s.page.evaluate((ms: number) => new Promise((done) => {
  const c = document.getElementById("dvd-subtitle") as HTMLCanvasElement, out: [number, number][] = [], until = performance.now() + ms; let last = -1;
  const count = () => { if (c.hidden) return 0; const d = c.getContext("2d", { willReadFrequently: true })!.getImageData(0, 0, c.width, c.height).data; let n = 0; for (let i = 3; i < d.length; i += 4) if (d[i]) n++; return n; };
  const look = () => { const n = count(), [m, x] = document.getElementById("time")!.textContent!.split(":").map(Number); if (n !== last) { out.push([m! * 60 + x!, n]); last = n; } if (performance.now() < until) setTimeout(look, 100); else done(out); };
  look();
}), ms) as Promise<[number, number][]>;
/** Chaque dessin attendu paraît à sa seconde, avec tous ses points ; rien d'autre ne paraît. */
function check(seen: [number, number][], cues: { start: number; end: number; dots: number }[], what: string) {
  const shown = seen.slice(1).filter(([, n]) => n > 0); assert.ok(shown.length >= 2, `${what} : ${JSON.stringify(seen)}`);
  for (const [at, n] of shown) assert.ok(cues.some((c) => c.dots === n && Math.abs(c.start - at) <= 1.5), `${what} : ${n} points à ${at} s`);
  for (const [at, n] of seen.slice(1)) if (!n) assert.ok(cues.some((c) => Math.abs(c.end - at) <= 1.5), `${what} : effacé à ${at} s`);
  console.log(`${what} : ${shown.length} dessins à leur instant`);
}

test("FEAT-077 A5, A6 : Dragon Box US, 7 épisodes, sons et sous-titres du DVD, saut, choix gardé", { skip, timeout: 150_000 }, async () => {
  const want = await drawn(US, (e) => e.number === 1, 0, 20_000), s = await session({ mbit: 40, library: [disc(US), { name: "DBZ_002_FR.srt", body: "1\n00:00:01,000 --> 00:10:00,000\nfichier\n" }, { name: "DBZ_001_FR_essai.flac", path: process.env.LIGHT_FLAC! }], first: null }), { page } = s;
  await page.click('[aria-label^="Dragon Box US"]'); await page.waitForSelector("#episodes .go"); assert.equal(await page.textContent("#disc-name"), "Dragon Box US, coffret 1, disque 1");
  const list = await page.locator("#episodes .go").allTextContents() as string[]; assert.equal(list.length, 7); assert.ok(await page.isHidden("#all-titles"));
  assert.deepEqual(list.slice(0, 2), ["Épisode 1 · Anglais (DVD) · Japonais (DVD) · ST EN (DVD) 1, EN (DVD) 2", "Épisode 2 · Anglais (DVD) · Japonais (DVD) · ST FR, EN (DVD) 1, EN (DVD) 2"]);            // la VF des Pony Canyon n'est pas calée sur ce montage
  await s.start(/^Épisode 1 /); await s.heard("épisode 1"); assert.equal(await page.textContent("#subtitles"), "ST : Aucun"); assert.equal(await picture(s), null);
  await s.tap("subtitles"); await page.click('#panel >> text="EN (DVD) 1"'); assert.equal(await page.textContent("#subtitles"), "ST : EN (DVD) 1");
  await s.until("12 s", async () => (await s.seconds()) >= 12, 40_000); check(await follow(s, 20_000), want.cues, "Dragon Box US");
  await s.until("un dessin", async () => (await picture(s)) !== null); const p = (await picture(s))!; assert.equal(p.size, "720x480"); assert.ok(p.same, "posé sur l'image");
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-077-us.png") });
  // « Aucun » : effacé tout de suite ; de nouveau : la réplique en cours revient ; saut : rien ne reste
  await s.tap("toggle"); const quick = (label: string) => page.evaluate((l: string) => { document.getElementById("subtitles")!.click(); [...document.querySelectorAll<HTMLElement>("#panel button")].find((b) => b.textContent === l)!.click(); return (document.getElementById("dvd-subtitle") as HTMLCanvasElement).hidden; }, label) as Promise<boolean>;
  assert.equal(await quick("Aucun"), true); assert.equal(await quick("EN (DVD) 1"), false); await s.tap("toggle"); await s.heard("reprise");
  await s.slide(0); await page.waitForTimeout(200); assert.equal(await picture(s), null, "dessin resté après le saut"); await s.heard("après le saut");
  await s.track("Japonais (DVD)"); await s.heard("japonais"); await s.until("dessin en japonais", async () => (await picture(s)) !== null, 40_000);
  const j = await s.journal(); assert.match(j, /VF : 0 FLAC sur 7/); assert.ok(!/ERREUR/.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-077 A5 : Kai en 16:9 PAL, sous-titres français avec le japonais", { skip, timeout: 120_000 }, async () => {
  const want = await drawn(KAI, (e) => e.title === 6, 0.5, 20_000), s = await session({ mbit: 40, library: [disc(KAI)], first: null }), { page } = s;
  await page.waitForSelector("#iso-list .card"); await page.evaluate(() => { localStorage.setItem("lmp.subtitles", '"fr"'); localStorage.setItem("lmp.track", '"dvd:ja"'); localStorage.setItem("lmp.smpte", "false"); }); await page.reload(); await page.waitForSelector("#iso-list .card");
  await page.click('[aria-label^="DBZ Kai"]'); await page.waitForSelector("#episodes .go"); await s.start(/^Épisode 1 /); await s.heard("titre 6"); assert.equal(await page.textContent("#subtitles"), "ST : FR (DVD)");
  await s.slide((1000 * (want.first + 1)) / want.duration); await s.until("saut", async () => (await s.seconds()) > want.first - 3); await s.heard("milieu");
  check(await follow(s, 25_000), want.cues, "Kai"); await s.until("un dessin", async () => (await picture(s)) !== null, 30_000); const p = (await picture(s))!; assert.equal(p.size, "720x576"); assert.ok(p.same);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-077-kai.png") });
  assert.deepEqual(s.errors, []); await s.close();
});
