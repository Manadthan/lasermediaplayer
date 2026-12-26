/** FEAT-070 A4 et S4 — la page construite, dans Chromium, contre un faux Drive qui sert le vrai ISO. Ne prouve rien sur Safari. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { open, type FileHandle } from "node:fs/promises";
import { createServer, type Server } from "node:http";
import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { createRequire } from "node:module";
import { TimeMap } from "../src/core/timemap.ts";
import { after, before, test, afterEach } from "node:test";

const iso = process.env.LIGHT_ISO ?? "", flac = process.env.LIGHT_FLAC ?? "", jptv = process.env.LIGHT_JP ?? "", dist = new URL("../dist/", import.meta.url);
let chromium: any;
try { chromium = createRequire(process.env.PLAYWRIGHT_FROM ?? import.meta.url)("playwright").chromium; } catch { /* absent */ }
const skip = !existsSync(iso) || !existsSync(flac) ? "ISO ou FLAC absent" : !existsSync(jptv) ? "JP TV absente" : !existsSync(new URL("index.html", dist)) ? "page non construite" : !chromium ? "Playwright absent" : false;
const TYPES: Record<string, string> = { html: "text/html", js: "text/javascript", css: "text/css", wasm: "application/wasm", png: "image/png", webmanifest: "application/manifest+json", txt: "text/plain" };
const STEPS: [number, number][] = [[0, -50], [60_000, -80], [600_000, 120], [1_000_000, -40]];
const JP_STEPS: [number, number][] = [[0, -30], [60_000, -164], [600_000, -120], [1_000_000, -210]];
/** Catalogue d'essai rangé sur Drive : une JP TV calée de l'épisode 103, une VF calée de l'épisode 104. */
const CATALOG = JSON.stringify({ schema_version: 1, discs: [{ volume_id: "DBZ_VOL_18", episodes: [
  { episode: 103, dvd_title: 3, external_audio_tracks: [{ id: "jp_broadcast_tv", label: "x", lang: "ja", audio_file: "DBZ 103 - Fuji - R2J essai.flac", offset_ms: -30, segment_offsets: JP_STEPS.slice(1).map(([from_video_ms, offset_ms]) => ({ from_video_ms, offset_ms })) }] },
  { episode: 104, dvd_title: 4, external_audio_tracks: [{ id: "fr_vf", label: "x", lang: "fr", audio_file: "DBZ_104_FR_essai.flac", offset_ms: -50, segment_offsets: STEPS.slice(1).map(([from_video_ms, offset_ms]) => ({ from_video_ms, offset_ms })) }] }] }] });
/** Sous-titres inventés : une réplique par période de 2 s, de 0,3 à 1,3 s. */
const SUBS = ["DBZ_103_FR.srt", "DBZ_103_EN.srt", "DBZ_103_JA.srt", "DBZ_104_FR.srt", "DBZ_104_EN.srt"];
const said = (ms: number, what: string) => (ms % 2000 >= 300 && ms % 2000 < 1300 ? `${what} n° ${Math.floor(ms / 2000)}` : "");
const stamp = (ms: number) => `00:${String(Math.floor(ms / 60_000)).padStart(2, "0")}:${String(Math.floor(ms / 1000) % 60).padStart(2, "0")},${String(ms % 1000).padStart(3, "0")}`;
const srt = (name: string) => Array.from({ length: 740 }, (_, k) => `${k + 1}\n${stamp(k * 2000 + 300)} --> ${stamp(k * 2000 + 1300)}\n${said(k * 2000 + 300, name.includes("JA") ? "a < b &lt;b&gt;" : name.slice(4, 10))}\n`).join("\n");
let server: Server, browser: any, file: FileHandle, voice: FileHandle, size = 0, voiceSize = 0, base = "";
let japan: FileHandle, japanSize = 0, stereo: FileHandle, stereoSize = 0, made = "";

before(async () => {
  if (skip) return;
  file = await open(iso); size = (await file.stat()).size;
  voice = await open(flac); voiceSize = (await voice.stat()).size;
  japan = await open(jptv); japanSize = (await japan.stat()).size;
  // stéréo inventée : 440 Hz à gauche, 660 Hz à droite
  made = mkdtempSync(`${tmpdir()}/light-web-`);
  execFileSync("ffmpeg", ["-v", "error", "-f", "lavfi", "-i", "aevalsrc=0.3*sin(2*PI*440*t)|0.3*sin(2*PI*660*t):s=48000:d=1478", "-c:a", "pcm_s16le", `${made}/s.wav`]);
  execFileSync("flac", ["-s", "-S", "10s", "-o", `${made}/s.flac`, `${made}/s.wav`]); rmSync(`${made}/s.wav`);
  stereo = await open(`${made}/s.flac`); stereoSize = (await stereo.stat()).size;
  server = createServer((q, r) => {
    const name = new URL(q.url!, "http://x").pathname.replace("/p/", "") || "index.html", f = new URL(name, dist);
    if (!existsSync(f)) { r.writeHead(404).end(); return; }
    r.writeHead(200, { "content-type": TYPES[name.split(".").at(-1)!] ?? "text/plain" }).end(readFileSync(f));
  }).listen(0, "127.0.0.1");
  await new Promise((ok) => server.once("listening", ok));
  base = `http://localhost:${(server.address() as { port: number }).port}/p/`;
  browser = await chromium.launch({ args: ["--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--autoplay-policy=user-gesture-required"] });
});
after(async () => { await browser?.close(); server?.close(); await file?.close(); await voice?.close(); await japan?.close(); await stereo?.close(); if (made) rmSync(made, { recursive: true }); });

/** Page connectée à un faux Google : [net] règle le débit (Mbit/s), l'expiration et la panne. */
async function session(net: { mbit: number; expired?: boolean; down?: boolean; mute?: boolean; garbage?: boolean; broken?: boolean; slowSubs?: boolean; badSubs?: boolean; dvdSubs?: boolean; probe?: boolean; jp?: boolean; brokenJp?: boolean }) {
  const context = await browser.newContext({ viewport: { width: 844, height: 390 } }), page = await context.newPage();
  const errors: string[] = [], outside: string[] = [], names: Record<string, [string, number][]> = {
    ".iso": [["DBGT_01 essai.iso", 5e9], ["DRAGONBALL_Z_42.iso", 5e9], ["DBZ_VOL_18.iso", size]], ".flac": [...(net.mute ? [] : [["DBZ_103_FR_essai.flac", voiceSize], ["DBZ_104_FR_essai.flac", voiceSize]]),
      ...(net.jp ? [["DBZ 103 - Fuji - R2J essai.flac", japanSize], ["DBZ 104 - Tokai - R2J essai.flac", stereoSize], ["DB103 - R2J essai.flac", 5], ["DBGT 105 - R2J essai.flac", 5]] : [])] as [string, number][],
    "catalog.json": [["ESSAI.catalog.json", CATALOG.length]], ".srt": SUBS.map((n) => [n, Buffer.byteLength(srt(n))]), ".vtt": [],
  }, ids: Record<string, string> = { ".iso": "f", ".flac": "s", "catalog.json": "c", ".srt": "t" };
  const files = (q: string) => { const k = Object.keys(names).find((x) => q.includes(`'${x}'`))!; return names[k]!.map(([name, n], i) => ({ id: `${ids[k]}${i + 1}`, name, size: String(n) })); };
  let logins = 0, line = Promise.resolve();
  // écoute ce qui part vers le haut-parleur, sans rien changer
  await page.addInitScript(() => {
    const connect = AudioNode.prototype.connect as (this: AudioNode, ...a: unknown[]) => unknown;
    (AudioNode.prototype as { connect: unknown }).connect = function (this: AudioNode, ...a: unknown[]) {
      if (a[0] === this.context.destination) { const n = this.context.createAnalyser(); (globalThis as Record<string, unknown>).ear = n; connect.call(this, n);
        const cut = this.context.createChannelSplitter(2); connect.call(this, cut);
        (globalThis as Record<string, unknown>).ears = [0, 1].map((c) => { const e = this.context.createAnalyser(); e.fftSize = 8192; connect.call(cut, e, c); return e; }); }
      return connect.apply(this, a);
    };
  });
  // relève chaque image envoyée à WebGL (son instant, tel que le fil de lecture l'a donné) et le texte montré avec elle
  if (net.probe) await page.addInitScript(() => {
    const g = globalThis as any, of = new WeakMap<ArrayBuffer, number>(), W = Worker, gl = WebGL2RenderingContext.prototype as any, up = gl.texSubImage2D;
    g.images = [];
    g.Worker = class extends W { constructor(u: string) { super(u); this.addEventListener("message", (e) => { if (e.data.type === "frame") of.set(e.data.frame.buffer, e.data.frame.pts); }); } };
    let last = NaN;
    gl.texSubImage2D = function (...a: any[]) {
      const pts = of.get(a.at(-2)?.buffer);
      if (pts !== undefined && pts !== last) { last = pts; queueMicrotask(() => g.images.push([pts, document.getElementById("subtitle")!.textContent, document.getElementById("track")!.textContent])); }
      return up.apply(this, a);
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
    if (/\/t\d$/.test(u.pathname)) {
      if (net.slowSubs) await new Promise((ok) => setTimeout(ok, 5_000));
      const name = SUBS[Number(u.pathname.at(-1)) - 1]!;
      return route.fulfill({ status: 206, headers: h, body: net.badSubs && name.includes("104_EN") ? "x".repeat(Buffer.byteLength(srt(name))) : srt(name) }).catch(() => {});
    }
    const [, a, b] = /bytes=(\d+)-(\d+)/.exec(route.request().headers().range)!, n = Number(b) - Number(a) + 1, body = Buffer.alloc(n);
    const flac = /\/s(\d)$/.exec(u.pathname), name = flac ? names[".flac"]![Number(flac[1]) - 1]![0] : "";
    if (!net.garbage && !(net.broken && flac) && !(net.brokenJp && /R2J/.test(name))) await (!flac ? file : !/R2J/.test(name) ? voice : /104/.test(name) ? stereo : japan).read(body, 0, n, Number(a));
    if (net.dvdSubs) for (let o = body.indexOf("DVDVIDEO-VTS"); o >= 0; o = body.indexOf("DVDVIDEO-VTS", o + 1)) if (o + 0x262 <= n) Buffer.from([0, 2, 1, 0, 0x66, 0x72, 0, 0, 1, 0, 0x65, 0x6e, 0, 0]).copy(body, o + 0x254);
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
  /** Choisit la piste dans le panneau. */
  const track = async (name: string) => { if (await page.isHidden("#panel")) await tap("track"); await page.evaluate((n: string) => [...document.querySelectorAll<HTMLElement>("#panel button")].find((b) => b.textContent === n)!.click(), name); };
  /** Son envoyé au haut-parleur, à gauche et à droite. */
  const clip = () => page.evaluate(() => {
    const read = (c: number) => { const b = new Float32Array(4096); ((globalThis as Record<string, unknown>).ears as AnalyserNode[])[c]!.getFloatTimeDomainData(b); return [...b]; };
    for (;;) { const l = read(0), r = read(1); if (String(l) === String(read(0))) return [l, r]; }                    // le fil audio n'a pas avancé entre les deux
  }) as Promise<number[][]>;
  /** Lecture en cours, avec du son. */
  const heard = async (what: string) => until(what, async () => (await page.isHidden("#message")) && (await loud()) > 0.0005, 30_000);
  return { page, errors, outside, journal, seconds, until, wake, loud, tap, slide, heard, track, clip, logins: () => logins, close: () => context.close() };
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
  await page.click("text=/Épisode 103/"); await s.heard("103"); await s.track("Japonais (DVD)"); await s.heard("103 en japonais");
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
  await m.tap("track"); assert.equal(await m.page.textContent("#panel"), "Japonais (DVD)Pas d'autre piste pour cet épisode.");
  await m.close();
  await b.page.click("text=/Épisode 103/");
  await b.until("VF illisible annoncée", async () => /pas un FLAC/.test(await b.page.textContent("#message")));
  await b.page.click("text=Écouter : Japonais (DVD)"); await b.heard("japonais après la panne");
  assert.deepEqual([...m.errors, ...b.errors], []);
  await b.close();
});

test("FEAT-072 A3 : sous-titres calés sur l'image, en VF à 4 paliers puis en japonais, avant et après 3 sauts", { skip, timeout: 150_000 }, async () => {
  const s = await session({ mbit: 60, probe: true }), { page } = s, map = new TimeMap(STEPS);
  await page.click("text=/Épisode 104 .* ST FR EN$/"); await s.heard("104");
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
  await page.waitForSelector("#episodes button");
  const labels = await page.locator("#episodes button").allTextContents();
  assert.deepEqual([labels[0], labels[2]], ["Épisode 103 · VF · Japonais (DVD) · ST FR EN JA", "Épisode 105 · Japonais (DVD)"]);
  assert.ok(await page.isVisible("#disc-note"));
  await page.click("text=/Épisode 103/"); await s.heard("103");
  // en pause sur une réplique : le choix s'affiche tout de suite, comme du texte
  await s.until("4 s", async () => (await s.seconds()) >= 4);
  await pick("JA"); await shown(); assert.match(await page.textContent("#subtitle"), /^a < b &lt;b&gt; n° \d+$/); assert.equal(await page.locator("#subtitle *").count(), 0);
  await s.tap("toggle"); const held = await page.textContent("#subtitle"); await page.waitForTimeout(700); assert.equal(await page.textContent("#subtitle"), held, "pause");
  await s.tap("subtitles"); assert.match(await page.textContent("#panel"), /FR.*EN.*JA.*Aucun.*Petite.*Moyenne.*Grande.*Sur le DVD : FR, EN \(pas encore lisible ici\)/);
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
  assert.equal(await page.textContent("#subtitles"), "ST : Aucun");
  await s.tap("subtitles"); assert.deepEqual(await page.locator("#panel div:first-child button").allTextContents(), ["FR", "Aucun"]); await s.tap("subtitles");
  await s.tap("quit"); await page.click("text=/Épisode 105/"); await s.heard("105");     // aucun sous-titre
  await s.tap("subtitles"); assert.match(await page.textContent("#panel"), /^Aucun sous-titre pour cet épisode\./);
  await s.tap("quit"); await page.click("text=/Épisode 103/"); await s.heard("103"); assert.equal(await page.textContent("#subtitles"), "ST : EN");
  await s.slide(300); await s.until("saut", async () => (await s.seconds()) > 430); await s.heard("après le saut"); await shown();
  await page.reload(); await page.click("text=/Reprendre l'épisode 103 à/"); await s.heard("reprise"); await shown();
  assert.match(await page.textContent("#subtitle"), /^103_EN/);
  await pick("Aucun"); assert.equal(await page.textContent("#subtitle"), "");
  const j = await s.journal();
  assert.match(j, /sous-titres : FR pour 2, EN pour 2, JA pour 1 épisodes sur 6 ; déclarés par le DVD : FR, EN/); assert.ok(!/DBZ_10|n° \d/.test(j), "ni nom ni texte au journal");
  assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []);
  await s.close();
});

test("FEAT-072 A5 : sous-titres affichés, 3 × 25 s sans image perdue ; fichiers lents, démarrage inchangé", { skip, timeout: 200_000 }, async () => {
  const starts: number[][] = [];
  for (const slowSubs of [false, true]) {
    const s = await session({ mbit: 40, slowSubs }), { page } = s;
    await page.evaluate(() => localStorage.setItem("lmp.subtitles", '"fr"'));
    for (let k = 0; k < 5; k++) { await page.click("text=/Épisode 103/"); await s.heard("103"); await s.tap("quit"); }
    starts.push([...(await s.journal()).matchAll(/démarrage en (\d+) ms/g)].map((m) => Number(m[1])).sort((a, b) => a - b));
    if (!slowSubs) {
      for (let k = 0; k < 3; k++) {
        await page.click("text=/Épisode 103/"); await s.heard("103"); await s.until("25 s", async () => (await s.seconds()) >= 25, 60_000);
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

/** Ressemblance (0 à 1) entre [clip] et le meilleur endroit de [pcm] autour de [at] (s). */
function likeness(clip: number[], pcm: Int16Array, at: number) {
  const n = clip.length, norm = Math.sqrt(clip.reduce((x, y) => x + y * y, 0));
  let best = 0;
  for (let o = Math.max(0, Math.round((at - 2) * 48_000)), end = Math.round((at + 3) * 48_000); o < end; o++) {
    let dot = 0, sq = 0;
    for (let i = 0; i < n; i++) { const y = pcm[o + i]!; dot += clip[i]! * y; sq += y * y; }
    best = Math.max(best, dot / (norm * Math.sqrt(sq) || 1));
  }
  return best;
}

test("FEAT-073 A3 : VF, JP TV et DVD, au même endroit, chacun avec son vrai son, sous-titres calés", { skip, timeout: 170_000 }, async () => {
  const s = await session({ mbit: 25, jp: true, probe: true }), { page } = s, all = ["VF", "JP TV", "Japonais (DVD)"];
  assert.equal(await page.locator("#episodes button").first().textContent(), "Épisode 103 · VF · JP TV · Japonais (DVD) · ST FR EN JA");
  await page.evaluate(() => localStorage.setItem("lmp.subtitles", '"fr"'));
  await page.click("text=/Épisode 103/"); await s.heard("VF");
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
  await page.click("text=/Épisode 103/"); await s.heard("103"); await s.track("JP TV"); await s.heard("JP TV");
  await s.slide(100); await s.until("saut", async () => (await s.seconds()) >= 147); await s.heard("JP TV après le saut");
  await page.reload(); await page.click("text=/Reprendre l'épisode 103 à/"); await s.heard("reprise"); assert.equal(await now(), "Piste : JP TV");
  await s.slide(998); await s.until("104 lancé seul", async () => (await page.textContent("#title")) === "Épisode 104", 40_000); await s.heard("104"); assert.equal(await now(), "Piste : JP TV");
  await page.waitForTimeout(1_500);
  // 4096 échantillons à 48 kHz : 440 Hz et 660 Hz font 75 et 113 passages par zéro
  const [left, right] = (await s.clip()).map((c) => c.filter((x, i) => i > 0 && x >= 0 !== c[i - 1]! >= 0).length);
  assert.ok(Math.abs(left! - 75) <= 1 && Math.abs(right! - 113) <= 1, `stéréo : ${left} et ${right} passages`);
  await s.slide(998); await s.until("105 lancé seul", async () => (await page.textContent("#title")) === "Épisode 105", 40_000); await s.heard("105");
  assert.equal(await now(), "Piste : Japonais (DVD)"); assert.equal(await page.evaluate(() => localStorage.getItem("lmp.track")), '"jp_broadcast_tv"', "préférence gardée");
  await s.tap("quit"); await page.click("text=/Épisode 103/"); await s.heard("103"); assert.equal(await now(), "Piste : JP TV");
  // les deux panneaux se remplacent
  await s.tap("track"); await s.tap("subtitles"); assert.match(await page.textContent("#panel"), /Aucun/); await s.tap("track"); assert.match(await page.textContent("#panel"), /JP TV/); await s.tap("track"); assert.ok(await page.isHidden("#panel"));
  assert.deepEqual(s.errors, []); await s.close();
  const b = await session({ mbit: 60, jp: true, brokenJp: true });
  await b.page.click("text=/Épisode 103/"); await b.heard("VF"); await b.track("JP TV");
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
    await page.click("text=/Épisode 103/"); await s.heard("103"); await s.until("25 s", async () => (await s.seconds()) >= 25, 60_000);
    assert.equal(await page.textContent("#track"), "Piste : JP TV"); await s.tap("quit");
  }
  const runs = [...(await s.journal()).matchAll(/BILAN.*?(\d+) perdues.*méd ([\d.]+)/g)].map((m) => [Number(m[1]), Number(m[2])]);
  console.log(`A5 : JP TV, images perdues et écart médian par passage ${JSON.stringify(runs)}`);
  assert.equal(runs.length, 3); assert.ok(runs.every(([lost, med]) => lost === 0 && med! <= 15)); assert.deepEqual(s.errors, []);
  await s.close();
});
