/** FEAT-070 A4 et S4 — la page construite, dans Chromium, contre un faux Drive qui sert le vrai ISO. Ne prouve rien sur Safari. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { test } from "node:test";
import { TimeMap } from "../src/core/timemap.ts";
import { flac, JP_STEPS, jptv, likeness, said, session, skip, STEPS } from "./harness.ts";

/** S4 : le filtre change pendant la lecture, sans couper le son ni relancer la lecture, et l'image change vraiment. */
async function filterDuringPlayback({ page, until, seconds, loud, wake, journal }: Awaited<ReturnType<typeof session>>) {
  const caption = () => page.textContent("#profile") as Promise<string>, pick = async (name: string) => { await page.evaluate(() => document.getElementById("profile")!.click()); await page.click(`#panel >> text="${name}"`); await page.evaluate(() => document.getElementById("profile")!.click()); };
  assert.equal(await caption(), "Filtre : Puriste");
  const from = await seconds(), levels: number[] = [];
  for (const name of ["Anime 90s", "Puriste", "Anime 90s"]) {
    await wake(); await pick(name);
    assert.equal(await caption(), `Filtre : ${name}`);
    for (let k = 0; k < 10; k++) { levels.push(await loud()); await page.waitForTimeout(100); }
  }
  await until("lecture filtrée", async () => (await seconds()) >= from + 3);
  assert.ok(levels.filter((x) => x === 0).length === 0, `son coupé : ${levels}`);
  assert.equal(await page.evaluate(() => localStorage.getItem("lmp.profile")), '"anime90s"');
  const j = await journal();
  assert.ok(j.indexOf("filtres préparés") >= 0 && j.indexOf("filtres préparés") < j.indexOf("LECTURE"), "filtre préparé avant la lecture");
  assert.equal((j.match(/démarrage en/g) ?? []).length, 1); assert.ok(!/mise en mémoire à|refusé/.test(j), j);
  if (process.env.SHOT) { await wake(); await page.screenshot({ path: process.env.SHOT.replace(".png", "-anime.png") }); }
}

test("lecture, filtre, saut, pause, accès expiré puis reprise", { skip, timeout: 120_000 }, async () => {
  const net = { mbit: 40, expired: false }, s = await session(net), { page } = s;
  await page.click("text=Épisode 103");
  await s.until("lecture", async () => (await s.seconds()) >= 6);
  await s.until("son", async () => (await s.loud()) > 0.001);
  const shot: Buffer = await page.screenshot(process.env.SHOT ? { path: process.env.SHOT } : {});
  assert.ok(shot.length > 100_000, `image à 0:06 presque unie (${shot.length} octets)`);
  assert.ok((await page.evaluate(() => { const c = document.getElementById("video") as HTMLCanvasElement; return Math.abs(c.width / c.height - 4 / 3); })) < 0.01);
  await filterDuringPlayback(s);
  await s.wake(); await page.evaluate(() => { const e = document.getElementById("seek") as HTMLInputElement; e.value = "500"; e.oninput!(new Event("input")); e.onchange!(new Event("change")); });
  await s.until("saut à la moitié", async () => (await s.seconds()) > 700);
  await s.until("lecture après le saut", async () => (await page.isHidden("#message")));
  if (process.env.SHOT) { await page.waitForTimeout(2000); await page.screenshot({ path: process.env.SHOT.replace(".png", "-2.png") }); }
  await page.evaluate(() => document.getElementById("toggle")!.click());
  await page.waitForTimeout(500);
  const held = await s.seconds(); await page.waitForTimeout(1500);
  assert.equal(await s.seconds(), held, "pause");
  net.expired = true;
  await page.evaluate(() => document.getElementById("plus")!.click());
  await s.until("accès expiré annoncé", async () => /expiré/.test(await page.textContent("#message")), 45_000);   // la réserve se vide d'abord
  const stopped = await s.seconds(); assert.ok(stopped >= held);
  await page.click("text=Se reconnecter");
  await page.click("text=/Reprendre l'épisode 103 à/");
  await s.until("reprise", async () => (await page.isHidden("#message")) && (await s.seconds()) >= stopped - 1);
  assert.ok(Math.abs((await s.seconds()) - stopped) <= 2); assert.equal(s.logins(), 2);
  const j = await s.journal();
  assert.ok(!/JETON|Bearer|DBZ_VOL_18\.iso|DBGT|DBZ_10|ESSAI|123-abc/.test(j), "journal sans secret ni nom de fichier");
  assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []);
  console.log(j.split("\n").filter((l) => /10 s à|démarrage|position trouvée|filtre/.test(l)).join("\n"));
  await s.close();
});

test("réseau trop lent : mise en mémoire puis reprise seule ; panne : message et Réessayer", { skip, timeout: 120_000 }, async () => {
  const net: { mbit: number; down?: boolean } = { mbit: 40 }, s = await session(net), { page } = s;
  await page.click("text=Épisode 103");
  await s.until("lecture", async () => (await s.seconds()) >= 2);
  net.mbit = 3;
  await s.until("mise en mémoire", async () => /Mise en mémoire/.test(await page.textContent("#message")), 60_000);
  const at = await s.seconds();
  net.mbit = 40;
  await s.until("reprise seule", async () => (await s.seconds()) > at + 1 && (await page.isHidden("#message")), 40_000);
  net.down = true;
  await s.wake(); await page.evaluate(() => document.getElementById("plus")!.click());
  await s.until("panne annoncée", async () => /Réseau perdu/.test(await page.textContent("#message")), 45_000);
  net.down = false;
  await page.click("text=Réessayer");
  await s.until("reprise après panne", async () => (await page.isHidden("#message")) && (await s.seconds()) > at);
  assert.deepEqual(s.errors, []);
  await s.close();
});

test("coupure avec moins de 3 s en réserve : jouées, puis panne annoncée", { skip, timeout: 120_000 }, async () => {
  for (const mbit of [6, 9]) {                                       // réserve courte : quelques morceaux seulement devant la lecture
    const net: { mbit: number; down?: boolean } = { mbit }, s = await session(net), { page } = s;
    await page.click("text=Épisode 103"); await s.until("début", async () => /début du flux/.test(await s.journal()), 40_000);
    net.down = true; await s.until("panne annoncée", async () => /Réseau perdu/.test(await page.textContent("#message")), 50_000);
    net.down = false; net.mbit = 40; await page.click("text=Réessayer"); await s.until("reprise", async () => (await page.isHidden("#message")) && (await s.seconds()) >= 2, 30_000); assert.deepEqual(s.errors, []); await s.close();
  }
});
test("synchro sur 25 s : écart image/son, sauts dans la réserve sans relecture", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 25 }), { page } = s;
  await page.click("text=Épisode 103");
  await s.until("25 s", async () => (await s.seconds()) >= 25, 60_000);
  for (const [id, n] of [["plus", 3], ["minus", 3]] as const) for (let k = 0; k < n; k++) {
    const from = await s.seconds();
    await page.evaluate((x: string) => document.getElementById(x)!.click(), id);
    await s.until(`saut ${id}`, async () => (await page.isHidden("#message")) && Math.abs((await s.seconds()) - from - (id === "plus" ? 10 : -10)) <= 2);
    await page.waitForTimeout(2500);
    assert.ok((await s.loud()) > 0, "son après le saut");
  }
  await page.waitForTimeout(8_000);
  await page.evaluate(() => document.getElementById("quit")!.click());
  const j = await s.journal();
  console.log(j.split("\n").filter((l) => /10 s à|démarrage|début du flux|BILAN|horloge|son :/.test(l)).join("\n"));
  const starts = [...j.matchAll(/démarrage en (\d+) ms/g)].map((m) => Number(m[1])).slice(1).sort((a, b) => a - b);
  assert.equal(starts.length, 6); assert.ok(starts[3]! <= 2000, `sauts : ${starts}`);
  const [, med, p95] = /BILAN.*méd ([\d.]+) p95 ([\d.]+)/.exec(j)!;
  assert.ok(Number(med) <= 15 && Number(p95) <= 42, `écart ${med} / ${p95}`);
  assert.deepEqual(s.errors, []);
  await s.close();
});

test("iPad, Safari 17 : heure du haut-parleur restée à zéro, l'image suit quand même le son", { skip, timeout: 90_000 }, async () => {
  const s = await session({ mbit: 25 }), { page } = s;
  await page.addInitScript(() => { AudioContext.prototype.getOutputTimestamp = () => ({ contextTime: 0, performanceTime: performance.now() }); });
  await page.reload(); await page.click('#iso-list button[aria-label*="Vol. 18"]'); await page.click("text=Épisode 103");
  await s.until("15 s", async () => (await s.seconds()) >= 15, 45_000);
  await page.evaluate(() => document.getElementById("quit")!.click());
  const j = await s.journal(), [, shown, lost] = /BILAN.*?(\d+) images affichées, (\d+) perdues/.exec(j)!.map(Number);
  assert.ok(!/mise en mémoire à/.test(j), j); assert.ok(shown! > 250 && lost! <= 0.02 * shown!, `${lost} perdues sur ${shown! + lost!}`);
  assert.deepEqual(s.errors, []); await s.close();
});

test("fichier qui n'est pas un DVD : message clair", { skip, timeout: 30_000 }, async () => {
  const s = await session({ mbit: 100, garbage: true });
  await s.until("message", async () => /pas un ISO de DVD/.test(await s.page.textContent("#notice")));
  assert.deepEqual(s.errors, []);
  await s.close();
});

test("FEAT-071 : accueil rangé ; piste changée dans les deux sens, au même endroit, et gardée", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 40 }), { page } = s;
  await page.click("#back");
  assert.deepEqual(await page.locator("#iso-list .card").evaluateAll((all: Element[]) => all.map((b) => b.getAttribute("aria-label"))), ["Dragon Ball GT, Disque 1, ép. 1-6", "Dragon Ball Z, Vol. 18, ép. 103-108", "Dragon Ball Z, Vol. 42, ép. 244-249"]);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-accueil.png") });
  
  await page.click('[aria-label*="Vol. 18"]');
  await page.click("text=Épisode 103 · VF · Japonais (DVD)");
  await s.heard("VF"); await s.slide(400); await s.until("saut", async () => (await s.seconds()) > 500); await s.heard("VF après le saut");
  for (const name of ["Japonais (DVD)", "VF", "Japonais (DVD)"]) {
    const at = await s.seconds(), t = Date.now();
    await s.track(name); assert.equal(await page.textContent("#track"), `Piste : ${name}`);
    await s.heard(name);
    const gone = (Date.now() - t) / 1000, now = await s.seconds();
    assert.ok(now >= at - 1 && now <= at + gone + 1, `${name} : ${at} puis ${now}, ${gone} s plus tard`);
    await page.waitForTimeout(6_000);
  }
  await page.waitForTimeout(8_000);                                                    // une ligne de mesures en japonais
  await s.tap("quit");
  const j = await s.journal(), [, med, p95] = /BILAN.*méd ([\d.]+) p95 ([\d.]+)/.exec(j)!;
  console.log(j.split("\n").filter((l) => /catalogues|VF :|piste|10 s à|démarrage|BILAN/.test(l)).join("\n"));
  assert.ok(Number(med) <= 15 && Number(p95) <= 42, `écart ${med} / ${p95}`);
  assert.ok(!/ERREUR|mise en mémoire à/.test(j), j);
  // piste reprise à la même place par « Reprendre », puis par un autre épisode
  const saved = await page.evaluate(() => JSON.parse(localStorage.getItem("lmp.saved")!));
  assert.equal(saved.track, "dvd:128"); assert.equal(await page.evaluate(() => localStorage.getItem("lmp.track")), '"dvd:ja"');
  await page.reload();
  await page.click("text=/Reprendre l'épisode 103 à/"); await s.heard("reprise en japonais");
  assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)"); assert.ok(Math.abs((await s.seconds()) - saved.position / 90_000) <= 4);
  await s.tap("quit"); await s.start(/Épisode 105/); await s.heard("épisode 105"); assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)");
  assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []);
  await s.close();
});

test("FEAT-071 : épisode suivant, seul puis annulé, accès expiré pendant l'attente ; fin du volume", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 60 }), { page } = s;
  const wait = async (n: number) => s.until(`carte de l'épisode ${n}`, async () => new RegExp(`Épisode ${n} dans \\d s`).test(await page.textContent("#message")), 30_000);
  await s.start(/Épisode 103/); await s.heard("103"); await s.track("Japonais (DVD)"); await s.heard("103 en japonais");
  await s.slide(998); await wait(104);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-suivant.png") });
  await s.until("104 lancé seul", async () => (await page.textContent("#title")) === "Épisode 104"); await s.heard("104");
  assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)"); assert.ok((await s.seconds()) < 20);
  await s.track("VF"); await s.heard("104 en VF");                                     // VF calée par le catalogue de Drive
  await s.slide(998); await wait(105);
  await page.evaluate(() => { const t = Date.now; Date.now = () => t() + 2 * 3_600_000; });             // l'accès expire pendant l'attente
  await s.until("accès expiré annoncé", async () => /expiré/.test(await page.textContent("#message")));
  await page.click("text=Se reconnecter");
  await page.click("text=/Reprendre l'épisode 105 à 0:00/"); await s.heard("105");
  assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)");              // pas de VF pour le 105 : jamais muet
  await s.slide(998); await wait(106); await page.click("text=Annuler");
  assert.ok(await page.isVisible("#disc")); assert.ok(await page.isHidden("#player"));
  await s.start(/Épisode 108/); await s.heard("108"); await s.slide(998);
  await s.until("retour à la liste", async () => (await page.isHidden("#player")) && (await page.isVisible("#disc")), 30_000);
  const j = await s.journal();
  assert.match(j, /LECTURE épisode 104 depuis 0:00, piste Japonais/); assert.match(j, /enchaînement annulé/); assert.match(j, /catalogues : 2 \(1 de Drive\)/); assert.match(j, /VF : 2 FLAC sur 6, 1 calés/);
  assert.deepEqual(s.errors, []);
  await s.close();
});

test("FEAT-071 : sans VF, japonais direct ; VF illisible, le japonais est proposé", { skip, timeout: 60_000 }, async () => {
  const [m, b] = await Promise.all([session({ mbit: 40, mute: true }), session({ mbit: 40, broken: true })]);
  await m.start(/Épisode 103 · Japonais/); await m.heard("japonais direct");
  assert.equal(await m.page.textContent("#track"), "Piste : Japonais (DVD)");
  await m.tap("track"); assert.equal(await m.page.textContent("#panel"), "Japonais (DVD)Pas d'autre piste pour cet épisode.");
  await m.close();
  await b.start(/Épisode 103/);
  await b.until("VF illisible annoncée", async () => /pas un FLAC/.test(await b.page.textContent("#message")));
  await b.page.click("text=Écouter : Japonais (DVD)"); await b.heard("japonais après la panne");
  assert.deepEqual([...m.errors, ...b.errors], []);
  await b.close();
});

test("FEAT-072 A3 : sous-titres calés sur l'image, en VF à 4 paliers puis en japonais, avant et après 3 sauts", { skip, timeout: 150_000 }, async () => {
  const s = await session({ mbit: 60, probe: true }), { page } = s, map = new TimeMap(STEPS);
  await s.start(/Épisode 104 .* ST FR, EN$/); await s.heard("104");
  assert.equal(await page.textContent("#subtitles"), "ST : Aucun"); assert.equal(await page.textContent("#subtitle"), "");
  await s.tap("subtitles"); await page.click("#panel >> text=FR");
  assert.equal(await page.textContent("#subtitles"), "ST : FR"); assert.ok(await page.isHidden("#panel"));
  for (const track of ["Piste : VF", "Piste : Japonais (DVD)"]) {
    if (track !== "Piste : VF") { await s.track("Japonais (DVD)"); await s.heard("japonais"); }
    assert.equal(await page.textContent("#track"), track);
    for (const to of [0, 39, 404, 674]) {                                              // le palier suivant tombe 2 s après chaque saut
      await s.slide(to); await s.until("saut", async () => Math.abs((await s.seconds()) - to * 1.48) < 4 && (await page.isHidden("#message")));
      await page.waitForTimeout(6_500);
    }
  }
  const images = await page.evaluate(() => (globalThis as any).images) as [number, string, string][];
  let starts = 0, ends = 0, worst = 0, wrong = 0, seen = 0, before: { at: number; text: string } | null = null;
  const first = images.findIndex(([, t]) => t !== "");
  for (const [pts, text, track] of images.slice(first)) {
    const at = (track === "Piste : VF" ? map.toVideo(pts) : pts) / 90;
    seen++; if (text !== said(at, "104_FR") && text !== said(at + 25, "104_FR")) wrong++;
    if (before && at > before.at && at - before.at < 90 && text !== before.text) {      // une réplique commence ou finit
      const edge = Math.floor((at + 100) / 2000) * 2000 + (text ? 300 : 1300);
      worst = Math.max(worst, Math.abs(at - edge)); if (text) starts++; else ends++;
    }
    before = { at, text };
  }
  console.log(`A3 : ${seen} images, ${wrong} avec un autre texte que celui de leur instant ; ${starts} débuts, ${ends} fins, écart max ${worst.toFixed(1)} ms`);
  assert.equal(wrong, 0); assert.ok(starts >= 10 && ends >= 10); assert.ok(worst <= 42);
  assert.deepEqual(s.errors, []);
  await s.close();
});

test("FEAT-072 A4 : choix gardé, taille, place, fichier illisible, sous-titres du DVD", { skip, timeout: 150_000 }, async () => {
  const s = await session({ mbit: 60, badSubs: true, dvdSubs: true }), { page } = s;
  const box = () => page.evaluate(() => { const r = (id: string) => document.getElementById(id)!.getBoundingClientRect(), t = r("subtitle"), v = r("video"), b = r("bar"); return { top: t.top, bottom: t.bottom, left: t.left, right: t.right, image: [v.top, v.bottom, v.left, v.right, v.height], bar: b.top, off: document.getElementById("controls")!.classList.contains("off"), font: parseFloat(getComputedStyle(document.getElementById("subtitle")!).fontSize) }; }) as Promise<any>;
  const shown = async () => s.until("réplique", async () => (await page.textContent("#subtitle")) !== "");
  const pick = async (l: string) => { if (await page.isHidden("#panel")) await s.tap("subtitles"); await page.click(`#panel >> text="${l}"`); };
  await page.waitForSelector("#episodes .go");
  const labels = await page.locator("#episodes .go").allTextContents();
  assert.deepEqual([labels[0], labels[2]], ["Épisode 103 · VF · Japonais (DVD) · ST FR, EN, JA, FR (DVD), EN (DVD)", "Épisode 105 · Japonais (DVD) · ST FR (DVD), EN (DVD)"]);
  await s.start(/Épisode 103/); await s.heard("103");
  // en pause sur une réplique : le choix s'affiche tout de suite, comme du texte
  await s.until("4 s", async () => (await s.seconds()) >= 4);
  await pick("JA"); await shown(); assert.match(await page.textContent("#subtitle"), /^a < b &lt;b&gt; n° \d+$/); assert.equal(await page.locator("#subtitle *").count(), 0);
  await s.tap("toggle"); const held = await page.textContent("#subtitle"); await page.waitForTimeout(700); assert.equal(await page.textContent("#subtitle"), held, "pause");
  await s.tap("subtitles"); assert.match(await page.textContent("#panel"), /^FREN.*JAFR \(DVD\)EN \(DVD\)Aucun.*Petite.*Moyenne.*Grande$/);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-panneau.png") });
  const quick = await page.evaluate(() => { const t = performance.now(), b = [...document.querySelectorAll("#panel button")].find((x) => x.textContent === "FR") as HTMLElement; b.click(); return [document.getElementById("subtitle")!.textContent, performance.now() - t]; }) as [string, number];
  assert.match(quick[0], /^103_FR n° \d+$/); assert.ok(quick[1] <= 500);
  for (const [label, part] of [["Petite", 0.045], ["Grande", 0.075], ["Moyenne", 0.058]] as const) { await pick(label); const b = await box(); assert.ok(Math.abs(b.font - part * b.image[4]) < 0.5, `${label} ${b.font}`); }
  await s.tap("subtitles");                                                             // referme le panneau
  let b = await box(); assert.ok(!b.off && b.bottom <= b.bar && b.top > b.image[0], "au-dessus de la barre");
  await s.tap("toggle"); await s.until("barre cachée", async () => (await box()).off); await shown();
  b = await box(); assert.ok(b.bottom <= b.image[1] && b.bottom > b.bar && b.left >= b.image[2] && b.right <= b.image[3], "dans l'image");
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-st.png") });
  await page.setViewportSize({ width: 390, height: 844 }); await page.waitForTimeout(200); await shown();
  b = await box(); assert.ok(b.bottom <= b.image[1] && b.top >= b.image[0] && b.right <= b.image[3], "à la verticale");
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-st-v.png") });
  await page.setViewportSize({ width: 844, height: 390 });
  // épisode suivant, seul ; anglais illisible pour le 104, préférence gardée
  await pick("EN"); await s.slide(998);
  await s.until("carte", async () => /Épisode 104 dans/.test(await page.textContent("#message")), 30_000); assert.equal(await page.textContent("#subtitle"), "");
  await page.click("text=Lire maintenant");
  await s.until("illisible dit", async () => (await page.textContent("#caption")) === "Sous-titres EN illisibles."); await s.heard("104");
  assert.equal(await page.textContent("#subtitles"), "ST : EN (DVD)");                   // le DVD le remplace
  await s.tap("subtitles"); assert.deepEqual(await page.locator("#panel div:first-child button").allTextContents(), ["FR", "FR (DVD)", "EN (DVD)", "Aucun"]); await s.tap("subtitles");
  await s.tap("quit"); await s.start(/Épisode 105/); await s.heard("105");     // aucun fichier
  await s.tap("subtitles"); assert.match(await page.textContent("#panel"), /^FR \(DVD\)EN \(DVD\)Aucun$/);
  await s.tap("quit"); await s.start(/Épisode 103/); await s.heard("103"); assert.equal(await page.textContent("#subtitles"), "ST : EN");
  await s.slide(300); await s.until("saut", async () => (await s.seconds()) > 430); await s.heard("après le saut"); await shown();
  await page.reload(); await page.click("text=/Reprendre l'épisode 103 à/"); await s.heard("reprise"); await shown();
  assert.match(await page.textContent("#subtitle"), /^103_EN/);
  await pick("Aucun"); assert.equal(await page.textContent("#subtitle"), "");
  const j = await s.journal();
  assert.match(j, /sous-titres : FR pour 2, EN pour 2, JA pour 1 épisodes sur 6 ; sur le DVD : FR \(DVD\), EN \(DVD\)/); assert.ok(!/DBZ_10|n° \d/.test(j), "ni nom ni texte au journal");
  assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []);
  await s.close();
});

test("FEAT-072 A5 : sous-titres affichés, 3 × 25 s sans image perdue ; fichiers lents, démarrage inchangé", { skip, timeout: 200_000 }, async () => {
  const starts: number[][] = [];
  for (const slowSubs of [false, true]) {
    const s = await session({ mbit: 40, slowSubs }), { page } = s;
    await page.evaluate(() => localStorage.setItem("lmp.subtitles", '"fr"'));
    for (let k = 0; k < 5; k++) { await s.start(/Épisode 103/); await s.heard("103"); await s.tap("quit"); }
    starts.push([...(await s.journal()).matchAll(/démarrage en (\d+) ms/g)].map((m) => Number(m[1])).sort((a, b) => a - b));
    if (!slowSubs) {
      for (let k = 0; k < 3; k++) {
        await s.start(/Épisode 103/); await s.heard("103"); await s.until("25 s", async () => (await s.seconds()) >= 25, 60_000);
        assert.equal(await page.textContent("#subtitles"), "ST : FR"); await s.tap("quit");
      }
      const runs = [...(await s.journal()).matchAll(/BILAN.*?(\d+) perdues.*méd ([\d.]+)/g)].slice(-3).map((m) => [Number(m[1]), Number(m[2])]);
      console.log(`A5 : images perdues et écart médian par passage ${JSON.stringify(runs)}`);
      assert.equal(runs.length, 3); assert.ok(runs.every(([lost, med]) => lost === 0 && med! <= 15));
    }
    assert.deepEqual(s.errors, []); await s.close();
  }
  console.log(`A5 : démarrages ${starts[0]} ms ; fichiers lents ${starts[1]} ms`);
  assert.ok(starts[1]![2]! - starts[0]![2]! <= 300);
});

test("FEAT-073 A3 : VF, JP TV et DVD, au même endroit, chacun avec son vrai son, sous-titres calés", { skip, timeout: 170_000 }, async () => {
  const s = await session({ mbit: 25, jp: true, probe: true }), { page } = s, all = ["VF", "JP TV", "Japonais (DVD)"];
  assert.equal(await page.locator("#episodes .go").first().textContent(), "Épisode 103 · VF · JP TV · Japonais (DVD) · ST FR, EN, JA");
  await page.evaluate(() => localStorage.setItem("lmp.subtitles", '"fr"'));
  await s.start(/Épisode 103/); await s.heard("VF");
  await s.tap("track"); assert.deepEqual(await page.locator("#panel button").allTextContents(), all);
  assert.deepEqual(await page.locator("#panel button[aria-pressed=true]").allTextContents(), ["VF"]);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-pistes.png") });
  const clips: { name: string; at: number; clip: number[] }[] = [];
  const listen = async (name: string) => {
    await s.heard(name); await page.waitForTimeout(3_000);
    await s.until("voix", async () => (await s.loud()) > 0.02, 30_000);                 // un passage assez fort pour être reconnu
    const [left, right] = await s.clip(); clips.push({ name, at: await s.seconds(), clip: left! });
    if (name !== "Japonais (DVD)") assert.deepEqual(left, right, "mono : le même son des deux côtés");
  };
  const change = async (name: string) => {
    const at = await s.seconds(), t = Date.now(); await s.track(name);
    assert.equal(await page.textContent("#track"), `Piste : ${name}`); assert.ok(await page.isHidden("#panel"));
    await listen(name);
    const now = await s.seconds(); assert.ok(now >= at - 1 && now <= at + (Date.now() - t) / 1000 + 1, `${name} : ${at} puis ${now}`);
  };
  await s.slide(404); await s.until("saut", async () => (await s.seconds()) >= 595); await listen("VF");
  for (const name of ["JP TV", "Japonais (DVD)", "VF"]) await change(name);
  await change("JP TV"); await s.slide(674); await s.until("saut", async () => (await s.seconds()) >= 995); await listen("JP TV");
  for (const name of ["Japonais (DVD)", "JP TV"]) await change(name);
  await page.waitForTimeout(8_000);
  const images = await page.evaluate(() => (globalThis as any).images) as [number, string, string][];
  await s.tap("quit"); const j = await s.journal(); assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []); await s.close();
  // le son entendu est celui de la piste choisie, pas celui d'une autre
  const pcm = (f: string) => { const b = execFileSync("flac", ["-d", "-c", "-s", "--force-raw-format", "--endian=little", "--sign=signed", f], { maxBuffer: 1 << 30 }); return new Int16Array(b.buffer, b.byteOffset, b.length / 2); };
  const vf = pcm(flac), jp = pcm(jptv), found = clips.map((c) => [c.name, likeness(c.clip, vf, c.at), likeness(c.clip, jp, c.at)] as const);
  console.log(`A3 : ressemblance à la VF, à la JP TV : ${found.map(([n, a, b]) => `${n} ${a.toFixed(3)} ${b.toFixed(3)}`).join(" ; ")}`);
  for (const [name, a, b] of found) {
    if (name === "VF") assert.ok(a > 0.99); if (name === "JP TV") assert.ok(b > 0.99);
    if (name === "Japonais (DVD)") assert.ok(a < 0.99 && b < 0.99);
  }
  assert.ok(found.some(([n, , b]) => n === "VF" && b < 0.9) && found.some(([n, a]) => n === "JP TV" && a < 0.9), "passages qui distinguent les pistes");
  // sous-titres : texte de l'instant de l'image, à la demi-image près
  const jpMap = new TimeMap(JP_STEPS); let wrong = 0, seen = 0;
  for (const [pts, text, label] of images.slice(images.findIndex(([, t]) => t !== ""))) {
    const at = (label === "Piste : JP TV" ? jpMap.toVideo(pts) : pts) / 90;
    seen++; if (text !== said(at, "103_FR") && text !== said(at + 25, "103_FR")) wrong++;
  }
  const starts = [...j.matchAll(/démarrage en (\d+) ms/g)].map((m) => Number(m[1])), swaps = [2, 3, 4, 5, 7, 8].map((i) => starts[i]!).sort((a, b) => a - b), [, med] = /BILAN.*méd ([\d.]+)/.exec(j)!;
  console.log(`A3 : ${seen} images, ${wrong} textes faux ; changements de piste ${swaps} ms ; écart image/son médian ${med} ms`);
  assert.equal(starts.length, 9); assert.equal(wrong, 0); assert.ok(seen > 500); assert.ok(swaps[3]! <= 3_000); assert.ok(Number(med) <= 15);
  assert.ok(!/ERREUR|R2J|DBZ 10|DB103/.test(j), j); assert.match(j, /VF : 2 FLAC sur 6, 1 calés par un catalogue ; JP TV : 2 FLAC sur 6, 1 calés/);
});

test("FEAT-073 A4, A8 : JP TV gardée, absente, illisible ; stéréo", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 60, jp: true }), { page } = s, now = () => page.textContent("#track") as Promise<string>;
  await s.start(/Épisode 103/); await s.heard("103"); await s.track("JP TV"); await s.heard("JP TV");
  await s.slide(100); await s.until("saut", async () => (await s.seconds()) >= 147); await s.heard("JP TV après le saut");
  await page.reload(); await page.click("text=/Reprendre l'épisode 103 à/"); await s.heard("reprise"); assert.equal(await now(), "Piste : JP TV");
  await s.slide(998); await s.until("104 lancé seul", async () => (await page.textContent("#title")) === "Épisode 104", 40_000); await s.heard("104"); assert.equal(await now(), "Piste : JP TV");
  await page.waitForTimeout(1_500);
  // 4096 échantillons à 48 kHz : 440 Hz et 660 Hz font 75 et 113 passages par zéro
  const [left, right] = (await s.clip()).map((c) => c.filter((x, i) => i > 0 && x >= 0 !== c[i - 1]! >= 0).length);
  assert.ok(Math.abs(left! - 75) <= 1 && Math.abs(right! - 113) <= 1, `stéréo : ${left} et ${right} passages`);
  await s.slide(998); await s.until("105 lancé seul", async () => (await page.textContent("#title")) === "Épisode 105", 40_000); await s.heard("105");
  assert.equal(await now(), "Piste : Japonais (DVD)"); assert.equal(await page.evaluate(() => localStorage.getItem("lmp.track")), '"jp_broadcast_tv"', "préférence gardée");
  await s.tap("quit"); await s.start(/Épisode 103/); await s.heard("103"); assert.equal(await now(), "Piste : JP TV");
  // les deux panneaux se remplacent
  await s.tap("track"); await s.tap("subtitles"); assert.match(await page.textContent("#panel"), /Aucun/); await s.tap("track"); assert.match(await page.textContent("#panel"), /JP TV/); await s.tap("track"); assert.ok(await page.isHidden("#panel"));
  assert.deepEqual(s.errors, []); await s.close();
  const b = await session({ mbit: 60, jp: true, brokenJp: true });
  await b.start(/Épisode 103/); await b.heard("VF"); await b.track("JP TV");
  await b.until("JP TV illisible annoncée", async () => /JP TV : .*pas un FLAC/.test(await b.page.textContent("#message")));
  assert.deepEqual(await b.page.locator("#message button").allTextContents(), ["Écouter : VF", "Écouter : Japonais (DVD)", "Réessayer"]);
  if (process.env.SHOT) await b.page.screenshot({ path: process.env.SHOT.replace(".png", "-illisible.png") });
  await b.page.click("text=Écouter : VF"); await b.heard("VF après la panne"); assert.equal(await b.page.textContent("#track"), "Piste : VF");
  assert.deepEqual(b.errors, []); await b.close();
});

test("FEAT-073 A5 : JP TV, 3 × 25 s sans image perdue", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 40, jp: true }), { page } = s;
  await page.evaluate(() => localStorage.setItem("lmp.track", '"jp_broadcast_tv"'));
  for (let k = 0; k < 3; k++) {
    await s.start(/Épisode 103/); await s.heard("103"); await s.until("25 s", async () => (await s.seconds()) >= 25, 60_000);
    assert.equal(await page.textContent("#track"), "Piste : JP TV"); await s.tap("quit");
  }
  const runs = [...(await s.journal()).matchAll(/BILAN.*?(\d+) perdues.*méd ([\d.]+)/g)].map((m) => [Number(m[1]), Number(m[2])]);
  console.log(`A5 : JP TV, images perdues et écart médian par passage ${JSON.stringify(runs)}`);
  assert.equal(runs.length, 3); assert.ok(runs.every(([lost, med]) => lost === 0 && med! <= 15)); assert.deepEqual(s.errors, []);
  await s.close();
});
