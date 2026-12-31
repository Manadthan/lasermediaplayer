/** FEAT-076 A2 à A4 — l'accueil en images de la page construite, dans Chromium : rangées, coffret, jaquettes, recherche, images en grand, réserve. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync } from "node:fs";
import { test } from "node:test";
import { session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", skip = noPage || (existsSync(dir) ? false : "extraits des disques absents");
const image = (color: string, size: string, type = "mjpeg") => execFileSync("ffmpeg", ["-v", "error", "-f", "lavfi", "-i", `color=${color}:s=${size}`, "-frames:v", "1", "-f", "image2pipe", "-c:v", type, "pipe:1"]) as Buffer;

test("FEAT-076 A2, A3, A4 : accueil par série, coffret, jaquettes, recherche, image en grand, réserve", { skip, timeout: 120_000 }, async () => {
  const red = image("red", "1000x1400"), blue = image("blue", "700x1000"), disk = image("green", "800x800", "png"), seen: string[] = [];
  const disc = (name: string, from = name, folder?: string): Fake => ({ name: `${name}.iso`, path: `${dir}/${from}.iso`, folder }), other = "DBGT_02";
  const library: Fake[] = [...[1, 2, 3, 4].map((n) => disc(`SPIN_CITY_SEASON_1_DISC_${n}`)), disc("SPIN_CITY_SEASON_2_DISC_1", other), disc("DRAGONBALL_Z_18", other), disc("DRAGONBALL_Z_21", other), disc("DSSD10374"), disc("DSSD10373"), disc("UN_FILM", other), disc("BONUS", other, "Vacances 1999"),
    { name: "SPIN_CITY_SEASON_1_DISC_1.JPG", body: red, md5: "a".repeat(32) }, { name: "SPIN_CITY_SEASON_1_DISC_1-back.jpg", body: blue, md5: "b".repeat(32) }, { name: "SPIN_CITY_SEASON_1_DISC_1-disc.png", body: disk, md5: "c".repeat(32) }, { name: "DRAGONBALL_Z_18.jpg", body: Buffer.from("pas une image"), md5: "d".repeat(32) },
    { name: "DSSD10373.jpg", body: image("orange", "600x590"), md5: "e".repeat(32) }, { name: "PHOTO_PRIVEE.jpg", body: red, folder: "AILLEURS" }, { name: "IMG_0001.jpg", body: red }];
  const s = await session({ mbit: 100, library, first: null, seen }), { page } = s, names = () => page.locator("#iso-list .card").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label"))) as Promise<string[]>;
  const shown = (at: string) => page.evaluate((q: string) => { const i = document.querySelector<HTMLImageElement>(q); return i?.complete && i.naturalWidth ? [i.naturalWidth, i.naturalHeight] : null; }, `${at} img`) as Promise<number[] | null>;
  await page.waitForSelector("#iso-list .card"); await page.click("#views >> text=Rangées");              // vue gardée ensuite (FEAT-110)
  assert.deepEqual(await page.locator("#iso-list h2").allTextContents(), ["Dragon Ball, les films", "Dragon Ball Z", "Spin City", "Vacances 1999", "Autres DVD"]);
  assert.deepEqual(await names(), ["Coffret Dragon Ball, les films, Dragon Ball, les films, 2 disques", "Dragon Ball Z, Vol. 18, ép. 103-108", "Dragon Ball Z, Vol. 21, ép. 121-126", "Coffret Spin City, Saison 1, 4 disques", "Spin City, Saison 2, disque 1, DVD", "Vacances 1999, Bonus, DVD", "Autres DVD, Un Film, DVD"]);
  const pile = '[aria-label^="Coffret Spin City"]'; await page.locator(pile).scrollIntoViewIfNeeded(); await s.until("jaquette", async () => (await shown(pile)) !== null); assert.deepEqual(await shown(pile), [343, 480]);
  // la pile suit l'image : carrée pour une boîte carrée, verticale sinon
  const shape = (at: string) => page.locator(`${at} .cover.pile`).evaluate((e: HTMLElement) => e.offsetHeight / e.offsetWidth) as Promise<number>, films = '[aria-label^="Coffret Dragon Ball, les films"]';
  await page.locator(films).scrollIntoViewIfNeeded(); await s.until("jaquette carrée", async () => (await shown(films)) !== null); assert.ok(Math.abs((await shape(films)) - 1) < 0.02); assert.ok(Math.abs((await shape(pile)) - 1.4) < 0.02);
  await s.until("jaquette prêtée", async () => (await shown('[aria-label*="Saison 2"]')) !== null);
  await page.evaluate(() => scrollTo(0, 0));
  assert.equal(await page.textContent('[aria-label*="Vol. 18"] .name'), "Vol. 18"); assert.equal(await shown('[aria-label*="Vol. 18"]'), null);                       // image illisible : le nom reste
  if (process.env.SHOT) { await page.setViewportSize({ width: 390, height: 844 }); await page.waitForTimeout(300); await page.screenshot({ path: process.env.SHOT.replace(".png", "-076-accueil.png") }); }
  // coffret : ses disques, leur pastille ; un disque, ses images, une image en grand ; retours
  await page.click(pile); assert.equal(await page.textContent("#iso-list h2"), "Spin City · Saison 1"); assert.deepEqual(await page.locator(".badge").allTextContents(), ["1", "2", "3", "4"]); await s.until("jaquette commune", async () => (await shown('[aria-label*="disque 3"]')) !== null);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-076-coffret.png") });
  await page.click('[aria-label*="disque 1"]'); await page.waitForSelector("#episodes .go"); assert.deepEqual(await page.locator("#disc-images button").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label"))), ["Jaquette en grand", "Dos de la boîte en grand", "Image du disque en grand"]);
  await s.until("trois images", async () => (await page.locator("#disc-images img[src]").count()) === 3); if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-076-disque.png") });
  await page.click('[aria-label^="Dos"]'); await s.until("en grand", async () => (await shown("#viewer")) !== null); assert.deepEqual(await shown("#viewer"), [700, 1000]);
  const width = () => page.evaluate(() => document.querySelector("#viewer img")!.getBoundingClientRect().width) as Promise<number>, fit = await width(); await page.click("#viewer"); assert.ok((await width()) > 2 * fit); await page.click("#viewer-close"); assert.ok(await page.isHidden("#viewer"));
  await page.click("#back"); assert.equal(await page.textContent("#iso-list h2"), "Spin City · Saison 1"); await page.click(".up"); assert.equal((await names()).length, 7);
  // une série en grille, puis la recherche
  await page.click('button:has-text("Dragon Ball, les films") >> nth=0'); assert.deepEqual(await names(), ["Coffret Dragon Ball, les films, Dragon Ball, les films, 2 disques"]); await page.click("#iso-list .card"); assert.equal(await page.textContent(".up"), "‹ Dragon Ball, les films"); await page.click(".up"); await page.click("#chips button >> nth=0");
  await page.fill("#filter", "105"); assert.deepEqual(await names(), []); assert.deepEqual(await page.locator("#iso-list .line .label").allTextContents(), ["Épisode 105"]); await page.fill("#filter", "spin 3"); assert.deepEqual(await names(), ["Coffret Spin City, Saison 1, 4 disques"]); assert.equal(await page.textContent(".badge"), "4"); await page.fill("#filter", "zzz"); assert.match(await page.textContent("#iso-list"), /Rien ne correspond/); await page.fill("#filter", "");
  // la série lue en dernier vient en premier ; images et liste déjà là à la réouverture
  await page.click(pile); await page.click('[aria-label*="disque 1"]'); await s.start(/^Épisode 1 /); await s.heard("lecture"); await s.tap("quit");
  const before = seen.filter((n) => /\.(jpe?g|png)$/i.test(n)); assert.deepEqual([...new Set(before)].sort(), ["DRAGONBALL_Z_18.jpg", "DSSD10373.jpg", "SPIN_CITY_SEASON_1_DISC_1-back.jpg", "SPIN_CITY_SEASON_1_DISC_1-disc.png", "SPIN_CITY_SEASON_1_DISC_1.JPG"]);
  await page.reload(); assert.equal(await page.textContent("#iso-list h2"), "Spin City"); await page.locator(pile).scrollIntoViewIfNeeded(); await s.until("jaquette gardée", async () => (await shown(pile)) !== null); await page.waitForTimeout(1_000);
  assert.equal(seen.filter((n) => n === "SPIN_CITY_SEASON_1_DISC_1.JPG").length, before.filter((n) => n === "SPIN_CITY_SEASON_1_DISC_1.JPG").length, "jaquette relue");
  const j = await s.journal(); assert.ok(!/PHOTO|IMG_|Vacances|\.jpg/i.test(j), j); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-076 S8 : une seule série en grille ; images refusées par Google : l'accueil reste", { skip, timeout: 60_000 }, async () => {
  const s = await session({ mbit: 100, first: null, library: [{ name: "SPIN_CITY_SEASON_1_DISC_1.iso", path: `${dir}/SPIN_CITY_SEASON_1_DISC_1.iso` }, { name: "SPIN_CITY_SEASON_1_DISC_1.jpg", body: Buffer.alloc(10), size: 6e6 }] }), { page } = s;
  await page.click("#views >> text=Rangées"); await page.waitForSelector("#iso-list .grid .card"); assert.ok(await page.isHidden("#chips")); assert.equal(await page.locator("#iso-list .row").count(), 0); assert.equal(await page.locator("#iso-list img").count(), 0);
  assert.deepEqual(s.errors, []); await s.close();
});
