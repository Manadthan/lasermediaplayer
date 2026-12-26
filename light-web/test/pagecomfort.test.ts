/** FEAT-079 A3, A4 — chapitres, gestes, « Passer », minuteur, verrou, commandes du système et vitesse dans la page construite, dans Chromium. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { session, skip } from "./harness.ts";

const SPOT = { left: 100, middle: 420, right: 740 };
/** Heure simulée : la page croit que [ms] de plus sont passées. */
const later = (page: any, ms: number) => page.evaluate((d: number) => { const t = Date.now.bind(Date); Date.now = () => t() + d; }, ms);

test("FEAT-079 A3 : chapitres, gestes, « Passer », minuteur, verrou, commandes du système", { skip, timeout: 170_000 }, async () => {
  const s = await session({ mbit: 60 }), { page } = s;
  const near = async (what: string, at: number, by = 6) => s.until(what, async () => { const x = await s.seconds(); return x >= at - 1 && x <= at + by && (await page.isHidden("#message")); }, 20_000);
  const tap = (x: number) => page.mouse.click(x, 150), jumps = async () => (await s.journal()).split("\n").filter((l) => /saut vers/.test(l)).length;
  await page.evaluate(() => { const m = navigator.mediaSession, set = m.setActionHandler.bind(m), g = globalThis as any; g.keys = {}; m.setActionHandler = (a, f) => { g.keys[a] = f; set(a, f); }; });
  const key = (a: string) => page.evaluate((x: string) => (globalThis as any).keys[x]({ action: x }), a);
  await s.start(/^Épisode 103/); await s.heard("103");
  // S3 : l'intro, puis le générique ; S1 : chapitres
  await s.until("Passer l'intro", async () => (await page.isVisible("#skip")) && (await page.textContent("#skip")) === "Passer l'intro →");
  if (process.env.SHOT) { await s.tap("speed"); await page.screenshot({ path: process.env.SHOT.replace(".png", "-079.png") }); await s.tap("speed"); await page.setViewportSize({ width: 390, height: 844 }); await s.wake(); await page.waitForTimeout(300); await page.screenshot({ path: process.env.SHOT.replace(".png", "-079-v.png") }); await page.setViewportSize({ width: 844, height: 390 }); }
  assert.ok(await page.isHidden("#stats") && await page.isHidden("#shift")); await s.tap("more"); await s.tap("toggle-stats"); assert.ok(await page.isVisible("#stats")); await s.tap("later"); assert.equal(await page.textContent("#trim"), "10 ms"); await s.tap("sooner"); await s.tap("toggle-stats"); await s.tap("more");
  if (await page.isVisible("#skip")) await page.click("#skip"); await near("partie A", 109); assert.ok(await page.isHidden("#skip"));
  await s.tap("chapters"); assert.deepEqual(await page.locator("#panel button").allTextContents(), ["OP (Intro) · 0:00", "Partie A · 1:49", "Partie B · 12:41", "Ending · 22:32", "Aperçu · 24:08"]);
  assert.equal(await page.locator("#panel button[aria-pressed=true]").textContent(), "Partie A · 1:49");
  await page.click("#panel >> text=/^Ending/"); await near("ending", 1352); await s.until("Passer le générique", async () => (await page.isVisible("#skip")) && (await page.textContent("#skip")) === "Passer le générique →");
  await s.tap("before"); await near("chapitre d'avant", 761); await page.waitForTimeout(4_000); await s.tap("before"); await near("début du chapitre", 761, 4); await s.tap("after"); await near("chapitre suivant", 1352);
  // S7 : écouteurs
  await key("previoustrack"); await near("précédent par les écouteurs", 761); await key("pause"); assert.equal(await page.textContent("#toggle"), "Lecture"); await key("play"); await s.heard("repris par les écouteurs"); assert.equal(await page.evaluate(() => navigator.mediaSession.metadata!.title), "Épisode 103");
  // S2 : trois touchers à droite, un seul saut de 20 s ; deux à gauche ; un seul au milieu ne saute pas
  await page.waitForTimeout(1_500); let from = await s.seconds(), n = await jumps(); await tap(SPOT.right); await page.waitForTimeout(120); await tap(SPOT.right); await page.waitForTimeout(400); await tap(SPOT.right); assert.equal(await page.textContent("#tapped"), "+20 s");
  await s.until("+20 s", async () => (await s.seconds()) >= from + 19, 8_000); assert.ok((await s.seconds()) <= from + 26); assert.equal(await jumps(), n + 1); await s.heard("après +20 s");
  await page.waitForTimeout(2_000); from = await s.seconds(); await tap(SPOT.left); await page.waitForTimeout(120); await tap(SPOT.left); await s.until("−10 s", async () => (await s.seconds()) <= from - 5, 8_000); await s.heard("après −10 s");
  n = await jumps(); const off = () => page.evaluate(() => document.getElementById("controls")!.classList.contains("off")); const was = await off(); await tap(SPOT.middle); assert.equal(await off(), !was); await page.waitForTimeout(900); assert.equal(await jumps(), n);
  // S6 : verrou
  await s.tap("lock"); assert.ok(await off()); await page.waitForTimeout(3_300); assert.ok(await page.isHidden("#unlock")); n = await jumps(); await tap(SPOT.right); await page.waitForTimeout(100); await tap(SPOT.right); await key("seekforward"); await page.waitForTimeout(900);
  assert.equal(await jumps(), n); assert.ok(await off()); assert.ok(await page.isVisible("#unlock")); await page.click("#unlock"); assert.ok(!(await off())); assert.ok(await page.isHidden("#unlock"));
  // S4 : minuteur, puis fin de l'épisode
  await s.tap("sleep"); await page.click('#panel >> text="15 min"'); await s.until("affiché", async () => /^⏱ 1[45] min$/.test(await page.textContent("#sleep"))); await later(page, 15 * 60_000);
  await s.until("pause", async () => (await page.textContent("#toggle")) === "Lecture"); assert.equal(await page.textContent("#sleep"), "Minuteur"); assert.match(await page.textContent("#caption"), /^Minuteur/); const still = await s.seconds(); await page.waitForTimeout(1_000); assert.equal(await s.seconds(), still);
  await s.tap("toggle"); await s.heard("reprise"); await s.tap("sleep"); await page.click("#panel >> text=Fin de l'épisode"); assert.equal(await page.textContent("#sleep"), "⏱ Fin ép."); await s.slide(998);
  await s.until("arrêt en fin d'épisode", async () => page.isHidden("#player"), 30_000); await page.waitForTimeout(6_000); assert.ok(await page.isHidden("#player"));
  const j = await s.journal(); assert.ok(!/ERREUR/.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-079 A4 : 1,25× et 1,5×, image et sous-titres calés, 0 image perdue ; 1× ensuite", { skip, timeout: 170_000 }, async () => {
  const s = await session({ mbit: 40, probe: true }), { page } = s; await page.evaluate(() => localStorage.setItem("lmp.subtitles", '"fr"'));
  await s.start(/^Épisode 104/); await s.heard("104"); await s.slide(200); await s.until("saut", async () => (await s.seconds()) >= 295); await s.heard("après le saut");
  for (const v of [1.25, 1.5]) {
    await s.tap("speed"); await page.click(`#panel >> text="${String(v).replace(".", ",")}×"`); assert.equal(await page.textContent("#speed"), `${String(v).replace(".", ",")}×`); await page.waitForTimeout(1_000);
    const [at, t] = await page.evaluate(() => [Number((globalThis as any).images.at(-1)[0]), performance.now()]) as [number, number]; await page.waitForTimeout(20_000);
    const [to, u] = await page.evaluate(() => [Number((globalThis as any).images.at(-1)[0]), performance.now()]) as [number, number], real = (to - at) / 90 / (u - t);
    console.log(`A4 : ${v}× demandé, ${real.toFixed(3)}× mesuré`); assert.ok(Math.abs(real / v - 1) < 0.01, `${real}`); assert.ok((await s.loud()) > 0);
  }
  await s.tap("speed"); await page.click('#panel >> text="0,75×"'); await page.waitForTimeout(3_000); await s.tap("quit");
  const j = await s.journal(), [, lost, med] = /BILAN.*?(\d+) perdues.*méd ([\d.]+)/.exec(j)!; console.log(`A4 : ${lost} images perdues, écart image/son médian ${med} ms`);
  assert.equal(Number(lost), 0); assert.ok(Number(med) <= 15); assert.ok(!/ERREUR|mise en mémoire à/.test(j), j);
  await s.start(/^Épisode 103/); await s.heard("103"); assert.equal(await page.textContent("#speed"), "1×"); assert.deepEqual(s.errors, []); await s.close();
});
