/** FEAT-084 A3 — choisir les dossiers des DVD et des CD dans la page construite, dans Chromium : seuls ces dossiers sont lus. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { test } from "node:test";
import { session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", skip = noPage || (existsSync(dir) ? false : "extraits des disques absents");

test("FEAT-084 A3 : dossiers demandés une fois, proposés ou cherchés ; rien d'autre n'est lu ; changer, annuler", { skip, timeout: 120_000 }, async () => {
  const disc = (name: string, folder?: string): Fake => ({ name: `${name}.iso`, path: `${dir}/SPIN_CITY_SEASON_1_DISC_1.iso`, folder }), asked: string[] = [];
  const cd = (n: string, folder: string): Fake => ({ name: "album.json", folder, body: JSON.stringify({ id: n, artist: "Essai", title: n, tracks: [{ number: 1, title: "Un", durationMs: 1000, file: "1.flac" }] }) });
  const library: Fake[] = [disc("SPIN_CITY_SEASON_1_DISC_3"), disc("SPIN_CITY_SEASON_1_DISC_1", "ROOT/ISO/Ma mairie"), disc("SPIN_CITY_SEASON_1_DISC_2", "ROOT/ISO/Ma mairie"), disc("JEU", "AILLEURS/Jeux"), cd("Concert", "ROOT/CD/Essai - Concert"), cd("Autre", "AILLEURS/Musique/Autre")];
  const s = await session({ mbit: 100, library, first: null, roots: false, asked }), { page } = s, names = () => page.locator("#iso-list .card").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label"))) as Promise<string[]>;
  const press = (text: string) => page.click(`#folders button:text-is("${text}")`), shot = (n: string) => process.env.SHOT && page.screenshot({ path: process.env.SHOT.replace(".png", `-084-${n}.png`) });
  // premier passage : rien n'est lu avant le choix ; les dossiers « DVD » et « CD » sont proposés
  await page.waitForSelector('#folders button:text-is("Prendre « Mon Drive › DVD »")'); await page.setViewportSize({ width: 390, height: 844 }); await shot("choix");
  assert.ok(await page.isHidden("#isos")); assert.ok(await page.isDisabled('#folders button:text-is("Terminé")')); assert.ok(!asked.some((q) => q.includes("in parents")), asked.join());
  await press("Prendre « Mon Drive › DVD »"); await press("Prendre « DVD › CD »"); await press("Terminé");
  await s.until("accueil", async () => (await names()).length === 2);
  assert.deepEqual(await names(), ["Coffret Ma mairie, Saison 1, 3 disques", "CD Concert, Essai"]); assert.ok(await page.isHidden("#folders")); assert.ok(await page.isHidden("#notice"));
  assert.ok(!asked.some((q) => /AILLEURS|'root'/.test(q)), "lu hors des dossiers choisis");
  // gardé : à la réouverture, la page ne demande plus rien
  await page.reload(); await page.waitForSelector("#iso-list .card"); assert.ok(await page.isHidden("#folders")); assert.equal((await names()).length, 2);
  // chercher un autre dossier, revenir, annuler, puis le prendre ; plus de CD
  await page.click("#choose-folders"); await press("Changer le dossier des DVD"); await page.waitForSelector('#folders button:text-is("AILLEURS ›")'); assert.equal(await page.locator('#folders button:has-text("Prendre")').count(), 0, "tout Mon Drive proposé"); await shot("dossiers");
  await press("AILLEURS ›"); await press("Jeux ›"); await page.waitForSelector("text=Aucun sous-dossier."); await press("‹ AILLEURS"); await page.waitForSelector('#folders button:text-is("Musique ›")'); await press("Annuler"); await press("Annuler"); assert.equal((await names()).length, 2);
  await page.click("#choose-folders"); await press("Changer le dossier des DVD"); await press("AILLEURS ›"); await press("Jeux ›"); await press("Prendre « Jeux »"); assert.ok(await page.isVisible("text=AILLEURS › Jeux")); await press("Ne plus montrer de CD"); await press("Terminé");
  await s.until("autre dossier", async () => (await names()).join() === "Autres DVD, Jeu, DVD");
  const j = await s.journal(); assert.ok(!/AILLEURS|Jeux|mairie|ERREUR/i.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});
