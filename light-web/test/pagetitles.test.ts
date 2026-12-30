/** FEAT-107 A2, A3 — nom des épisodes de Saint Seiya (tout le volume dans un titre) et de Spin City, dans la page construite, dans Chromium (LIGHT_EXTRACTS). */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { test } from "node:test";
import { session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", SEIYA = "SAINT_SEIYA_SANCTUAIRE_VOL_1", SPIN = "SPIN_CITY_SEASON_1_DISC_1", skip = noPage || (existsSync(`${dir}/${SEIYA}.iso`) ? false : "extraits des disques absents");
const disc = (name: string): Fake => ({ name: `${name}.iso`, path: `${dir}/${name}.iso` });

test("FEAT-107 A2, A3 : versions du volume, chapitres au nom des épisodes, reprise, point d'avant la version", { skip, timeout: 100_000 }, async () => {
  const s = await session({ mbit: 60, library: [disc(SEIYA), disc(SPIN)], first: null }), { page } = s;
  const enter = async (name: string) => { await page.click(`#iso-list .card[aria-label*="${name}"]`); await page.waitForSelector("#episodes .go"); };
  const shot = async (name: string) => { if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", `-107-${name}.png`) }); };
  await page.waitForSelector("#iso-list button"); await enter("Saint Seiya");
  const rows = await page.locator("#episodes .go").allTextContents() as string[]; assert.ok(rows.every((r) => /^(Épisodes 1 à 6 — |Menus animés)/.test(r)), rows.join("\n"));
  await s.start(/^Épisodes 1 à 6 — VF, générique japonais/); await s.heard("Saint Seiya"); assert.equal(await page.textContent("#title"), "Épisodes 1 à 6");
  await s.tap("chapters"); await page.waitForTimeout(300); const panel = (await page.locator("#panel button").allTextContents()) as string[]; await shot("chapitres");
  assert.equal(panel.length, 33); assert.match(panel[1]!, /^Épisode 1 — .+ · \d:\d\d$/); assert.match(panel[6]!, /Épisode 2 — Que brûlent les météores de Pégase ! · 24:2\d/); assert.match(panel[7]!, /^\D*8 · /);
  assert.equal(panel.filter((x) => /Épisode \d — /.test(x)).length, 6); await s.tap("chapters");
  await s.until("12 s", async () => (await s.seconds()) >= 12, 30_000); await s.tap("quit"); assert.match(await page.textContent("#resume-button"), /, épisodes 1 à 6, à 0:1\d/);
  await page.click("#back"); await enter("Spin City"); await s.start(/^Épisode 1 /); await s.heard("Spin City"); await s.until("12 s", async () => (await s.seconds()) >= 12, 30_000); await s.tap("quit");
  assert.match(await page.locator("#episodes .go").first().textContent(), /^Épisode 1 — Pilot .*Reprise 0:1\d$/); await shot("spin");
  // S5 : point écrit par la version d'avant, sans nom : la clé est le n° de titre
  await page.evaluate(() => { const v = JSON.parse(localStorage.getItem("lmp.saved")!); delete v.episode.name; delete v.episode.detail; localStorage.setItem("lmp.saved", JSON.stringify(v)); });
  await page.reload(); await page.click("text=/Reprendre .*, (titre|épisode) 1, à 0:1/"); await s.heard("reprise"); assert.equal(await page.textContent("#title"), "Épisode 1"); assert.ok((await s.seconds()) >= 11);
  assert.ok(!/ERREUR/.test(await s.journal())); assert.deepEqual(s.errors, []); await s.close();
});
