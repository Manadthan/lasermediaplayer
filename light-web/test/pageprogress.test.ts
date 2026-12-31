/** FEAT-078 A3 — deux disques en cours, reprise de chacun, menu, « Vu », accueil, filtres et disque disparu, dans la page construite, dans Chromium. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { test } from "node:test";
import { session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", SPIN = "SPIN_CITY_SEASON_1_DISC_1", skip = noPage || (existsSync(`${dir}/${SPIN}.iso`) ? false : "extraits des disques absents");

test("FEAT-078 A3 : chaque disque reprend où il en était ; menu, vu, accueil, filtres, disque disparu", { skip, timeout: 170_000 }, async () => {
  const library: Fake[] = [{ name: "DBZ_VOL_18.iso", path: process.env.LIGHT_ISO! }, { name: "DBZ_103_FR_essai.flac", path: process.env.LIGHT_FLAC! }, { name: `${SPIN}.iso`, path: `${dir}/${SPIN}.iso` }];
  const s = await session({ mbit: 60, library, first: null }), { page } = s;
  const enter = async (name: string) => { if (await page.isVisible("#back")) await page.click("#back"); await page.click(`#iso-list .card[aria-label*="${name}"]`); await page.waitForSelector("#episodes .go"); };
  const row = (label: RegExp) => page.locator("#episodes li").filter({ has: page.locator(".go").filter({ hasText: label }) }).first(), text = (label: RegExp) => row(label).locator(".go").textContent() as Promise<string>;
  const act = async (label: RegExp, what: string) => { const r = row(label); await r.locator(".more").click(); await r.getByText(what, { exact: true }).click(); };
  const filters = () => page.locator("#filters button").allTextContents() as Promise<string[]>;
  const mark = async (label: RegExp) => { const [, m, sec] = /Reprise (\d+):(\d\d)$/.exec(await text(label))!; return Number(m) * 60 + Number(sec); };
  const moving = async () => { const at = await s.seconds(); await s.until("lecture repartie", async () => (await s.seconds()) >= at + 1); };
  await page.waitForSelector("#iso-list .card"); assert.deepEqual(await filters(), ["Tout (2)", "DVD (2)", "CD (0)", "En cours (0)", "Non vus (2)", "Tri : Nom"]);
  // S1 : deux disques quittés
  await enter("Vol. 18"); assert.equal(await text(/^Épisode 103/), "Épisode 103 · VF · Japonais (DVD)"); await row(/^Épisode 103/).locator(".go").click(); await s.heard("103");
  await s.slide(300); await s.until("saut", async () => (await s.seconds()) > 430); await moving(); await s.tap("quit"); const first = await mark(/^Épisode 103/); assert.ok(first >= 440 && first < 460, `${first}`);
  await enter("Spin City"); await row(/^Épisode 1 /).locator(".go").click(); await s.heard("titre 1"); await s.track("Anglais (DVD) 2"); await s.until("12 s", async () => (await s.seconds()) >= 12, 30_000); await s.tap("quit");
  const second = await mark(/^Épisode 1 /); assert.ok(second >= 12);
  // S2 : page rouverte, chacun reprend avec sa piste
  await page.reload(); await page.waitForSelector("#iso-list .card"); assert.match(await page.textContent("#resume-button"), /épisode 1, à 0:1/);
  for (const [disc, label, at, track] of [["Vol. 18", /^Épisode 103/, first, "VF"], ["Spin City", /^Épisode 1 /, second, "Anglais (DVD) 2"]] as const) {
    await enter(disc); await row(label).locator(".go").click(); await page.waitForSelector("#player", { state: "visible" }); await s.heard(disc); const now = await s.seconds();
    assert.ok(now >= at - 1 && now <= at + 8, `${disc} : ${now} au lieu de ${at}`); assert.equal(await page.textContent("#track"), `Piste : ${track}`); await s.tap("quit");
  }
  // S3, S4, S5 : menu, accueil, filtres
  await enter("Vol. 18"); await act(/^Épisode 104/, "Marquer comme vu"); assert.match(await text(/^Épisode 104/), / · Vu$/); assert.equal(await row(/^Épisode 104/).getByText("Effacer la reprise").count(), 0);
  if (process.env.SHOT) { await page.setViewportSize({ width: 390, height: 844 }); await row(/^Épisode 103/).locator(".more").click(); await page.screenshot({ path: process.env.SHOT.replace(".png", "-078-disque.png") }); await row(/^Épisode 103/).locator(".more").click(); }
  await page.click("#back"); const card = '#iso-list .card[aria-label*="Vol. 18"]'; assert.equal(await page.textContent(`${card} .done`), "1/6"); assert.ok(await page.isVisible(`${card} .advance`)); assert.ok(await page.isVisible('#iso-list .card[aria-label*="Spin City"] .advance'));
  if (process.env.SHOT) { await page.screenshot({ path: process.env.SHOT.replace(".png", "-078-accueil.png") }); await page.setViewportSize({ width: 844, height: 390 }); }
  assert.deepEqual(await filters(), ["Tout (2)", "DVD (2)", "CD (0)", "En cours (2)", "Non vus (0)", "Tri : Nom"]);
  await page.click("#filters >> text=/^Non vus/"); assert.match(await page.textContent("#iso-list"), /Rien ne correspond/); await page.click("text=Tout afficher"); assert.equal(await page.locator("#iso-list .card").count(), 2);
  await page.click("#filters >> text=/^En cours/"); await page.fill("#filter", "105"); assert.deepEqual(await page.locator("#iso-list .line .label").allTextContents(), ["Épisode 105"]); await page.fill("#filter", ""); await page.click("#filters >> text=/^En cours/");
  await enter("Spin City"); await act(/^Épisode 1 /, "Effacer la reprise"); assert.ok(!/Reprise/.test(await text(/^Épisode 1 /))); await page.click("#back"); assert.deepEqual(await filters(), ["Tout (2)", "DVD (2)", "CD (0)", "En cours (1)", "Non vus (1)", "Tri : Nom"]);
  assert.ok(await page.isHidden("#resume"));                                             // c'était elle, la dernière lecture
  // vu à la fin, plus rien à reprendre
  await enter("Vol. 18"); await row(/^Épisode 103/).locator(".go").click(); await page.waitForSelector("#player", { state: "visible" }); await s.heard("103"); await s.slide(998);
  await s.until("carte", async () => /Épisode 104 dans/.test(await page.textContent("#message")), 30_000); await page.click("text=Annuler"); assert.match(await text(/^Épisode 103/), / · Vu$/);
  await act(/^Épisode 103/, "Marquer comme non vu"); assert.equal(await text(/^Épisode 103/), "Épisode 103 · VF · Japonais (DVD)");
  // S7 : l'ISO de la dernière lecture n'est plus sur Drive
  await enter("Spin City"); await s.start(/^Épisode 1 /); await s.heard("titre 1"); await s.until("12 s", async () => (await s.seconds()) >= 12, 30_000); await s.tap("quit"); assert.ok(await page.isVisible("#resume"));
  library.pop(); await page.reload(); await s.until("disque disparu", async () => (await page.locator("#iso-list .card").count()) === 1); assert.ok(await page.isHidden("#resume"));
  const j = await s.journal(); assert.ok(!/ERREUR/.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});
