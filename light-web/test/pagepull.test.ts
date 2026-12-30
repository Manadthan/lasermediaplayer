/** FEAT-090 — tirer l'accueil vers le bas dans la page construite : vrais touchers de Chromium, faux Drive. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { test } from "node:test";
import { session, skip as noPage, type Fake } from "./harness.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", skip = noPage || (existsSync(dir) ? false : "extraits des disques absents");
const disc = (n: number): Fake => ({ name: `SPIN_CITY_SEASON_1_DISC_${n}.iso`, path: `${dir}/SPIN_CITY_SEASON_1_DISC_1.iso` });

async function opened(more: Partial<Parameters<typeof session>[0]> = {}) {
  const library = [1, 2].map(disc), asked: string[] = [], net = { mbit: 100, library, first: null, touch: true, asked, ...more }, s = await session(net), { page } = s;
  await page.setViewportSize({ width: 390, height: 500 });
  await page.waitForSelector("#iso-list .card");
  const cdp = await page.context().newCDPSession(page), touch = (type: string, ...p: [number, number][]) => cdp.send("Input.dispatchTouchEvent", { type, touchPoints: p.map(([x, y], id) => ({ x, y, id })) });
  /** Glisse de [a] à [b] en dix pas ; [held] : ce qu'on regarde avant de relâcher. */
  const drag = async (a: [number, number], b: [number, number], held?: () => Promise<void>) => {
    await touch("touchStart", a);
    for (let i = 1; i <= 10; i++) await touch("touchMove", [a[0] + ((b[0] - a[0]) * i) / 10, a[1] + ((b[1] - a[1]) * i) / 10]);
    await held?.(); await touch("touchEnd");
  };
  /** Lectures de la liste demandées par le geste. */
  const pulls = async () => (await s.journal()).split("accueil tiré vers le bas").length - 1;
  const label = () => page.evaluate(() => { const e = document.getElementById("pull")!; return e.classList.contains("shown") ? e.textContent : ""; }) as Promise<string>;
  const cards = () => page.locator("#iso-list .card").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label")).join()) as Promise<string>;
  await s.until("première liste finie", async () => /CD audio|ISO dans/.test(await s.journal())); await page.waitForTimeout(300);
  return { ...s, net, library, asked, drag, touch, pulls, label, cards };
}

test("FEAT-090 A1 : tirer puis relâcher relit Drive ; un disque ajouté apparaît, un disque retiré disparaît, sans recharger la page", { skip, timeout: 60_000 }, async () => {
  const s = await opened(), { page } = s; await page.evaluate(() => { (globalThis as Record<string, unknown>).same = true; });
  assert.match(await s.cards(), /2 disques/); s.library.push(disc(3)); s.asked.length = 0;
  await s.drag([200, 60], [205, 260], async () => { assert.equal(await s.label(), "Relâche pour actualiser"); if (process.env.SHOT) { await page.waitForTimeout(50); await page.screenshot({ path: process.env.SHOT }); } });
  assert.equal(await s.label(), "Actualisation…");
  await s.until("disque ajouté", async () => /3 disques/.test(await s.cards())); assert.ok(s.asked.length > 0);
  await s.until("étiquette partie", async () => (await s.label()) === "");
  s.library.splice(1, 2); await s.drag([200, 60], [200, 260]); await s.until("disques retirés", async () => !/disques/.test(await s.cards()));
  assert.equal(await s.pulls(), 2); assert.equal(await page.evaluate(() => (globalThis as Record<string, unknown>).same), true, "page rechargée");
  assert.ok(await page.isHidden("#notice")); assert.ok(await page.isVisible("#isos")); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-090 A2 : rien pour un geste court, de côté, vers le haut, à deux doigts, plus bas dans la page ou dans un disque", { skip, timeout: 60_000 }, async () => {
  const s = await opened(), { page } = s; s.asked.length = 0;
  await s.drag([200, 60], [200, 140], async () => assert.equal(await s.label(), "Tire pour actualiser")); assert.equal(await s.label(), "");
  await s.drag([200, 60], [200, 260], async () => { await s.touch("touchMove", [200, 100]); }); assert.equal(await s.label(), "");       // remonté avant de relâcher
  await s.drag([60, 200], [300, 260]); await s.drag([300, 200], [60, 260]);
  await s.touch("touchStart", [150, 60], [250, 60]); await s.touch("touchMove", [150, 260], [250, 260]); await s.touch("touchEnd");
  await page.evaluate(() => { document.getElementById("iso-list")!.style.paddingBottom = "1500px"; });
  await s.drag([200, 400], [200, 200]); await s.until("page défilée", async () => (await page.evaluate(() => scrollY)) > 50);
  await page.evaluate(() => scrollTo(0, 400)); await s.drag([200, 60], [200, 260]); await page.evaluate(() => scrollTo(0, 0));
  assert.equal(await s.pulls(), 0); assert.deepEqual(s.asked, []);
  await page.locator("#iso-list .card").first().click(); await page.locator("#iso-list .card").first().click(); await page.waitForSelector("#episodes li"); s.asked.length = 0;
  await s.drag([200, 60], [200, 260]); assert.equal(await s.pulls(), 0); assert.equal(await s.label(), ""); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-090 A3 : sans réseau ou accès expiré, l'accueil le dit et garde ses disques", { skip, timeout: 90_000 }, async () => {
  const s = await opened(), { page } = s, before = await s.cards();
  s.net.down = true; await s.drag([200, 60], [200, 260]);
  await s.until("panne dite", async () => /Réseau/.test((await page.textContent("#notice")) ?? ""), 60_000); await s.until("étiquette partie", async () => (await s.label()) === ""); assert.equal(await s.cards(), before);
  s.net.down = false; await s.drag([200, 60], [200, 260]); await s.until("remis", async () => page.isHidden("#notice"));
  s.net.expired = true; await s.until("prêt", async () => (await s.label()) === ""); await s.drag([200, 60], [200, 260]);
  await s.until("connexion demandée", async () => page.isVisible("#connect")); assert.match((await page.textContent("#notice"))!, /Reconnecte-toi/);
  await s.until("étiquette partie", async () => (await s.label()) === ""); assert.deepEqual(s.errors, []); await s.close();
});

test("FEAT-104 A3 : deux dossiers de CD renommés sur Drive, l'accueil tiré : une case de deux disques", { skip, timeout: 60_000 }, async () => {
  const cd = (n: number, title: string): Fake => ({ name: "album.json", folder: `ROOT/CD/Divers - ${title.replace(/[/:]/g, "_")} (Disque ${n})`, body: JSON.stringify({ format: 1, id: `jeu${n}`, artist: "Divers", title, discNumber: n, discCount: 2, discTitle: ["RED", "BLUE"][n - 1], tracks: [{ number: 1, title: "Un", durationMs: 1000, file: "01 - Un.flac" }] }) });
  const two = [cd(1, "Le jeu: musiques choisies"), cd(2, "Le jeu / la suite: sélection")], s = await opened({ library: [disc(1), ...two] }), { page } = s;
  const albums = () => page.locator("button.card[aria-label^='CD ']").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label")));
  await page.evaluate(() => { (globalThis as Record<string, unknown>).same = true; });
  await s.until("deux cases", async () => (await albums()).length === 2); assert.deepEqual(await albums(), ["CD Le jeu / la suite: sélection, Divers", "CD Le jeu: musiques choisies, Divers"]);
  two.forEach((f, i) => { f.folder = `ROOT/CD/Divers - Le jeu 3DS_Wii U (Disque ${i + 1})`; });
  await s.drag([200, 60], [200, 260]); await s.until("une case", async () => (await albums()).length === 1);
  assert.deepEqual(await albums(), ["CD Le jeu 3DS_Wii U, Divers · 2 disques"]);
  await page.locator("button.card[aria-label^='CD ']").click(); assert.equal(await page.textContent("#cd-title"), "Le jeu 3DS_Wii U");
  assert.deepEqual(await page.locator("#cd-tracks h3").allTextContents(), ["Disque 1 · RED", "Disque 2 · BLUE"]);
  assert.equal(await page.evaluate(() => (globalThis as Record<string, unknown>).same), true, "page rechargée"); assert.deepEqual(s.errors, []); await s.close();
});
