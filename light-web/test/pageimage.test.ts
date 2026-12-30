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
  await s.tap("profile"); assert.deepEqual(await page.locator("#panel button").allTextContents(), ["Puriste", "Léger", "Film / série", "Anime 90s", "Anime4K", "Proportions : SMPTE", "Proportions : Brutes"]);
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

test("FEAT-098 A3, A4 : Anime4K moyen, complet forcé et gardé même trop lent, préparé sans figer, comparé ; niveau refusé → suivant, puis Anime 90s", { skip, timeout: 240_000 }, async () => {
  const s = await session({ mbit: 60 }), { page } = s, pick = async (l: string) => { await s.wake(); if (!(await page.isVisible("#panel"))) await s.tap("profile"); await page.click(`#panel >> text="${l}"`); };
  const look = async () => { await page.evaluate(() => document.getElementById("controls")!.style.setProperty("visibility", "hidden")); await page.waitForTimeout(400); const b = (await page.screenshot()) as Buffer; await page.evaluate(() => document.getElementById("controls")!.style.removeProperty("visibility")); return b.toString("base64"); };
  const ready = (level: string) => s.until(`Anime4K ${level}`, async () => new RegExp(`filtre Anime4K \\(${level}\\) à l'écran`).test(await s.journal()), 90_000);
  // compte les programmes liés entre deux images dessinées à l'écran, et les shaders d'Anime4K
  await page.addInitScript(() => {
    const p = WebGL2RenderingContext.prototype, w = window as any, link = p.linkProgram, draw = p.drawArrays, bind = p.bindFramebuffer, text = p.shaderSource; w.seen = { most: 0, since: 0, shaders: 0 }; let screen = true;
    p.linkProgram = function (x) { w.seen.most = Math.max(w.seen.most, ++w.seen.since); link.call(this, x); };
    p.bindFramebuffer = function (t, b) { screen = b === null; bind.call(this, t, b); };
    p.drawArrays = function (...a) { if (screen) w.seen.since = 0; draw.apply(this, a); };
    p.shaderSource = function (x, t) { if (t.includes("bloc97/Anime4K")) w.seen.shaders++; text.call(this, x, t); };
  });
  await page.reload(); await page.click('#iso-list button[aria-label*="Vol. 18"]'); await s.start(/^Épisode 103/); await s.heard("103"); await pick("Léger"); await page.waitForTimeout(500);
  assert.equal(await page.evaluate(() => (window as any).seen.shaders), 0, "un autre filtre ne compile rien d'Anime4K");
  await page.evaluate(() => { (window as any).seen.most = (window as any).seen.since = 0; }); await pick("Anime4K"); await page.waitForTimeout(700);
  assert.ok(!/Anime4K \(moyen\) à l'écran/.test(await s.journal()), "préparé derrière le filtre d'avant");
  assert.ok((await page.evaluate(() => (window as any).seen.most)) <= 1, "au plus un programme par image");
  await s.tap("toggle"); await ready("moyen"); assert.equal(await page.evaluate(() => (window as any).seen.shaders), 17); const medium = await look();
  // allégé : aucun shader de plus, gardé quand on revient au filtre et après rechargement
  await pick("Niveau : Allégé"); assert.deepEqual((await page.locator("#panel button").allTextContents()).filter((t: string) => t.startsWith("Niveau")), ["Niveau : Allégé", "Niveau : Moyen", "Niveau : Complet"]);
  const small = await look(); assert.notEqual(small, medium); await pick("Anime 90s"); await pick("Anime4K"); assert.equal(await look(), small); assert.equal(await page.evaluate(() => (window as any).seen.shaders), 17);
  assert.equal(await page.evaluate(() => localStorage.getItem("lmp.anime4k-level")), '"allege"');
  await pick("Niveau : Complet"); await ready("complet"); assert.equal(await page.evaluate(() => (window as any).seen.shaders), 17 + 35);
  assert.equal(await page.textContent("#profile"), "Filtre : Anime4K"); const best = await look(); assert.notEqual(best, medium); assert.equal(await look(), best, "image fixe en pause");
  await pick("Anime 90s"); const anime = await look(); assert.notEqual(anime, best); await pick("Anime4K"); assert.equal(await look(), best); assert.equal(await page.evaluate(() => (window as any).seen.shaders), 17 + 35, "rien à recompiler");
  await pick("Avant / Après"); const half = await look(); assert.notEqual(half, best); await pick("Avant / Après"); assert.equal(await look(), best);
  await s.wake(); const hold = await page.locator('#panel >> text="Maintenir : Original"').boundingBox(); await page.mouse.move(hold!.x + 20, hold!.y + 10); await page.mouse.down(); assert.notEqual(await look(), best); await page.mouse.up(); assert.equal(await look(), best);
  // forcé et trop lent (comme sur l'iPhone 13 : une image toutes les 90 ms, le reste suit) : il reste, et prévient une fois
  await page.evaluate(() => { const p = WebGL2RenderingContext.prototype, draw = p.drawArrays; p.drawArrays = function (...a) { if (this.getParameter(this.FRAMEBUFFER_BINDING) === null) draw.apply(this, a); }; const slow = () => { for (const t = performance.now(); performance.now() - t < 90;); requestAnimationFrame(slow); }; slow(); });
  await s.tap("toggle"); await s.until("trop lent, gardé", async () => /\(complet\) trop lent .*gardé : niveau forcé/.test(await s.journal()), 90_000); assert.match(await page.textContent("#caption"), /Niveau : Moyen/);
  await s.tap("quit"); let j = await s.journal(); assert.ok(!/Z filtre Anime4K \(moyen\)/.test(j.slice(j.indexOf("niveau complet forcé"))), "aucune descente"); assert.ok(!/ERREUR/.test(j), j); assert.match(j, /BILAN.*filtre .*Anime4K \(complet\)/);
  // shader refusé : le complet laisse la place au moyen, déjà prêt avant la première image
  await page.addInitScript(() => { const p = WebGL2RenderingContext.prototype, make = p.shaderSource; p.shaderSource = function (x, t) { make.call(this, x, t.includes("CNN-(VL)") ? "refusé" : t); }; });
  await page.reload(); assert.equal(await page.textContent("#profile"), "Filtre : Anime4K"); await page.click('#iso-list button[aria-label*="Vol. 18"]'); await s.start(/^Épisode 103/); await s.heard("103 au niveau moyen"); await s.tap("toggle"); await ready("moyen");
  j = await s.journal(); assert.match(j, /ERREUR niveau refusé : Anime4K \(complet\)/); assert.match(j, /LECTURE.*filtre Anime4K \(moyen\)/); assert.notEqual(await look(), anime);
  assert.equal(await page.evaluate(() => localStorage.getItem("lmp.anime4k-level")), '"moyen"', "un complet refusé n'est pas réessayé"); await s.tap("quit");
  // textures refusées : Anime 90s, et l'épisode suivant y commence
  await page.addInitScript(() => { const p = WebGL2RenderingContext.prototype, store = p.texStorage2D, check = p.checkFramebufferStatus; let half = false; p.texStorage2D = function (...a) { half = a[2] === this.RGBA16F; store.apply(this, a); }; p.checkFramebufferStatus = function (t) { return half ? 0 : check.call(this, t); }; });
  await page.reload(); await page.click('#iso-list button[aria-label*="Vol. 18"]'); await s.start(/^Épisode 103/); await s.heard("103 en Anime 90s"); await s.tap("toggle"); assert.equal(await page.textContent("#profile"), "Filtre : Anime 90s");
  j = await s.journal(); assert.match(j, /ERREUR filtre refusé : Anime4K \(allégé\)/); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-108 A2 à A4 : Film / série choisi, gardé, comparé ; trop lent : allégé puis Léger ; épisode suivant au complet ; FSR refusé → allégé, netteté refusée → Léger", { skip, timeout: 240_000 }, async () => {
  const s = await session({ mbit: 60 }), { page } = s, pick = async (l: string) => { await s.wake(); if (!(await page.isVisible("#panel"))) await s.tap("profile"); await page.click(`#panel >> text="${l}"`); };
  const look = async () => { await page.evaluate(() => document.getElementById("controls")!.style.setProperty("visibility", "hidden")); await page.waitForTimeout(400); const b = (await page.screenshot()) as Buffer; await page.evaluate(() => document.getElementById("controls")!.style.removeProperty("visibility")); return b.toString("base64"); };
  await s.start(/^Épisode 103/); await s.heard("103"); await s.slide(300); await s.until("saut", async () => (await s.seconds()) > 443); await s.heard("après le saut");
  await pick("Film / série"); await s.heard("sans arrêt de la lecture"); await s.tap("toggle"); await page.waitForTimeout(500);
  assert.equal(await page.textContent("#profile"), "Filtre : Film / série"); assert.equal(await page.locator("#panel button").filter({ hasText: "Niveau" }).count(), 0); assert.equal(await page.evaluate(() => localStorage.getItem("lmp.profile")), '"film"');
  const film = await look(); assert.equal(await look(), film, "image fixe en pause");
  await pick("Léger"); const light = await look(); await pick("Anime 90s"); const anime = await look(); await pick("Puriste"); const pure = await look(); assert.equal(new Set([pure, light, film, anime]).size, 4); await pick("Film / série");
  await pick("Avant / Après"); const half = await look(); assert.notEqual(half, pure); await pick("Avant / Après"); const again = await look(); assert.notEqual(half, again);
  await s.wake(); const hold = await page.locator('#panel >> text="Maintenir : Original"').boundingBox(); await page.mouse.move(hold!.x + 20, hold!.y + 10); await page.mouse.down(); const original = await look(); assert.ok(original !== again && original !== half); await page.mouse.up(); assert.equal(await look(), again);
  // appareil lent : une image toutes les 90 ms
  await page.evaluate(() => { const w = window as any; w.lent = true; const slow = () => { if (!w.lent) return; for (const t = performance.now(); performance.now() - t < 90;); requestAnimationFrame(slow); }; slow(); });
  await s.tap("toggle"); await s.until("allégé", async () => /filtre Film \/ série trop lent/.test(await s.journal()), 60_000); assert.equal(await page.textContent("#caption"), "Film / série trop lent ici : image en Film / série allégé.");
  assert.equal(await page.textContent("#profile"), "Filtre : Film / série");
  await s.until("Léger", async () => /filtre Film \/ série allégé trop lent/.test(await s.journal()), 60_000); assert.equal(await page.textContent("#caption"), "Film / série allégé trop lent ici : image en Léger."); assert.equal(await page.textContent("#profile"), "Filtre : Léger");
  await page.evaluate(() => { (window as any).lent = false; }); await s.tap("quit"); let j = await s.journal(); assert.ok(!/ERREUR/.test(j), j); assert.match(j, /BILAN.*filtre .*Film \/ série allégé/);
  await s.start(/^Épisode 104/); await s.heard("104"); j = await s.journal(); assert.match(j.split("\n").filter((l: string) => l.includes("LECTURE")).at(-1)!, /filtre Film \/ série$/, "le complet est réessayé"); await s.tap("quit");
  // refusés par le navigateur, page rechargée : choix gardé
  const refuse = (word: string) => page.addInitScript((word: string) => { const p = WebGL2RenderingContext.prototype, make = p.shaderSource; p.shaderSource = function (x, t) { make.call(this, x, t.includes(word) ? "refusé" : t); }; }, word);
  await refuse("uInputTex"); await page.reload(); assert.equal(await page.textContent("#profile"), "Filtre : Film / série"); await page.click('#iso-list button[aria-label*="Vol. 18"]'); await s.start(/^Épisode 103/); await s.heard("103 allégé"); await s.tap("toggle");
  j = await s.journal(); assert.match(j, /ERREUR niveau refusé : Film \/ série/); assert.match(j.split("\n").filter((l: string) => l.includes("LECTURE")).at(-1)!, /filtre Film \/ série allégé$/); assert.equal(await page.textContent("#profile"), "Filtre : Film / série"); const small = await look(); await pick("Léger"); assert.notEqual(await look(), small); await pick("Film / série"); assert.match((await page.textContent("#caption"))!, /^Film \/ série indisponible ici : Film \/ série allégé/); await s.tap("quit");
  await refuse("uAmount"); await page.reload(); await page.click('#iso-list button[aria-label*="Vol. 18"]'); await s.start(/^Épisode 103/); await s.heard("103 en Léger"); assert.equal(await page.textContent("#profile"), "Filtre : Léger");
  j = await s.journal(); assert.match(j, /ERREUR filtre refusé : Film \/ série/); assert.deepEqual(s.errors, []); await s.close();
});
