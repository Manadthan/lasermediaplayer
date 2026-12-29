/** FEAT-080 A4 — filtres, proportions, comparaison, original, pause et shader refusé dans la page construite, dans Chromium. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { session, skip } from "./harness.ts";

test("FEAT-080 A4 : filtres, proportions, avant / après, original, pause ; choix gardés ; complément refusé sans écran noir", { skip, timeout: 170_000 }, async () => {
  const s = await session({ mbit: 60 }), { page } = s, pick = async (l: string) => { await s.wake(); if (!(await page.isVisible("#panel"))) await s.tap("profile"); await page.click(`#panel >> text="${l}"`); };
  /** Empreinte de l'image affichée, commandes cachées. */
  const look = async () => { await page.evaluate(() => document.getElementById("controls")!.style.setProperty("visibility", "hidden")); await page.waitForTimeout(300); const b = (await page.screenshot()) as Buffer; await page.evaluate(() => document.getElementById("controls")!.style.removeProperty("visibility")); return b.toString("base64"); };
  await s.start(/^Épisode 103/); await s.heard("103"); await s.slide(300); await s.until("saut", async () => (await s.seconds()) > 443); await s.heard("après le saut"); await s.tap("toggle"); await page.waitForTimeout(500);
  const pure = await look(); assert.equal(await look(), pure, "image fixe en pause");
  await s.tap("profile"); assert.deepEqual(await page.locator("#panel button").allTextContents(), ["Puriste", "Léger", "Anime 90s", "Proportions : SMPTE", "Proportions : Brutes"]);
  await pick("Léger"); const light = await look(); await pick("Anime 90s"); const anime = await look(); assert.equal(new Set([pure, light, anime]).size, 3); assert.equal(await look(), anime);
  assert.equal(await page.textContent("#profile"), "Filtre : Anime 90s");
  // proportions
  await pick("Proportions : Brutes"); const raw = await look(); assert.notEqual(raw, anime); assert.equal(await page.evaluate(() => document.getElementById("dvd-subtitle")!.style.width === `${document.getElementById("video")!.getBoundingClientRect().width}px`), true);
  await pick("Proportions : SMPTE"); assert.equal(await look(), anime);
  // original tant que le doigt reste
  await s.wake(); const hold = await page.locator('#panel >> text="Maintenir : Original"').boundingBox(); await page.mouse.move(hold!.x + 20, hold!.y + 10); await page.mouse.down(); const original = await look(); await page.mouse.up(); assert.notEqual(original, anime); assert.equal(await look(), anime);
  // avant / après : la poignée suit le doigt et s'arrête à 5 %
  await pick("Avant / Après"); const line = async () => { const [l, v] = await Promise.all([page.locator("#split").boundingBox(), page.locator("#video").boundingBox()]); return (l!.x + l!.width / 2 - v!.x) / v!.width; };
  assert.ok(Math.abs((await line()) - 0.5) < 0.01); const half = await look(); assert.notEqual(half, anime);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-080.png") });
  const b = (await page.locator("#split").boundingBox())!, v = (await page.locator("#video").boundingBox())!; await page.mouse.move(b.x + b.width / 2, 125); await page.mouse.down(); await page.mouse.move(v.x + v.width * 0.8, 125, { steps: 5 }); assert.ok(Math.abs((await line()) - 0.8) < 0.02); await page.mouse.move(v.x - 50, 125, { steps: 5 }); await page.mouse.up(); assert.ok(Math.abs((await line()) - 0.05) < 0.01);
  await pick("Avant / Après"); assert.ok(await page.isHidden("#split")); assert.equal(await look(), anime);
  await pick("Puriste"); assert.equal(await page.locator('#panel >> text="Avant / Après"').count(), 0); assert.equal(await look(), pure); await pick("Léger");
  // lecture en Léger, au plus 1 % d'images perdues : tout est dessiné ici sans carte graphique (Anime 90s y prend plus que la durée d'une image) ; choix gardé après rechargement
  await s.tap("toggle"); await s.heard("reprise"); await page.waitForTimeout(8_000); await s.tap("toggle"); await pick("Anime 90s"); await s.tap("quit");
  let j = await s.journal(); assert.ok(!/ERREUR|refusé|trop lent/.test(j), j); { const [, shown, lost] = /BILAN.*?(\d+) images affichées, (\d+) perdues/.exec(j)!.map(Number); console.log(`A4 : ${lost} images perdues sur ${shown! + lost!}`); assert.ok(shown! > 200 && lost! <= 0.01 * shown!); }
  // compléments refusés par le navigateur : la lecture continue
  await page.addInitScript(() => { const make = WebGL2RenderingContext.prototype.shaderSource; WebGL2RenderingContext.prototype.shaderSource = function (sh, text) { make.call(this, sh, /^uniform .*uHistory;|^#define (HISTORY|NEXT|WIDE|VERTICAL)$/m.test(text) ? "refusé" : text); }; });
  await page.reload(); await page.click('#iso-list button[aria-label*="Vol. 18"]'); await s.start(/^Épisode 103/); await s.heard("103 sans compléments"); assert.equal(await page.textContent("#profile"), "Filtre : Anime 90s");
  j = await s.journal(); assert.equal((j.match(/filtre sans un complément/g) ?? []).length, 5, j); assert.ok(!/ERREUR/.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});
