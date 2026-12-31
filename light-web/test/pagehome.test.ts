/** FEAT-110 A4, A5 — les vues Rangées, Grille et Liste de la page construite, dans Chromium : place prise, filtres, tris, recherche, retours, choix gardés. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { test } from "node:test";
import { iso, session, skip, type Fake } from "./harness.ts";

const picture = (color: string, size: string) => execFileSync("ffmpeg", ["-v", "error", "-f", "lavfi", "-i", `color=${color}:s=${size}`, "-frames:v", "1", "-f", "image2pipe", "-c:v", "mjpeg", "pipe:1"]) as Buffer;
const FRIENDS = "2c924bb01acd3ca3c9108369aefa9a31";                 // table publique de `disc-titles.json`
/** 33 cases inventées, de la forme de la vraie collection : 18 coffrets et 3 disques seuls (98 disques), 12 cases de CD (15 disques). */
function library(): Fake[] {
  const front = picture("teal", "500x700"), square = picture("orange", "500x500"), out: Fake[] = [];
  const box = (series: string, name: string, discs: number, more: Partial<Fake> = {}) => {
    for (let n = 1; n <= discs; n++) out.push({ name: `${series.replace(/\W+/g, "_").toUpperCase()}_${name.replace(/\W+/g, "_").toUpperCase()}_D${n}.iso`, size: 5e9, folder: `ISO/${series}/${name}`, created: "2026-01-05T00:00:00Z", ...(n === 1 ? more : {}) });
    out.push({ name: out.at(-discs)!.name.replace(".iso", ".jpg"), body: front, md5: `m${out.length}`.padEnd(32, "0"), folder: `ISO/${series}/${name}` });
  };
  for (const [k, n] of [6, 5, 6, 8, 12].entries()) box("Voyageurs du Nord", `Voyageurs du Nord: Grand Coffret ${["One", "Two", "Three", "Four", "Five"][k]}`, n);
  for (const k of [1, 2, 3, 4]) box("Mairie City TV Series", `Mairie City: Season ${k}`, 4, k === 1 ? { discId: FRIENDS } : {});
  for (const k of [1, 2, 3]) box("Les Chevaliers du Cygne", `Cygne Box Part. ${k} [Édition Collector]`, 4);
  for (const k of [1, 2]) box("Amis pour la vie Television", `Amis pour la vie : Season ${k}`, 4, k === 2 ? { created: "2026-06-01T00:00:00Z" } : {});
  box("Akira", "Akira [Édition Collector]", 2); box("Cow-boys", "Cow-boys - Collection intégrale [Edition Deluxe]", 6); box("Kai", "Partie 1 (Vidéo)", 9); box("Films", "Films rares", 5);
  out.push({ name: "DBZ_VOL_18.iso", path: iso, folder: "ISO/Volumes seuls" }, ...[21, 42].map((n) => ({ name: `DBZ_VOL_${n}.iso`, size: 5e9, folder: "ISO/Volumes seuls" })));
  for (let k = 1; k <= 11; k++) for (const n of k > 2 ? [0] : [1, 2]) {
    const title = `Album numéro ${k} aux longues mélodies`, folder = `ROOT/CD/Artiste ${k} - ${title}${n ? ` (Disque ${n})` : ""}`;
    out.push({ name: "album.json", folder, created: k === 7 ? "2026-07-01T00:00:00Z" : undefined, body: JSON.stringify({ id: `cd${k}-${n}`, artist: `Artiste ${k}`, title, ...(n ? { discNumber: n } : {}), tracks: [{ number: 1, title: "Un", durationMs: 1000, file: "x.flac" }] }) }, { name: "x.flac", folder, body: "x" }, { name: "front.jpg", folder, body: square, md5: `c${k}`.padEnd(32, "0") });
  }
  for (const n of [1, 2]) out.push({ name: "album.json", folder: `ROOT/CD/Zoé - Zelda (Disque ${n})`, body: JSON.stringify({ id: `z${n}`, artist: "Zoé", title: "Zelda", discNumber: n, tracks: [{ number: 1, title: "Un", durationMs: 1000, file: "x.flac" }] }) });
  return out;
}
const opened = async () => {
  const asked: string[] = [], s = await session({ mbit: 200, touch: true, library: library(), first: null, asked }), { page } = s;
  await s.page.waitForSelector("#iso-list .card"); await s.until("CD", async () => (await page.locator("#iso-list .card").count()) === 33, 6_000);
  const said = () => page.locator("#iso-list :is(.card, .line)").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label"))) as Promise<string[]>;
  const labels = () => page.locator("#iso-list :is(.card, .line) .label").allTextContents() as Promise<string[]>, chips = () => page.locator("#filters button").allTextContents() as Promise<string[]>;
  const view = (name: string) => page.click(`#views >> text=${name}`), press = (name: RegExp) => page.locator("#filters button").filter({ hasText: name }).click();
  return { ...s, asked, said, labels, chips, view, press, top: () => page.evaluate(() => scrollY) as Promise<number> };
};

test("FEAT-110 A4, A5 : trois vues, colonnes et hauteur sur iPhone et iPad, sans rien redemander à Drive", { skip, timeout: 60_000 }, async () => {
  const s = await opened(), { page } = s; s.asked.length = 0;
  assert.deepEqual(await page.locator("#iso-list h2").allTextContents(), ["DVD", "CD audio"]); assert.deepEqual(await page.locator("#iso-list .count").allTextContents(), ["21 cases, 98 disques", "12 cases, 15 disques"]);
  assert.equal(await page.locator('#views [aria-pressed="true"]').textContent(), "Grille"); const order = await s.said();
  const measure = () => page.evaluate(() => {
    const l = document.querySelector<HTMLElement>("#iso-list")!, t = document.querySelector(".tiles"), small = [...document.querySelectorAll<HTMLElement>("#isos button, #isos input")].filter((b) => b.offsetParent && b.offsetHeight < 44).length;
    return { height: l.offsetHeight / innerHeight, columns: t ? getComputedStyle(t).gridTemplateColumns.split(" ").length : 0, wide: document.documentElement.scrollWidth - innerWidth, small, font: parseFloat(getComputedStyle(document.querySelector("#filter")!).fontSize) };
  }) as Promise<{ height: number; columns: number; wide: number; small: number; font: number }>;
  for (const [name, width, height, columns, most] of [["iphone", 390, 844, 3, 3.1], ["ipad", 1080, 810, 9, 1.6], ["ipad-portrait", 810, 1080, 6, 1.6]] as const) {
    await page.setViewportSize({ width, height });
    for (const v of ["Rangées", "Liste", "Grille"]) {
      await s.view(v); const m = await measure(); assert.ok(m.wide <= 0 && m.small === 0 && m.font >= 16, `${name} ${v} : ${JSON.stringify(m)}`); console.log(`${name}, ${v} : ${m.height.toFixed(1)} écrans`);
      if (v === "Liste") assert.deepEqual(await s.said(), order, "mêmes cases, même ordre");
      if (v === "Rangées") { assert.ok(await page.isHidden("#filters")); assert.ok(await page.isVisible("#chips")); } else assert.ok(await page.isHidden("#chips"));
      if (v === "Grille") { assert.equal(m.columns, columns); assert.ok(m.height <= most, `${name} : ${m.height} écrans`); }
      if (process.env.SHOT) { await page.waitForTimeout(500); await page.screenshot({ path: process.env.SHOT.replace(".png", `-110-${name}-${v.toLowerCase().replace("é", "e")}.png`) }); }
    }
  }
  assert.equal(await page.locator(".tiles .pile").count(), 21); assert.equal(await page.locator(".tiles .badge").count(), 0, "nombre de disques sur la jaquette");
  // sans jaquette, la case dit lequel c'est
  assert.deepEqual(await page.locator('.tiles [aria-label*="Vol. "] .name').allTextContents(), ["Vol. 18", "Vol. 21", "Vol. 42"]);
  // trois lignes au plus, sans rendre deux coffrets identiques
  await page.setViewportSize({ width: 390, height: 844 }); const cut = await page.locator(".tiles .label").evaluateAll((all: HTMLElement[]) => all.filter((e) => /Grand Coffret/.test(e.textContent!) && e.scrollHeight > e.clientHeight + 1).length); assert.equal(cut, 0);
  assert.deepEqual(s.asked, []); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-110 A4 : filtres, tris, recherche, retours à la même hauteur, choix gardés", { skip, timeout: 90_000 }, async () => {
  const s = await opened(), { page } = s; await page.setViewportSize({ width: 390, height: 844 });
  assert.deepEqual(await s.chips(), ["Tout (33)", "DVD (21)", "CD (12)", "En cours (0)", "Non vus (21)", "Tri : Nom"]);
  // S5 : un type et un état se combinent ; retoucher l'état l'enlève ; la ligne de puces reste où elle est
  await s.press(/^Non vus/); const at = await page.evaluate(() => document.getElementById("filters")!.scrollLeft); assert.ok(at > 0); assert.equal((await s.said()).length, 21); await s.press(/^CD/); assert.deepEqual(await s.said(), []); assert.match(await page.textContent("#iso-list"), /Rien ne correspond à cette recherche ou à ce filtre/);
  assert.deepEqual((await s.chips()).slice(0, 5), ["Tout (21)", "DVD (21)", "CD (0)", "En cours (0)", "Non vus (0)"]); await s.press(/^Non vus/); assert.equal((await s.said()).length, 12); await s.press(/^Non vus/); await page.click("text=Tout afficher"); assert.equal((await s.said()).length, 33);
  // S6
  await s.press(/^Tri/); await s.press(/^Tri/); assert.equal((await s.chips()).at(-1), "Tri : Ajout récent"); const recent = await s.labels(); assert.equal(recent[0], "Amis pour la vie : Season 2"); assert.equal(recent[21], "Album numéro 7 aux longues mélodies");
  // S7 : le champ garde le doigt pendant la frappe ; nombre entier ; épisode d'un disque jamais ouvert (identifiant de Drive)
  await page.click("#filter"); await page.evaluate(() => { (globalThis as any).field = document.activeElement; }); await page.keyboard.type("pilot", { delay: 20 }); assert.ok(await page.evaluate(() => (globalThis as any).field === document.activeElement && document.activeElement!.id === "filter"));
  assert.deepEqual(await s.said(), ["Épisode 1 — The Pilot, Mairie City TV Series, Mairie City: Season 1 · Disque 1"]); assert.deepEqual(await page.locator("#iso-list h2").allTextContents(), ["Épisodes et films"]); assert.ok(await page.locator(".episodes .detail").evaluate((e: HTMLElement) => e.scrollWidth <= e.clientWidth), "n° du disque coupé"); if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-110-recherche.png") });
  await page.keyboard.press("Enter"); assert.notEqual(await page.evaluate(() => document.activeElement!.id), "filter");
  await page.fill("#filter", "zelda"); assert.deepEqual(await s.said(), ["CD Zelda, Zoé · 2 disques"]); await page.fill("#filter", "2"); assert.ok(!(await s.labels()).includes("Vol. 42") && !(await s.said()).some((x) => /Vol\. (21|42)/.test(x)));
  for (const v of ["Rangées", "Liste", "Grille"]) { await s.view(v); await page.fill("#filter", "ZÉLDA"); assert.equal((await s.said()).length, 1, v); await page.fill("#filter", ""); }
  // S4 : un épisode ouvre son disque ; retour à la recherche, puis au filtre, à la même hauteur
  await page.fill("#filter", "105"); await page.click(".episodes .line"); await page.waitForSelector("#episodes .go"); assert.match(await page.textContent("#disc-name"), /18/); await page.click("#back"); assert.equal(await page.inputValue("#filter"), "105"); assert.equal((await s.said()).length, 1); await page.fill("#filter", "");
  const back = async (what: string, label: string, close: string) => {
    const b = page.locator(`#iso-list [aria-label*="${label}"]`); await b.scrollIntoViewIfNeeded(); await page.waitForTimeout(100); const y = await s.top(); assert.ok(y > 0, `${what} : pas défilé`); await b.click(); await page.waitForSelector(close, { state: "visible" }); await page.click(close);
    await s.until(`${what} : même hauteur`, async () => Math.abs((await s.top()) - y) <= 2, 3_000);
  };
  for (const v of ["Grille", "Liste"]) { await s.view(v); await s.press(/^DVD/); await back(`coffret, ${v}`, "Coffret Voyageurs du Nord, Voyageurs du Nord: Grand Coffret Two", ".up"); assert.equal((await s.said()).length, 21); await s.press(/^Tout/); await back(`CD, ${v}`, "CD Album numéro 9", "#cd-back"); }
  await page.fill("#filter", "season"); const before = await s.said(); await page.click('#iso-list [aria-label*="Season 3"]'); assert.equal(await page.inputValue("#filter"), ""); assert.ok(await page.isHidden("#views")); await page.click(".up"); assert.equal(await page.inputValue("#filter"), "season"); assert.deepEqual(await s.said(), before);
  // chercher depuis un coffret : toute la bibliothèque
  await page.click('#iso-list [aria-label*="Season 3"]'); await page.fill("#filter", "akira"); assert.equal((await s.said()).length, 1); await page.fill("#filter", ""); assert.equal((await s.said()).length, 33);
  // un rangement fait depuis la grille y ramène, et le retour garde la hauteur
  await page.click('#iso-list [aria-label="Coffret Akira, Akira [Édition Collector], 2 disques"]'); await page.click("text=Séparer les disques"); await page.locator("#arrange button.primary").click(); assert.equal((await s.said()).length, 34); await back("après un rangement", "CD Album numéro 9", "#cd-back"); await back("coffret après un rangement", "Grand Coffret Two", ".up"); assert.equal((await s.said()).length, 34);
  // S1, S6 : vue et tri gardés ; valeur inconnue ; mémoire pleine
  await page.reload(); await page.waitForSelector("#iso-list .line"); assert.equal((await s.chips()).at(-1), "Tri : Ajout récent");
  await page.evaluate(() => { localStorage.setItem("lmp.view", '"mosaic"'); localStorage.setItem("lmp.sort", "{"); }); await page.reload(); await page.waitForSelector("#iso-list .tiles"); assert.equal((await s.chips()).at(-1), "Tri : Nom");
  await page.evaluate(() => { const set = Storage.prototype.setItem; Storage.prototype.setItem = function (k: string, v: string) { if (/view|sort/.test(k)) throw new DOMException("plein", "QuotaExceededError"); set.call(this, k, v); }; }); await s.view("Liste"); assert.equal((await s.said()).length, 34);
  const j = await s.journal(); assert.match(j, /view non gardé/); assert.ok(!/zelda|pilot|akira|season|Mairie|Album/i.test(j), "ni titre ni texte cherché au journal"); assert.deepEqual(s.errors, []); await s.close();
});
