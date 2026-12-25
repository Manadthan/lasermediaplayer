/** FEAT-070 A4 et S4 — la page construite, dans Chromium, contre un faux Drive qui sert le vrai ISO. Ne prouve rien sur Safari. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { open, type FileHandle } from "node:fs/promises";
import { createServer, type Server } from "node:http";
import { createRequire } from "node:module";
import { after, before, test, afterEach } from "node:test";

const iso = process.env.LIGHT_ISO ?? "", flac = process.env.LIGHT_FLAC ?? "", dist = new URL("../dist/", import.meta.url);
let chromium: any;
try { chromium = createRequire(process.env.PLAYWRIGHT_FROM ?? import.meta.url)("playwright").chromium; } catch { /* absent */ }
const skip = !existsSync(iso) || !existsSync(flac) ? "ISO ou FLAC absent" : !existsSync(new URL("index.html", dist)) ? "page non construite" : !chromium ? "Playwright absent" : false;
const TYPES: Record<string, string> = { html: "text/html", js: "text/javascript", css: "text/css", wasm: "application/wasm", png: "image/png", webmanifest: "application/manifest+json", txt: "text/plain" };
/** Catalogue d'essai rangé sur Drive : une VF calée de l'épisode 104. */
const CATALOG = JSON.stringify({ schema_version: 1, discs: [{ volume_id: "DBZ_VOL_18", episodes: [{ episode: 104, dvd_title: 4, external_audio_tracks: [{ id: "fr_vf", label: "x", lang: "fr", audio_file: "DBZ_104_FR_essai.flac", offset_ms: -50, segment_offsets: [{ from_video_ms: 60000, offset_ms: -80 }] }] }] }] });
let server: Server, browser: any, file: FileHandle, voice: FileHandle, size = 0, voiceSize = 0, base = "";

before(async () => {
  if (skip) return;
  file = await open(iso); size = (await file.stat()).size;
  voice = await open(flac); voiceSize = (await voice.stat()).size;
  server = createServer((q, r) => {
    const name = new URL(q.url!, "http://x").pathname.replace("/p/", "") || "index.html", f = new URL(name, dist);
    if (!existsSync(f)) { r.writeHead(404).end(); return; }
    r.writeHead(200, { "content-type": TYPES[name.split(".").at(-1)!] ?? "text/plain" }).end(readFileSync(f));
  }).listen(0, "127.0.0.1");
  await new Promise((ok) => server.once("listening", ok));
  base = `http://localhost:${(server.address() as { port: number }).port}/p/`;
  browser = await chromium.launch({ args: ["--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--autoplay-policy=user-gesture-required"] });
});
after(async () => { await browser?.close(); server?.close(); await file?.close(); await voice?.close(); });

/** Page connectée à un faux Google : [net] règle le débit (Mbit/s), l'expiration et la panne. */
async function session(net: { mbit: number; expired?: boolean; down?: boolean; mute?: boolean; garbage?: boolean; broken?: boolean }) {
  const context = await browser.newContext({ viewport: { width: 844, height: 390 } }), page = await context.newPage();
  const errors: string[] = [], outside: string[] = [], names: Record<string, [string, number][]> = {
    ".iso": [["DBGT_01 essai.iso", 5e9], ["DRAGONBALL_Z_42.iso", 5e9], ["DBZ_VOL_18.iso", size]], ".flac": net.mute ? [] : [["DBZ_103_FR_essai.flac", voiceSize], ["DBZ_104_FR_essai.flac", voiceSize]],
    "catalog.json": [["ESSAI.catalog.json", CATALOG.length]],
  }, ids: Record<string, string> = { ".iso": "f", ".flac": "s", "catalog.json": "c" };
  const files = (q: string) => { const k = Object.keys(names).find((x) => q.includes(`'${x}'`))!; return names[k]!.map(([name, n], i) => ({ id: `${ids[k]}${i + 1}`, name, size: String(n) })); };
  let logins = 0, line = Promise.resolve();
  // écoute ce qui part vers le haut-parleur, sans rien changer
  await page.addInitScript(() => {
    const connect = AudioNode.prototype.connect as (this: AudioNode, ...a: unknown[]) => unknown;
    (AudioNode.prototype as { connect: unknown }).connect = function (this: AudioNode, ...a: unknown[]) {
      if (a[0] === this.context.destination) { const n = this.context.createAnalyser(); (globalThis as Record<string, unknown>).ear = n; connect.call(this, n); }
      return connect.apply(this, a);
    };
  });
  page.on("pageerror", (e: Error) => errors.push(e.message));
  page.on("console", (m: any) => { if (/Content Security Policy|Refused/.test(m.text())) errors.push(m.text()); });
  await context.route((u: URL) => u.hostname !== "localhost", async (route: any) => {
    const u = new URL(route.request().url()), h = { "access-control-allow-origin": "*" };
    if (u.hostname === "accounts.google.com") {
      logins++; net.expired = false;
      const q = u.searchParams, back = `${q.get("redirect_uri")}#state=${q.get("state")}&access_token=JETON${logins}&expires_in=3599&scope=${encodeURIComponent(q.get("scope")!)}`;
      return route.fulfill({ status: 200, contentType: "text/html", body: `<script>location.replace(${JSON.stringify(back)})</script>` });
    }
    if (u.hostname !== "www.googleapis.com") { outside.push(u.href); return route.abort(); }
    if (net.down) return route.abort();
    if (net.expired || !/^Bearer JETON/.test(route.request().headers().authorization ?? "")) return route.fulfill({ status: 401, headers: h, body: "{}" });
    if (u.searchParams.get("alt") !== "media") return route.fulfill({ status: 200, headers: h, json: { files: files(u.searchParams.get("q")!) } });
    if (u.pathname.endsWith("/c1")) return route.fulfill({ status: 206, headers: h, body: CATALOG });
    const [, a, b] = /bytes=(\d+)-(\d+)/.exec(route.request().headers().range)!, n = Number(b) - Number(a) + 1, body = Buffer.alloc(n);
    const flac = /\/s\d$/.test(u.pathname);
    if (!net.garbage && !(net.broken && flac)) await (flac ? voice : file).read(body, 0, n, Number(a));
    const mine = line.then(() => new Promise<void>((ok) => setTimeout(ok, (n * 8) / net.mbit / 1000)));   // une seule ligne partagée
    line = mine; await mine; await new Promise((ok) => setTimeout(ok, 80));
    return route.fulfill({ status: 206, headers: h, body }).catch(() => {});
  });
  await page.goto(base);
  await page.fill("#client", "123-abc.apps.googleusercontent.com");
  await page.click("#signin");
  await page.click("text=/Vol. 18 · épisodes 103 à 108/");
  const journal = () => page.evaluate(() => { dispatchEvent(new Event("pagehide")); return localStorage.getItem("lmp.journal") ?? ""; }) as Promise<string>;
  const seconds = async () => { const [m, s] = (await page.textContent("#time")).split(":").map(Number); return m * 60 + s; };
  const until = async (what: string, ok: () => Promise<boolean>, ms = 20_000) => { for (const t = Date.now(); !(await ok()); await page.waitForTimeout(100)) assert.ok(Date.now() - t < ms, `${what}\n${await journal()}`); };
  const loud = () => page.evaluate(() => { const n = (globalThis as Record<string, unknown>).ear as AnalyserNode | undefined; if (!n) return 0; const b = new Float32Array(n.fftSize); n.getFloatTimeDomainData(b); return Math.sqrt(b.reduce((x, y) => x + y * y, 0) / b.length); }) as Promise<number>;
  const wake = () => page.mouse.click(420, 270);
  const tap = (id: string) => page.evaluate((x: string) => document.getElementById(x)!.click(), id) as Promise<void>;
  const slide = (to: number) => page.evaluate((v: number) => { const e = document.getElementById("seek") as HTMLInputElement; e.value = String(v); e.oninput!(new Event("input")); e.onchange!(new Event("change")); }, to) as Promise<void>;
  /** Lecture en cours, avec du son. */
  const heard = async (what: string) => until(what, async () => (await page.isHidden("#message")) && (await loud()) > 0.0005, 30_000);
  return { page, errors, outside, journal, seconds, until, wake, loud, tap, slide, heard, logins: () => logins, close: () => context.close() };
}

/** Une page laissée ouverte par un échec fausserait les mesures des tests suivants. */
afterEach(async () => { for (const c of browser?.contexts() ?? []) await c.close(); });

/** S4 : le filtre change pendant la lecture, sans couper le son ni relancer la lecture, et l'image change vraiment. */
async function filterDuringPlayback({ page, until, seconds, loud, wake, journal }: Awaited<ReturnType<typeof session>>) {
  const caption = () => page.textContent("#profile") as Promise<string>, tap = () => page.evaluate(() => document.getElementById("profile")!.click());
  assert.equal(await caption(), "Filtre : Puriste");
  const from = await seconds(), levels: number[] = [];
  for (const name of ["Anime 90s", "Puriste", "Anime 90s"]) {
    await wake(); await tap();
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

test("fichier qui n'est pas un DVD : message clair", { skip, timeout: 30_000 }, async () => {
  const s = await session({ mbit: 100, garbage: true });
  await s.until("message", async () => /pas un ISO de DVD/.test(await s.page.textContent("#notice")));
  assert.deepEqual(s.errors, []);
  await s.close();
});

test("FEAT-071 : accueil rangé ; piste changée dans les deux sens, au même endroit, et gardée", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 40 }), { page } = s;
  await page.click("#back");
  assert.deepEqual(await page.locator("#iso-list button").allTextContents(), ["Vol. 18 · épisodes 103 à 108", "Vol. 42 · épisodes 244 à 249"]);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-accueil.png") });
  assert.equal(await page.textContent("#others-count"), "Pas encore lisibles ici (1)"); assert.equal(await page.locator("#others button").count(), 0);
  await page.click("text=/Vol. 18/");
  await page.click("text=Épisode 103 · VF · Japonais (DVD)");
  await s.heard("VF"); await s.slide(400); await s.until("saut", async () => (await s.seconds()) > 500); await s.heard("VF après le saut");
  for (const name of ["Japonais (DVD)", "VF", "Japonais (DVD)"]) {
    const at = await s.seconds(), t = Date.now();
    await s.tap("track"); assert.equal(await page.textContent("#track"), `Piste : ${name}`);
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
  assert.equal(saved.track, "dvd");
  await page.reload();
  await page.click("text=/Reprendre l'épisode 103 à/"); await s.heard("reprise en japonais");
  assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)"); assert.ok(Math.abs((await s.seconds()) - saved.position / 90_000) <= 4);
  await s.tap("quit"); await page.click("text=/Épisode 105/"); await s.heard("épisode 105"); assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)");
  assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []);
  await s.close();
});

test("FEAT-071 : épisode suivant, seul puis annulé, accès expiré pendant l'attente ; fin du volume", { skip, timeout: 120_000 }, async () => {
  const s = await session({ mbit: 60 }), { page } = s;
  const wait = async (n: number) => s.until(`carte de l'épisode ${n}`, async () => new RegExp(`Épisode ${n} dans \\d s`).test(await page.textContent("#message")), 30_000);
  await page.click("text=/Épisode 103/"); await s.heard("103"); await s.tap("track"); await s.heard("103 en japonais");
  await s.slide(998); await wait(104);
  if (process.env.SHOT) await page.screenshot({ path: process.env.SHOT.replace(".png", "-suivant.png") });
  await s.until("104 lancé seul", async () => (await page.textContent("#title")) === "Épisode 104"); await s.heard("104");
  assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)"); assert.ok((await s.seconds()) < 20);
  await s.tap("track"); await s.heard("104 en VF");                                     // VF calée par le catalogue de Drive
  await s.slide(998); await wait(105);
  await page.evaluate(() => { const t = Date.now; Date.now = () => t() + 2 * 3_600_000; });             // l'accès expire pendant l'attente
  await s.until("accès expiré annoncé", async () => /expiré/.test(await page.textContent("#message")));
  await page.click("text=Se reconnecter");
  await page.click("text=/Reprendre l'épisode 105 à 0:00/"); await s.heard("105");
  assert.equal(await page.textContent("#track"), "Piste : Japonais (DVD)");              // pas de VF pour le 105 : jamais muet
  await s.slide(998); await wait(106); await page.click("text=Annuler");
  assert.ok(await page.isVisible("#disc")); assert.ok(await page.isHidden("#player"));
  await page.click("text=/Épisode 108/"); await s.heard("108"); await s.slide(998);
  await s.until("retour à la liste", async () => (await page.isHidden("#player")) && (await page.isVisible("#disc")), 30_000);
  const j = await s.journal();
  assert.match(j, /LECTURE épisode 104 depuis 0:00, piste Japonais/); assert.match(j, /enchaînement annulé/); assert.match(j, /catalogues : 2 \(1 de Drive\)/); assert.match(j, /VF : 2 FLAC sur 6, 1 calés/);
  assert.deepEqual(s.errors, []);
  await s.close();
});

test("FEAT-071 : sans VF, japonais direct ; VF illisible, le japonais est proposé", { skip, timeout: 60_000 }, async () => {
  const [m, b] = await Promise.all([session({ mbit: 40, mute: true }), session({ mbit: 40, broken: true })]);
  await m.page.click("text=/Épisode 103 · Japonais/"); await m.heard("japonais direct");
  assert.equal(await m.page.textContent("#track"), "Piste : Japonais (DVD)");
  await m.tap("track"); assert.match(await m.page.textContent("#caption"), /Pas de VF/);
  await m.close();
  await b.page.click("text=/Épisode 103/");
  await b.until("VF illisible annoncée", async () => /pas un FLAC/.test(await b.page.textContent("#message")));
  await b.page.click("text=Écouter : Japonais (DVD)"); await b.heard("japonais après la panne");
  assert.deepEqual([...m.errors, ...b.errors], []);
  await b.close();
});
