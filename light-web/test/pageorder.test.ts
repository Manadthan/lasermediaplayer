/** FEAT-082 A2 — ranger à la main dans la page construite : série, disque, coffrets, rechargement, retour à l'automatique. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { test } from "node:test";
import { session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", skip = noPage || (existsSync(dir) ? false : "extraits des disques absents");
test("FEAT-082 A2 : renommer, déplacer, séparer, regrouper, garder, revenir ; CD", { skip, timeout: 120_000 }, async () => {
  const disc = (name: string): Fake => ({ name: `${name}.iso`, path: `${dir}/SPIN_CITY_SEASON_1_DISC_1.iso` }), cd = (n: string): Fake => ({ name: "album.json", folder: `ROOT/CD/${n}`, body: JSON.stringify({ id: n, artist: "Essai", title: n, tracks: [{ number: 1, title: "Un", durationMs: 1000, file: "x.flac" }] }) });
  const s = await session({ mbit: 100, first: null, library: [...[1, 2, 3].map((n) => disc(`SPIN_CITY_SEASON_1_DISC_${n}`)), disc("MACHIN_VOL_1"), disc("MACHIN_VOL_2"), cd("Album (Disque 1)"), cd("Album (Disque 2)"), cd("Seul")] }), { page } = s;
  const cards = () => page.locator("#iso-list .card").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label"))) as Promise<string[]>, press = (name: string) => page.getByRole("button", { name, exact: true }).click();
  await s.until("CD", async () => (await cards()).length === 5);
  const first = await cards(); assert.deepEqual(first, ["Machin, Vol. 1, DVD", "Machin, Vol. 2, DVD", "Coffret Spin City, Saison 1, 3 disques", "CD Album, Essai · 2 disques", "CD Seul, Essai"]);
  await press("Rangées"); await press("Machin"); await press("Renommer ou ranger"); if (process.env.SHOT) { await page.setViewportSize({ width: 390, height: 844 }); await page.screenshot({ path: process.env.SHOT.replace(".png", "-082-serie.png") }); }
  await page.fill('[aria-label="Nom de la série"]', "Bidule"); await page.getByRole("button", { name: /^Disque 1, 2, 3 : Disque 1 · Disque 2$/ }).click(); await press("Enregistrer"); assert.deepEqual(await cards(), ["Bidule, Disque 1, DVD", "Bidule, Disque 2, DVD"]);
  await page.click('[aria-label="Bidule, Disque 2, DVD"]'); await page.waitForSelector("#episodes .go"); await press("Ranger ce disque"); if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-082-disque.png"), fullPage: true });
  await press("Regrouper avec « Disque 1 »"); await page.fill('[aria-label="Numéro de Disque 2"]', "1"); await press("Regrouper"); assert.match(await page.textContent("#arrange .problem"), /déjà pris/); await page.fill('[aria-label="Numéro de Disque 2"]', "2"); await press("Regrouper"); assert.deepEqual(await cards(), ["Coffret Bidule, Bidule, 2 disques"]);
  await page.click("#iso-list .card"); await press("Séparer les disques"); await page.locator("#arrange button.primary").click(); assert.equal((await cards()).filter((c) => /^Bidule/.test(c)).length, 2);
  // un disque vers une autre série, puis une nouvelle ; les choix survivent au rechargement
  await page.click('#iso-list [aria-label="Coffret Spin City, Saison 1, 3 disques"]').catch(async () => { await press("Toutes"); await page.click('[aria-label="Coffret Spin City, Saison 1, 3 disques"]'); });
  await page.click('[aria-label*="disque 3"]'); await page.waitForSelector("#episodes .go"); await press("Ranger ce disque"); await page.fill('[aria-label="Nom de la nouvelle série"]', "À part"); await press("Créer et déplacer");
  await page.reload(); await s.until("accueil", async () => (await cards()).length >= 6); const after = await cards(); assert.ok(after.includes("Coffret Spin City, Saison 1, 2 disques") && after.some((c) => /^À part, /.test(c)) && after.includes("Bidule, Disque 1, DVD"), after.join(" | "));
  // CD
  await page.click('[aria-label^="CD Album"]'); await press("Séparer les disques"); await page.locator("#arrange button.primary").click(); assert.equal((await cards()).filter((c) => /^CD /.test(c)).length, 3);
  await page.click('[aria-label^="CD Seul"]'); await press("Ranger ce CD"); await press("Regrouper avec « Essai - Album (Disque 1) »"); await press("Regrouper"); assert.ok((await cards()).some((c) => /^CD .*2 disques/.test(c)));
  await press("Bidule"); await press("Renommer ou ranger"); await press("Revenir au rangement automatique"); assert.ok((await cards()).includes("Machin, Vol. 1, DVD"));
  assert.deepEqual(s.errors, []); await s.close();
});
