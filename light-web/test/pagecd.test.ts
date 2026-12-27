/** FEAT-081 A2, A3 — les CD dans la page construite, contre un faux Drive : enchaînement à l'échantillon près, reprise, coupures. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { after, test } from "node:test";
import { iso, session, skip, type Fake } from "./harness.ts";

const RATE = 44_100, LENGTHS = [30 * RATE + 77, 20 * RATE + 1001, 25 * RATE], dir = mkdtempSync(`${tmpdir()}/cd-`), total = LENGTHS.reduce((a, b) => a + b);
after(() => rmSync(dir, { recursive: true }));
// un seul son découpé en trois pistes, comme un disque enregistré en public ; du bruit : chaque instant est reconnaissable
const pcm = new Int16Array(total * 2);
for (let i = 0, s = 7; i < total; i++) { s = (s * 1103515245 + 12345) & 0x7fffffff; pcm[2 * i] = Math.round(6000 * Math.sin(i / 25)) + ((s >> 16) % 2000); pcm[2 * i + 1] = Math.round(6000 * Math.sin(i / 31)) + ((s >> 15) % 2000); }
const track = (k: number) => { const from = LENGTHS.slice(0, k).reduce((a, b) => a + b, 0), raw = `${dir}/${k}.raw`; writeFileSync(raw, new Uint8Array(pcm.buffer, from * 4, LENGTHS[k]! * 4)); execFileSync("flac", ["-s", "-f", "--endian=little", "--sign=signed", "--channels=2", "--bps=16", `--sample-rate=${RATE}`, "-o", `${dir}/${k}.flac`, raw]); return `${dir}/${k}.flac`; };
const LONG = "THE LEGEND OF ZELDA A LINK BETWEEN WORLDS SOUND SELECTION";
const make = () => {
  const names = ["01 - Un.flac", "02 - Deux.flac", "03 - Trois.flac"], folder = "ROOT/CD/Essai - Concert", paths = [0, 1, 2].map(track);
  const json = JSON.stringify({ format: 1, id: "essai", artist: "Essai", title: "Concert", year: "1999", tracks: [...names.map((file, k) => ({ number: k + 1, title: ["Un", "Deux", "Trois"][k], durationMs: Math.round(LENGTHS[k]! / 44.1), file })), { number: 4, title: "Perdue", durationMs: 9000, file: "absent.flac" }] });
  const front = `${dir}/front.jpg`; execFileSync("ffmpeg", ["-v", "error", "-y", "-f", "lavfi", "-i", "color=orange:s=300x300", "-frames:v", "1", front]);
  return [{ name: "DBZ_VOL_18.iso", path: iso }, ...names.map((name, k) => ({ name, folder, path: paths[k]! })), { name: "front.jpg", folder, path: front }, { name: "album.json", folder, body: json },
    { name: "album.json", folder: "ROOT/CD/Cassé", body: "{" }, ...[1, 2].map((n) => ({ name: "album.json", folder: `ROOT/CD/Essai - ${LONG} (Disque ${n})`, body: JSON.stringify({ ...JSON.parse(json), id: `long${n}`, title: LONG }) })), { name: "album.json", folder: "ROOT/Ailleurs/Pas un CD", body: json }] as Fake[];
};
/** Garde la balise de lecture ; [record] : note tout ce qu'elle joue. */
const spy = (page: any, record: boolean) => page.evaluate(async (on: boolean) => {
  const g = globalThis as any; if (g.tape || !on) return;
  const c = new AudioContext({ sampleRate: 44100 }); await c.audioWorklet.addModule("recorder.js"); const n = new AudioWorkletNode(c, "recorder", { outputChannelCount: [2] });
  g.tape = () => new Promise((ok) => { n.port.onmessage = (e) => ok(e.data.map((q: Float32Array[]) => q.flatMap((x) => [...x]))); n.port.postMessage(0); });
  c.createMediaElementSource(g.audio).connect(n); n.connect(c.destination); await c.resume();
}, record);
const open = async (net: Partial<Parameters<typeof session>[0]> = {}, library = make()) => {
  const s = await session(Object.assign(net, { mbit: 25, library, first: null }) as Parameters<typeof session>[0]);     // même objet : les essais le changent en route (coupure)
  await s.until("rangée des CD", async () => (await s.page.locator("button.card[aria-label^='CD Concert']").count()) === 1);
  const at = async () => { const m = /(\d+):(\d+) \//.exec(await s.page.textContent("#cd-time"))!; return Number(m[1]) * 60 + Number(m[2]); }, now = () => s.page.textContent("#cd-now") as Promise<string>;
  const slide = (to: number) => s.page.evaluate((v: number) => { const e = document.getElementById("cd-seek") as HTMLInputElement; e.value = String(v); e.oninput!(new Event("input")); e.onchange!(new Event("change")); }, to);
  return { ...s, at, now, slide, album: () => s.page.click("button.card[aria-label^='CD Concert']") };
};

test("FEAT-081 A2 : pistes enchaînées à l'échantillon près", { skip, timeout: 120_000 }, async () => {
  const s = await open();
  await s.album(); await s.page.locator(".cd-track").first().click(); await s.until("lecture", async () => (await s.at()) >= 1); await spy(s.page, true);
  await s.slide(900); await s.until("piste 2", async () => /^Deux/.test(await s.now())); await s.page.waitForTimeout(1_500);
  const tape = (await s.page.evaluate(() => (globalThis as any).tape())) as number[][];
  // l'endroit de la bande juste avant la fin de la piste 1, puis tout ce qui suit
  const l = tape[0]!.map((x) => Math.round(x * 32768)), r = tape[1]!.map((x) => Math.round(x * 32768)), join = LENGTHS[0]!, probe = join - RATE;
  let p = -1; for (let i = 0; i < l.length - 8 && p < 0; i++) { let k = 0; while (k < 8 && l[i + k] === pcm[2 * (probe + k)]) k++; if (k === 8) p = i; }
  assert.ok(p >= 0, "passage retrouvé dans ce qui a été joué");
  const after_ = Math.min(l.length - p, 2 * RATE); assert.ok(after_ > 1.5 * RATE, `${after_} échantillons`);
  let wrong = 0; for (let i = 0; i < after_; i++) if (l[p + i] !== pcm[2 * (probe + i)] || r[p + i] !== pcm[2 * (probe + i) + 1]) wrong++;
  console.log(`A2 : ${after_} échantillons autour de l'enchaînement, ${wrong} différents`); assert.equal(wrong, 0); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-081 A3 : rangée, album, suivant, précédent, curseur, reprise, fin, épisode", { skip, timeout: 150_000 }, async () => {
  const s = await open(), { page } = s;
  assert.equal(await page.locator("button.card[aria-label^='CD ']").count(), 3, "le CD hors de « CD » est ignoré"); assert.match(await page.locator("button.card[aria-label^='CD Cassé']").getAttribute("aria-label"), /Indisponible/);
  // un long titre, derrière la pochette, n'étire pas la case : toujours carrée, pile comprise
  const wide = page.viewportSize(); await page.setViewportSize({ width: 393, height: 852 });
  const sizes = await page.locator("button.card[aria-label^='CD '] .cover").evaluateAll((all: HTMLElement[]) => all.map((e) => [e.classList.contains("pile"), Math.abs(e.offsetWidth - e.offsetHeight) <= 1]));
  assert.equal(sizes.filter(([pile]: boolean[]) => pile).length, 1); assert.ok(sizes.every(([, square]: boolean[]) => square), JSON.stringify(sizes)); await page.setViewportSize(wide);
  await s.album(); assert.match(await page.textContent("#cd-artist"), /Essai · 1999/); assert.equal(await page.locator(".cd-track").count(), 4); assert.ok(await page.locator(".cd-track").nth(3).isDisabled());
  await page.locator("#cd-images button").first().click(); assert.ok(await page.isVisible("#viewer")); await page.click("#viewer-close");
  await page.locator(".cd-track").first().click(); await s.until("piste 1", async () => /^Un · Concert/.test(await s.now()) && (await s.at()) >= 1);
  assert.deepEqual(await page.evaluate(() => [navigator.mediaSession.metadata!.title, navigator.mediaSession.metadata!.album, navigator.mediaSession.playbackState]), ["Un", "Concert", "playing"]);
  await page.click("#cd-next"); await s.until("suivant", async () => /^Deux/.test(await s.now()) && (await s.at()) >= 1); assert.match(await page.locator(".cd-track.on").textContent(), /Deux/);
  await s.slide(500); await s.until("curseur", async () => (await s.at()) >= 10); await page.click("#cd-previous"); await s.until("début de la piste", async () => /^Deux/.test(await s.now()) && (await s.at()) < 3);
  await page.click("#cd-previous"); await s.until("piste d'avant", async () => /^Un/.test(await s.now()));
  if (process.env.SHOT) { await page.setViewportSize({ width: 390, height: 844 }); await page.waitForTimeout(500); await page.screenshot({ path: process.env.SHOT.replace(".png", "-081-album.png") }); await page.click("#cd-back"); await page.waitForTimeout(500); await page.screenshot({ path: process.env.SHOT.replace(".png", "-081-accueil.png"), fullPage: true }); await page.setViewportSize({ width: 844, height: 390 }); await page.click("#cd-now"); }
  await s.slide(400); await s.until("12 s", async () => (await s.at()) >= 13); await page.click("#cd-toggle"); await page.waitForTimeout(300); const stop = await s.at(); await page.waitForTimeout(1_500); assert.equal(await s.at(), stop, "pause");
  await page.click("#cd-stop"); assert.ok(await page.isHidden("#music")); await page.click("#cd-back"); await s.album();
  await page.getByText(/Reprendre la piste 1 à 0:1\d/).click(); await s.until("reprise", async () => /^Un/.test(await s.now()) && (await s.at()) >= stop);
  // la dernière piste présente finit : le CD est terminé, sans point de reprise
  await page.locator(".cd-track").nth(2).click(); await s.until("piste 3", async () => /^Trois/.test(await s.now())); await s.slide(930); await s.until("fin", () => page.isHidden("#music")); assert.equal(await page.getByText(/Reprendre la piste/).count(), 0);
  await page.locator(".cd-track").first().click(); await s.until("encore", async () => (await s.at()) >= 1); await page.click("#cd-back");
  await page.click('#iso-list button[aria-label*="Vol. 18"]'); await s.start(/103/); await s.until("musique arrêtée", () => page.isHidden("#music")); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-081 A3 : coupure de 20 s inaudible, puis panne annoncée et reprise ; piste retirée de Drive sautée ; piste par piste", { skip, timeout: 170_000 }, async () => {
  const net = { mbit: 25, down: false }, library = make(), s = await open(net, library), { page } = s;
  await s.album(); await page.locator(".cd-track").first().click(); await s.until("lecture", async () => (await s.at()) >= 2); await page.waitForTimeout(2_500);
  net.down = true; const from = Date.now(), at = await s.at(); await page.waitForTimeout(20_000); const moved = (await s.at()) - at, spent = (Date.now() - from) / 1000;
  assert.ok(Math.abs(moved - spent) < 1.5, `${moved} s de musique en ${spent} s de coupure`); net.down = false; await s.until("piste 2", async () => /^Deux/.test(await s.now()), 25_000); await s.close();

  const dead = { mbit: 25, down: false }, d = await open(dead, make()); await d.album(); dead.down = true; await d.page.locator(".cd-track").first().click();
  await d.until("panne annoncée", async () => /Musique arrêtée/.test(await d.now()), 45_000); dead.down = false; assert.equal(await d.page.textContent("#cd-toggle"), "Réessayer"); await d.page.click("#cd-toggle"); await d.until("repart", async () => /^Un/.test(await d.now()) && (await d.at()) >= 1); await d.close();

  const broken = make().map((f) => (f.name.startsWith("02") ? { name: f.name, folder: f.folder, body: "pas un FLAC du tout, mais assez long pour en avoir l'air" } : f)), b = await open({}, broken);
  await b.album(); await b.page.locator(".cd-track").first().click(); await b.until("lecture", async () => (await b.at()) >= 1); await b.slide(930); await b.until("piste 3 directement", async () => /^Trois/.test(await b.now())); assert.match(await b.journal(), /piste 2 sautée/); await b.close();
  // navigateur sans lecture en continu
  const p = await open({}); await p.page.evaluate(() => { delete (globalThis as any).MediaSource; delete (globalThis as any).ManagedMediaSource; });
  await p.album(); await p.page.locator(".cd-track").first().click(); await p.until("lecture", async () => (await p.at()) >= 1); await p.slide(930); await p.until("piste 2", async () => /^Deux/.test(await p.now()) && (await p.at()) >= 1); assert.match(await p.journal(), /piste par piste/); assert.deepEqual(p.errors, []); await p.close();
});
