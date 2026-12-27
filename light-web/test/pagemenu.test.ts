/** FEAT-088 A4-A6 — la page construite, menus du DVD : ouvrir, choisir, lire, revenir ; pannes ; aucun bruit pendant un épisode. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { Disc } from "../src/core/disc.ts";
import { iso, made, session, skip, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", VOL18 = '#iso-list .card[aria-label*="Vol. 18"]';
type Session = Awaited<ReturnType<typeof session>>;
const shot = (s: Session, n: string) => (process.env.SHOT ? s.page.screenshot({ path: process.env.SHOT.replace(".png", `-088-${n}.png`) }) : null);
/** Menu à l'écran, avec ses boutons. */
const menu = async (s: Session, what: string, buttons: number) => { await s.until(what, async () => (await s.page.isVisible("#menu-image")) && (await s.page.isHidden("#menu-message")) && lines(await s.journal(), /menu : (\d+) boutons/g).at(-1) === String(buttons)); };
const lines = (text: string, of: RegExp) => [...text.matchAll(of)].map((m) => m[1]!);
/** Touche l'image du DVD en ([x], [y]). */
const press = async (s: Session, x: number, y: number) => { const r = (await s.page.locator("#menu-image").boundingBox())!; await s.page.mouse.click(r.x + (x * r.width) / 720, r.y + (y * r.height) / 480); };

test("FEAT-088 A4 : du menu à l'épisode, et retour, à 25 Mbit/s", { skip, timeout: 170_000 }, async () => {
  const s = await session({ mbit: 25 }), { page } = s, times: number[] = [], bytes: number[] = [], wasm: string[] = [];
  page.on("request", (r: any) => { if (/menu\.wasm/.test(r.url())) wasm.push(r.url()); });
  await page.waitForSelector("#open-menu:not([hidden])"); assert.equal(wasm.length, 0, "moteur des menus chargé trop tôt");
  for (let i = 0; i < 5; i++) {
    await page.click("#open-menu"); await menu(s, `menu ouvert, fois ${i + 1}`, 3);
    const j = await s.journal(); times.push(Number(lines(j, /menu : 1re image en (\d+) ms/g).at(-1))); bytes.push(Number(lines(j, /menu : 1re image après \d+ ms, ([\d.]+) Mo/g).at(-1)));
    if (i < 4) { await page.click("#menu-list"); await page.waitForSelector("#episodes li"); assert.ok(await page.isHidden("#menu")); }
  }
  const median = [...times].sort((a, b) => a - b)[2]!; console.log(`  menu en ${times.join(", ")} ms (médiane ${median}) ; ${bytes.join(", ")} Mo`);
  assert.ok(median <= 5000 && Math.max(...bytes) <= 15); assert.equal(wasm.length, 1);
  await shot(s, "racine");
  // proportions : 708 colonnes utiles pour 4:3 ; tout tient dans l'écran
  const r = (await page.locator("#menu-image").boundingBox())!; assert.ok(Math.abs((r.width * 708) / 720 / r.height - 4 / 3) < 0.01 && r.y >= -1 && r.y + r.height <= 391, JSON.stringify(r));
  // hors des boutons : rien ; image fixe : plus rien n'est lu
  const quiet = async (ms: number) => { let n = 0; const count = (q: any) => { if (/googleapis/.test(q.url())) n++; }; page.on("request", count); await page.waitForTimeout(ms); page.off("request", count); return n; };
  await press(s, 60, 440); assert.equal(await quiet(1_500), 0); assert.equal(lines(await s.journal(), /menu : (bouton) \d/g).length, 0);
  // épisodes, page suivante, 107 (titre 7), avec le lecteur habituel
  await press(s, 500, 390); await menu(s, "page des épisodes", 5); await shot(s, "episodes"); await press(s, 590, 418); await s.until("page suivante", async () => lines(await s.journal(), /menu : (bouton) \d/g).length === 2 && lines(await s.journal(), /menu : (\d+) boutons/g).length >= 7);
  await page.waitForTimeout(800); await press(s, 300, 240); await page.waitForSelector("#player:not([hidden])"); assert.equal(await page.textContent("#title"), "Épisode 107"); assert.ok(await page.isHidden("#menu"));
  await s.heard("épisode lu"); await s.until("il avance", async () => (await s.seconds()) >= 2); assert.match(await s.journal(), /menu : titre 7, chapitre 1 → titre 7/);
  // retour au menu, puis à la liste
  await s.wake(); await s.tap("to-menu"); await menu(s, "menu après l'épisode", 3); assert.ok(await page.isHidden("#player")); await page.waitForTimeout(400); assert.ok((await s.loud()) < 0.0005, "l'épisode se tait");
  await press(s, 500, 220); await page.waitForSelector("#player:not([hidden])"); assert.equal(await page.textContent("#title"), "Épisode 103", "tout lire"); await s.heard("tout lire"); await s.wake(); await s.tap("quit");
  await page.waitForSelector("#episodes li"); assert.ok(await page.isHidden("#menu"));
  // lancé depuis la liste : pas de bouton « Menu »
  await s.start(/Épisode 104/); await s.heard("depuis la liste"); assert.ok(await page.isHidden("#to-menu"));
  assert.deepEqual([s.errors, s.outside], [[], []]); await s.close();
});

test("FEAT-088 A5 : coupure, accès expiré, menu abîmé, page cachée", { skip, timeout: 120_000 }, async () => {
  const f = await open(iso), d = await Disc.open({ size: (await f.stat()).size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } }, "x"), files = (d as unknown as { files: Map<string, { sector: number; length: number }> }).files; await f.close();
  const library: Fake[] = [{ name: "DBZ_VOL_18.iso", path: iso, patch: ["VIDEO_TS.VOB", "VTS_01_0.VOB"].map((n) => [files.get(n)!.sector * 2048, Buffer.alloc(files.get(n)!.length)] as [number, Buffer]) }];
  const bad = await session({ mbit: 400, library }); await bad.page.click("#open-menu"); await bad.until("menu abîmé dit", async () => /^Menu indisponible/.test((await bad.page.textContent("#menu-message")) ?? "")); await shot(bad, "abime");
  await bad.page.click("#menu-message button"); await bad.page.waitForSelector("#episodes li"); assert.equal(await bad.page.locator("#episodes li").count(), 6); await bad.close();

  const net: Parameters<typeof session>[0] = { mbit: 100 }, s = await session(net), { page } = s;
  await page.waitForSelector("#open-menu:not([hidden])"); net.down = true; await page.click("#open-menu"); await s.until("coupure dite", async () => /Réseau perdu.*Réessayer/.test((await page.textContent("#menu-message")) ?? ""), 60_000);
  net.down = false; await page.click("#menu-message button"); await menu(s, "menu après la coupure", 3);
  // page cachée : le menu attend, puis répond
  const hide = (on: boolean) => page.evaluate((v: boolean) => { Object.defineProperty(document, "hidden", { configurable: true, get: () => v }); document.dispatchEvent(new Event("visibilitychange")); }, on);
  await hide(true); await page.waitForTimeout(300); await hide(false); await press(s, 500, 390); await menu(s, "menu après l'arrière-plan", 5);
  await page.click("#menu-list"); await page.waitForSelector("#episodes li"); net.expired = true; await page.click("#open-menu"); await page.waitForSelector("#connect:not([hidden])"); assert.match((await page.textContent("#notice"))!, /accès Google a expiré/); assert.ok(await page.isHidden("#menu"));
  assert.deepEqual([s.errors, s.outside], [[], []]); await s.close();
});

test("FEAT-088 A4, A6 : autres disques ; rien du menu pendant un épisode", { skip: skip || (existsSync(`${dir}/DBGT_01.iso`) ? false : "extraits absents"), timeout: 120_000 }, async () => {
  const seen: string[] = [], library: Fake[] = [{ name: "DBGT_01.iso", path: `${dir}/DBGT_01.iso` }, { name: "DBZ_KAI_C1D1.iso", path: `${dir}/DBZ_KAI_C1D1.iso` }, { name: "DBZ_VOL_18.iso", path: iso }, { name: "DBZ_103_FR_essai.flac", path: `${made}/s.flac` }];
  const s = await session({ mbit: 200, library, seen, first: '#iso-list .card[aria-label*="Kai"]' }), { page } = s;
  await page.waitForSelector("#episodes li"); assert.ok(await page.isHidden("#open-menu"), "Kai n'a pas de menu"); await page.click("#back");
  await page.click('#iso-list .card[aria-label*="GT"]'); await page.waitForSelector("#open-menu:not([hidden])"); await page.click("#open-menu"); await menu(s, "menu de GT", 3); await shot(s, "gt");
  await press(s, 320, 390); await page.waitForSelector("#player:not([hidden])"); assert.match((await page.textContent("#title"))!, /Épisode 1$/); await s.until("image", async () => /début du flux/.test(await s.journal())); await s.wake(); await s.tap("quit"); await page.click("#back");
  await page.click(VOL18); await page.waitForSelector("#open-menu:not([hidden])"); await page.click("#open-menu"); await menu(s, "menu", 3); await press(s, 500, 220); await s.heard("lecture"); const at = lines(await s.journal(), /(menu : )/g).length; await page.waitForTimeout(2_000);
  assert.equal(lines(await s.journal(), /(menu : )/g).length, at, "le menu ne vit plus"); assert.deepEqual([s.errors, s.outside], [[], []]); await s.close();
});
