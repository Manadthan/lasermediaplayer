/** FEAT-086 A2-A3 — la page construite : garder deux épisodes, puis les regarder sans réseau ni Google. */
import assert from "node:assert/strict";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { shorten } from "./shorten.ts";
import { iso, made, session, site, skip, type Fake } from "./harness.ts";

test("FEAT-086 A2 : la page se garde entière et d'une seule version, ou pas du tout", { skip, timeout: 40_000 }, async () => {
  const kept = (s: Awaited<ReturnType<typeof session>>) => s.page.evaluate(async () => { const out: string[] = []; for (const k of await caches.keys()) if (k.startsWith("lmp-page-")) out.push(...(await (await caches.open(k)).keys()).map((r) => new URL(r.url).pathname.split("/").at(-1)!)); return out.sort(); }) as Promise<string[]>;
  site.mixed = true; const bad = await session({ mbit: 400, keep: true, first: null }); await bad.page.waitForTimeout(3_000);
  try { assert.deepEqual(await kept(bad), []); assert.equal(await bad.page.evaluate(async () => (await navigator.serviceWorker.getRegistration())?.active ?? null), null); } finally { site.mixed = false; await bad.close(); }
  const good = await session({ mbit: 400, keep: true, first: null }); await good.page.evaluate(() => navigator.serviceWorker.ready.then(() => {}));
  assert.deepEqual(await kept(good), ["", "audio.js", "decoder.wasm", "icon-180.png", "icon-512.png", "licenses.txt", "main.js", "manifest.webmanifest", "menu.wasm", "style.css", "worker.js"]);
  // la liste des épisodes gardés arrive juste après l'ouverture : elle n'efface pas l'ID en cours de saisie
  await good.page.click("#forget"); await good.page.reload(); await good.page.fill("#client", "123-tapé"); await good.page.waitForTimeout(1_000); assert.equal(await good.page.inputValue("#client"), "123-tapé"); await good.close();
});

test("FEAT-086 A2-A3 : télécharger, arrêter, reprendre, puis tout couper", { skip, timeout: 170_000 }, async () => {
  const srt = Array.from({ length: 100 }, (_, k) => `${k + 1}\n00:0${Math.floor(k / 60)}:${String(k % 60).padStart(2, "0")},000 --> 00:0${Math.floor(k / 60)}:${String(k % 60).padStart(2, "0")},900\nréplique ${k}\n`).join("\n"), seen: string[] = [];
  const library: Fake[] = [{ name: "DBZ_VOL_18.iso", path: iso, patch: await shorten([3, 4], 18) }, { name: "DBGT_05.iso", path: iso }, { name: "DBZ_103_FR_essai.flac", path: `${made}/s.flac` }, { name: "DBZ 103 - Fuji - R2J essai.flac", path: `${made}/s.flac` }, { name: "DBZ_104_FR_essai.flac", path: `${made}/s.flac` }, { name: "DBZ_103_FR.srt", body: srt }];
  const net: Parameters<typeof session>[0] = { mbit: 400, library, seen, keep: true, touch: true }, s = await session(net), { page } = s, shot = (n: string) => (process.env.SHOT ? page.screenshot({ path: process.env.SHOT.replace(".png", `-086-${n}.png`), fullPage: true }) : null);
  const box = async () => ((await page.textContent("#offline")) ?? "") as string, row = (n: number) => page.locator("#episodes li").filter({ has: page.locator(".go").filter({ hasText: `Épisode ${n}` }) }), press = async (n: number, what: string) => { await row(n).locator(".more").click(); await row(n).getByText(what, { exact: true }).click(); };
  await row(103).waitFor(); assert.ok(await page.isHidden("#offline"));
  // un épisode après l'autre ; une lecture fait attendre, sa fin relance
  await press(103, "Télécharger"); await s.until("commencé", async () => /Épisode 103 · .*[1-9]\d? % · .* sur/.test(await box())); await press(104, "Télécharger"); await s.until("en file", async () => /Épisode 104 · .*en attente/.test(await box())); await shot("en-cours");
  await row(104).locator(".go").click(); await s.heard("lecture en ligne"); const before = await box(), sounds = () => seen.filter((n) => /103/.test(n)).length, n = sounds(); assert.match(before, /Épisode 103.*en attente/);
  await page.waitForTimeout(2_000); assert.equal(await box(), before); assert.equal(sounds(), n, "rien de l'épisode 103 pendant la lecture"); await s.wake(); await s.tap("quit"); await s.until("repris", async () => (await box()) !== before);
  // arrêt à la main, coupure, reprise
  await press(103, "Arrêter le téléchargement"); await s.until("arrêté", async () => /Épisode 103.*?arrêté/.test(await box())); net.down = true; await s.until("coupure dite", async () => /Épisode 104[^É]*arrêté : /.test(await box()), 60_000); await shot("coupure"); net.down = false;
  await press(104, "Reprendre le téléchargement"); await press(103, "Reprendre le téléchargement"); await s.until("deux épisodes", async () => /Sur l'appareil : 2 épisodes/.test(await box()), 60_000); assert.match((await row(103).locator(".go").textContent())!, /Hors ligne/); await page.click("#back"); await shot("accueil");
  assert.deepEqual((await page.locator("#filters button").allTextContents()).slice(-2), ["Téléchargés (1)", "Tri : Nom"]);
  // en ligne aussi, il est lu ici
  await page.click('#iso-list button[aria-label*="Vol. 18"]'); await row(103).waitFor(); seen.length = 0; await s.start(/Épisode 103/); await s.heard("copie lue en ligne"); assert.deepEqual(seen, []); await s.wake(); await s.tap("quit");
  // plus rien : ni serveur, ni Drive, ni accès Google
  await page.evaluate(() => navigator.serviceWorker.ready.then(() => {})); site.down = net.down = true; await s.context.setOffline(true); await page.reload(); await s.until("sans réseau, connecté", async () => /Hors ligne : voici.*Réessayer avec Drive/.test(await box())); assert.ok(await page.isHidden("#connect"));
  // tiré vers le bas sans réseau (FEAT-090) : il essaie, puis les épisodes gardés restent là
  const cdp = await page.context().newCDPSession(page), touch = (type: string, ...y: number[]) => cdp.send("Input.dispatchTouchEvent", { type, touchPoints: y.map((v) => ({ x: 200, y: v })) }), pull = () => page.getAttribute("#pull", "class") as Promise<string>;
  await page.evaluate(() => scrollTo(0, 0)); await touch("touchStart", 60); for (const y of [90, 150, 220, 280]) await touch("touchMove", y); await touch("touchEnd"); assert.equal(await page.textContent("#pull"), "Actualisation…");
  await s.until("essai fini", async () => !/shown/.test(await pull()), 60_000); assert.match(await box(), /Hors ligne : voici/); assert.equal(await page.locator("#iso-list .card").count(), 1);
  await page.evaluate(() => localStorage.removeItem("lmp.token")); const asked: string[] = []; page.on("request", (r: any) => { if (/googleapis/.test(r.url())) asked.push(r.url()); });
  await page.reload(); await s.until("accueil hors ligne", async () => /Hors ligne : voici/.test(await box())); await page.waitForSelector("#iso-list .card"); assert.equal(await page.locator("#iso-list .card").count(), 1); await shot("sans-reseau");
  // FEAT-110 S11 : les trois vues et la recherche, sans Drive
  assert.deepEqual((await page.locator("#filters button").allTextContents()).map((t: string) => t.replace(/ \(\d+\)/, "")), ["Tout", "En cours", "Non vus", "Tri : Nom"]);
  await page.click("#views >> text=Liste"); assert.match((await page.locator("#iso-list .line").textContent())!, /Hors ligne/); await page.fill("#filter", "104"); assert.deepEqual(await page.locator("#iso-list .line .label").allTextContents(), ["Épisode 104"]); await page.fill("#filter", "");
  await page.click("#views >> text=Rangées"); assert.equal(await page.locator("#iso-list .card").count(), 1); assert.ok(await page.isHidden("#filters")); await page.click("#views >> text=Grille"); assert.deepEqual(asked, []);
  await page.click("#iso-list .card"); await row(103).waitFor(); assert.equal(await page.locator("#episodes li").count(), 2); await s.start(/Épisode 103/); await s.heard("lecture sans réseau"); await s.until("image avance", async () => (await s.seconds()) >= 3);
  await s.wake(); await s.track("JP TV"); await s.heard("autre FLAC"); await s.track("Japonais (DVD)"); await s.heard("son du DVD"); assert.match((await page.textContent("#track"))!, /DVD/);
  await s.slide(500); await s.until("saut", async () => (await s.seconds()) > 40); await s.heard("après le saut"); await s.tap("subtitles"); await page.evaluate(() => [...document.querySelectorAll<HTMLElement>("#panel button")].find((b) => b.textContent === "FR")!.click()); await s.until("sous-titre", async () => /réplique \d+/.test((await page.textContent("#subtitle"))!)); await shot("lecture");
  await s.slide(985); await s.until("épisode suivant", async () => /Épisode 104 dans/.test((await page.textContent("#message"))!), 30_000); await page.getByText("Lire maintenant").click(); await s.heard("suivant sans réseau"); assert.match((await page.textContent("#title"))!, /104/); await s.wake(); await s.tap("quit");
  assert.match((await row(103).locator(".go").textContent())!, /Vu/); assert.deepEqual(asked, [], "aucune demande à Drive");
  // suppression : la place revient, l'accueil redevient celui d'avant
  await press(103, "Supprimer de l'appareil"); await s.until("un seul", async () => /Sur l'appareil : 1 épisode,/.test(await box())); await press(104, "Supprimer de l'appareil"); await s.until("plus rien", () => page.isHidden("#offline")); assert.ok(await page.isVisible("#connect")); assert.ok(await page.isHidden("#disc"));
  assert.equal(await page.evaluate(async () => { let n = 0; const d = await (await navigator.storage.getDirectory()).getDirectoryHandle("episodes"); for await (const _ of (d as any).keys()) n++; return n; }), 0);
  assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []); site.down = false; await s.close();
});
