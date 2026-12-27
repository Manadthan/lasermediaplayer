/** FEAT-088 A4-A6 — la page construite, menus du DVD : ouvrir, choisir, lire, revenir ; pannes ; aucun bruit pendant un épisode. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { Disc } from "../src/core/disc.ts";
import { shorten } from "./shorten.ts";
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

const hidden = (s: Session, on: boolean) => s.page.evaluate((v: boolean) => { Object.defineProperty(document, "hidden", { configurable: true, get: () => v }); document.dispatchEvent(new Event("visibilitychange")); }, on);
/** Sortie suspendue : l'écoute garde ses derniers échantillons. */
const asleep = (s: Session) => s.page.evaluate(() => ((globalThis as Record<string, unknown>).ear as AnalyserNode).context.state === "suspended");
const silent = async (s: Session, what: string) => { await s.page.waitForTimeout(500); for (let i = 0; i < 8; i++) { assert.ok((await s.loud()) < 0.0005 || (await asleep(s)), what); await s.page.waitForTimeout(100); } };
test("FEAT-089 A2 : musique d'un menu : entendue, coupée, reprise ; plus rien après le menu ni page cachée", { skip: skip || (existsSync(`${dir}/DBGT_01.iso`) ? false : "extraits absents"), timeout: 120_000 }, async () => {
  const s = await session({ mbit: 60, library: [{ name: "DBGT_01.iso", path: `${dir}/DBGT_01.iso` }, { name: "DBZ_VOL_18.iso", path: iso }], first: '#iso-list .card[aria-label*="GT"]' }), { page } = s, music = async (what: string) => s.until(what, async () => (await s.loud()) > 0.002, 15_000);
  await page.waitForSelector("#open-menu:not([hidden])"); await page.click("#open-menu"); await menu(s, "menu de GT", 3); await music("musique"); assert.equal(await page.textContent("#menu-sound"), "Son : allumé"); await shot(s, "musique");
  await page.click("#menu-sound"); assert.equal(await page.textContent("#menu-sound"), "Son : coupé"); await silent(s, "coupé"); await page.click("#menu-sound"); await music("reprise");
  await hidden(s, true); await silent(s, "page cachée"); await hidden(s, false); await music("page revenue");
  // menu quitté ; le choix « coupé » reste au retour
  await page.click("#menu-list"); await page.waitForSelector("#episodes li"); await silent(s, "menu quitté");
  await page.click("#open-menu"); await menu(s, "rouvert", 3); await music("rouvert, avec sa musique"); await page.click("#menu-sound"); await page.click("#menu-list"); await page.waitForSelector("#episodes li");
  await page.click("#open-menu"); await menu(s, "rouvert, coupé", 3); await s.until("bouton", () => page.isVisible("#menu-sound")); assert.equal(await page.textContent("#menu-sound"), "Son : coupé"); await silent(s, "choix gardé");
  // un épisode a son propre son, même menu coupé ; à son arrivée, celui du menu s'est tu
  await press(s, 320, 390); await page.waitForSelector("#player:not([hidden])"); await s.heard("épisode"); await s.wake(); await s.tap("quit"); await page.click("#back");
  // pas de musique sur ce disque : pas de bouton
  await page.click(VOL18); await page.waitForSelector("#open-menu:not([hidden])"); await page.click("#open-menu"); await menu(s, "menu sans musique", 3); await page.waitForTimeout(800); assert.ok(await page.isHidden("#menu-sound"));
  assert.deepEqual([s.errors, s.outside], [[], []]); await s.close();
});

test("FEAT-089 A2 : un titre hors de la liste se lit dans le menu, avec son son, puis le menu revient", { skip, timeout: 120_000 }, async () => {
  // étiquette d'un volume de cinq épisodes : le sixième n'est plus dans la liste
  const library: Fake[] = [{ name: "DBZ_VOL_23.iso", path: iso, patch: [[16 * 2048 + 40 + 8, Buffer.from("23")], ...(await shorten([8], 4, true))] }];
  const s = await session({ mbit: 200, library, first: "#iso-list .card" }), { page } = s, seen = async () => lines(await s.journal(), /menu : titre (\d+), absent/g).length, count = async () => lines(await s.journal(), /menu : (\d+) boutons/g).length;
  await page.waitForSelector("#episodes li"); assert.equal(await page.locator("#episodes li").count(), 5);
  const toBonus = async (n: number) => { await press(s, 500, 390); await menu(s, "page des épisodes", 5); const at = await count(); await press(s, 590, 418); await s.until("page suivante", async () => (await count()) > at); await page.waitForTimeout(800); await press(s, 300, 330); await s.until("bonus lu", async () => (await seen()) === n); await s.until("bonus entendu", async () => (await s.loud()) > 0.0005, 20_000); assert.ok(await page.isVisible("#menu")); assert.ok(await page.isHidden("#player")); };
  await page.click("#open-menu"); await menu(s, "menu", 3); await toBonus(1); await shot(s, "bonus");
  let at = await count(); await page.click("#menu-root"); await s.until("menu, à la main", async () => (await count()) > at && lines(await s.journal(), /menu : (\d+) boutons/g).at(-1) !== "0"); await silent(s, "bonus quitté");
  await page.click("#menu-list"); await page.waitForSelector("#episodes li"); await page.click("#open-menu"); await menu(s, "menu rouvert", 3); await toBonus(2);
  at = await count(); await s.until("menu, à la fin du bonus", async () => (await count()) > at && lines(await s.journal(), /menu : (\d+) boutons/g).at(-1) !== "0", 30_000); await silent(s, "bonus fini");
  assert.deepEqual([s.errors, s.outside], [[], []]); await s.close();
});

test("FEAT-089 A3 : sans réseau, pas de « Menu DVD » ; l'épisode gardé se lit", { skip, timeout: 120_000 }, async () => {
  const library: Fake[] = [{ name: "DBZ_VOL_18.iso", path: iso, patch: await shorten([3], 18) }, { name: "DBZ_103_FR_essai.flac", path: `${made}/s.flac` }];
  const net: Parameters<typeof session>[0] = { mbit: 400, library, keep: true }, s = await session(net), { page } = s, row = page.locator("#episodes li").first();
  await row.waitFor(); await page.waitForSelector("#open-menu:not([hidden])"); await row.locator(".more").click(); await row.getByText("Télécharger", { exact: true }).click(); await s.until("gardé", async () => /Sur l'appareil : 1 épisode/.test((await page.textContent("#offline"))!), 60_000);
  await s.context.setOffline(true); await s.until("plus de bouton", () => page.isHidden("#open-menu")); await s.context.setOffline(false); await s.until("bouton revenu", () => page.isVisible("#open-menu"));
  await page.evaluate(() => navigator.serviceWorker.ready.then(() => {})); net.down = true; await s.context.setOffline(true); await page.reload(); await s.until("accueil sans réseau", async () => /Hors ligne : voici/.test((await page.textContent("#offline"))!)); await page.waitForSelector("#iso-list .card"); await page.click("#iso-list .card"); await row.waitFor(); assert.ok(await page.isHidden("#open-menu"));
  await s.start(/Épisode 103/); await s.heard("lecture sans réseau"); assert.deepEqual([s.errors, s.outside], [[], []]); await s.close();
});
