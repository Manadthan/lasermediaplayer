/** FEAT-085 A3 — avancement partagé dans la page construite : activer, créer, recevoir, « Vu », rien pendant la lecture, refus, coupure, fichier abîmé. */
import assert from "node:assert/strict";
import { test } from "node:test";
import { decode, localOf } from "../src/core/sync.ts";
import { session, skip } from "./harness.ts";

const NOW = () => Date.now();
const state = (s: Awaited<ReturnType<typeof session>>) => s.page.textContent("#sync-state") as Promise<string>;
const press = (s: Awaited<ReturnType<typeof session>>, name: string) => s.page.getByRole("button", { name, exact: true }).click();
const row = (s: Awaited<ReturnType<typeof session>>, n: number) => s.page.locator("#episodes li").filter({ has: s.page.locator(".go").filter({ hasText: new RegExp(`^Épisode ${n}`) }) }).first();
const text = (s: Awaited<ReturnType<typeof session>>, n: number) => row(s, n).locator(".go").textContent() as Promise<string>;

test("FEAT-085 A3 : activer, créer le fichier, envoyer à la fermeture, recevoir d'un autre appareil", { skip, timeout: 150_000 }, async () => {
  const cloud: { text: string; ours: boolean }[] = [], calls: string[] = [], s = await session({ mbit: 60, first: null, cloud, calls }), { page } = s;
  await page.waitForSelector("#sharing:not([hidden])"); assert.match(await state(s), /n'écrit qu'un fichier/); assert.doesNotMatch(s.granted(), /drive\.file|drive$/); assert.equal(calls.length, 0);
  if (process.env.SHOT) await page.locator("#sharing").screenshot({ path: process.env.SHOT.replace(".png", "-085-eteint.png") });
  await press(s, "Partager l'avancement"); await s.until("fichier créé", async () => cloud.length === 1); assert.equal(s.logins(), 2); assert.match(s.granted(), /drive\.readonly .*drive\.file$/);
  await s.until("état", async () => /^Synchronisé à \d\d:\d\d\.$/.test(await state(s)));
  // lecture : rien ne part avant la fermeture
  await page.click('#iso-list button[aria-label*="Vol. 18"]'); await page.waitForSelector("#episodes .go"); await s.start(/^Épisode 103/); await s.heard("103"); calls.length = 0;
  await s.slide(300); await s.until("saut", async () => (await s.seconds()) > 430); await s.heard("103"); await page.waitForTimeout(3_000); assert.equal(calls.length, 0);
  await s.tap("quit"); await s.until("envoi", async () => calls.includes("replace")); await page.waitForTimeout(500); assert.deepEqual(calls, ["find", "read", "replace"]);
  const [id, mine] = Object.entries(localOf(decode(cloud[0]!.text)))[0]!; assert.ok(/^[0-9a-f]{32}$/.test(id) && mine.points[103]!.ms > 430_000 && mine.points[103]!.track === "fr_vf");
  // « Vu » à la main : part tout seul
  await row(s, 104).locator(".more").click(); await row(s, 104).getByText("Marquer comme vu", { exact: true }).click(); await s.until("vu envoyé", async () => localOf(decode(cloud[0]!.text))[id]!.seen.includes(104));
  // la tablette avance 103 et démarque 104, Plus garde son point : reçus sans rouvrir la page
  const doc = decode(cloud[0]!.text), d = doc.discs[`DVD_VIDEO|${id}`]!, at = NOW() + 1000, film = { value: { title: 1, timeMs: 5, lengthMs: 9, mode: "DIRECT", options: [] }, at, device: "rp6" };
  d.resume.ep103 = { value: { title: 103, timeMs: 700_000, lengthMs: 0, mode: "dvd:128", options: [] }, at, device: "tab" }; d.resume[""] = film; d.watched[104] = { watched: false, at, device: "tab" }; d.watched[105] = { watched: true, at, device: "tab" };
  cloud[0]!.text = JSON.stringify(doc); await page.click("#back"); await press(s, "Synchroniser maintenant");
  await s.until("reçu", async () => /11:40$/.test((await page.textContent("#resume-button"))!)); await s.until("à jour", async () => /^À jour à/.test(await state(s)));
  if (process.env.SHOT) { await page.setViewportSize({ width: 390, height: 844 }); await page.locator("#sharing").screenshot({ path: process.env.SHOT.replace(".png", "-085-actif.png") }); await page.setViewportSize({ width: 844, height: 390 }); }
  await page.click('#iso-list button[aria-label*="Vol. 18"]'); await page.waitForSelector("#episodes .go"); assert.match(await text(s, 103), /Reprise 11:40$/); assert.doesNotMatch(await text(s, 104), /Vu/); assert.match(await text(s, 105), / · Vu$/);
  assert.deepEqual(decode(cloud[0]!.text).discs[`DVD_VIDEO|${id}`]!.resume[""], film);
  // éteint : plus rien ne part
  await page.click("#back"); await press(s, "Ne plus partager"); calls.length = 0; await page.reload(); await page.waitForSelector("#sharing:not([hidden])"); await page.waitForTimeout(1_500); assert.equal(calls.length, 0);
  const j = await s.journal(); assert.doesNotMatch(j, /ERREUR|JETON|123-abc/); assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []); await s.close();
});

test("FEAT-085 A3 : case non cochée, fichier d'une autre appli puis accès complet, coupure, fichier abîmé", { skip, timeout: 100_000 }, async () => {
  const theirs = JSON.stringify({ version: 1, devices: { tab: "Tab S3" }, discs: { "DVD_VIDEO|abcdef0123456789": { resume: {}, bookmark: null, watched: { 7: { watched: true, at: 5, device: "tab" } } } } });
  const net = { mbit: 60, first: null, cloud: [{ text: theirs, ours: false }], calls: [] as string[], noWrite: true, down: false }, s = await session(net), { page } = s;
  await page.waitForSelector("#sharing:not([hidden])"); await press(s, "Partager l'avancement"); await s.until("pas autorisé", async () => /pas encore autorisé/.test(await state(s))); assert.deepEqual(net.calls, []);
  net.noWrite = false; await press(s, "Autoriser chez Google"); await s.until("refus", async () => /Google refuse l'envoi/.test(await state(s))); assert.equal(net.cloud[0]!.text, theirs); assert.match(await page.textContent("#sharing"), /tout ton Drive/);
  assert.equal(await page.evaluate(() => JSON.parse(localStorage.getItem("lmp.progress")!).abcdef0123456789.seen[0]), 7);                                    // reçu quand même
  await press(s, "Autoriser l'accès complet"); await s.until("envoyé", async () => net.cloud[0]!.text !== theirs); await s.until("état", async () => /^Synchronisé à/.test(await state(s))); assert.match(s.granted(), /auth\/drive$/); assert.doesNotMatch(await page.textContent("#sharing"), /accès complet/);
  assert.deepEqual(Object.values(decode(net.cloud[0]!.text).devices).sort(), ["Page web", "Tab S3"]);
  net.cloud[0]!.text = '{"version":2}'; await press(s, "Synchroniser maintenant"); await s.until("version", async () => /Rien changé .* plus récente/.test(await state(s))); assert.equal(net.cloud[0]!.text, '{"version":2}');
  net.cloud[0]!.text = theirs; net.down = true; await press(s, "Synchroniser maintenant"); await s.until("coupure", async () => /Pas synchronisé/.test(await state(s)), 45_000); assert.equal(await page.locator("#iso-list .card").count(), 3);
  net.down = false; await press(s, "Synchroniser maintenant"); await s.until("revenu", async () => /^Synchronisé à/.test(await state(s)));
  assert.deepEqual(s.errors, []); await s.close();
});
