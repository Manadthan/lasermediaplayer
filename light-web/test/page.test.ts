/** FEAT-070 A4 et S4 — la page construite, dans Chromium, contre un faux Drive qui sert le vrai ISO. Ne prouve rien sur Safari. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { open, type FileHandle } from "node:fs/promises";
import { createServer, type Server } from "node:http";
import { createRequire } from "node:module";
import { after, before, test } from "node:test";

const iso = process.env.LIGHT_ISO ?? "", flac = process.env.LIGHT_FLAC ?? "", dist = new URL("../dist/", import.meta.url);
let chromium: any;
try { chromium = createRequire(process.env.PLAYWRIGHT_FROM ?? import.meta.url)("playwright").chromium; } catch { /* absent */ }
const skip = !existsSync(iso) || !existsSync(flac) ? "ISO ou FLAC absent" : !existsSync(new URL("index.html", dist)) ? "page non construite" : !chromium ? "Playwright absent" : false;
const TYPES: Record<string, string> = { html: "text/html", js: "text/javascript", css: "text/css", wasm: "application/wasm", png: "image/png", webmanifest: "application/manifest+json", txt: "text/plain" };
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
async function session(net: { mbit: number; expired?: boolean; down?: boolean; mute?: boolean; garbage?: boolean }) {
  const context = await browser.newContext({ viewport: { width: 844, height: 390 } }), page = await context.newPage();
  const errors: string[] = [], outside: string[] = [];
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
    if (u.searchParams.get("alt") !== "media") return route.fulfill({ status: 200, headers: h, json: { files: u.searchParams.get("q")!.includes(".iso") ? [{ id: "f1", name: "DBZ essai.iso", size: String(size) }]
      : net.mute ? [] : [{ id: "s1", name: "DBZ_103_FR_essai.flac", size: String(voiceSize) }] } });
    const [, a, b] = /bytes=(\d+)-(\d+)/.exec(route.request().headers().range)!, n = Number(b) - Number(a) + 1, body = Buffer.alloc(n);
    if (!net.garbage) await (u.pathname.endsWith("/s1") ? voice : file).read(body, 0, n, Number(a));
    const mine = line.then(() => new Promise<void>((ok) => setTimeout(ok, (n * 8) / net.mbit / 1000)));   // une seule ligne partagée
    line = mine; await mine; await new Promise((ok) => setTimeout(ok, 80));
    return route.fulfill({ status: 206, headers: h, body }).catch(() => {});
  });
  await page.goto(base);
  await page.fill("#client", "123-abc.apps.googleusercontent.com");
  await page.click("#signin");
  await page.click("#iso-list button");
  const journal = () => page.evaluate(() => { dispatchEvent(new Event("pagehide")); return localStorage.getItem("lmp.journal") ?? ""; }) as Promise<string>;
  const seconds = async () => { const [m, s] = (await page.textContent("#time")).split(":").map(Number); return m * 60 + s; };
  const until = async (what: string, ok: () => Promise<boolean>, ms = 20_000) => { for (const t = Date.now(); !(await ok()); await page.waitForTimeout(100)) assert.ok(Date.now() - t < ms, `${what}\n${await journal()}`); };
  const loud = () => page.evaluate(() => { const n = (globalThis as Record<string, unknown>).ear as AnalyserNode, b = new Float32Array(n.fftSize); n.getFloatTimeDomainData(b); return Math.sqrt(b.reduce((x, y) => x + y * y, 0) / b.length); }) as Promise<number>;
  const wake = () => page.mouse.click(420, 60);
  return { page, errors, outside, journal, seconds, until, wake, loud, logins: () => logins, close: () => context.close() };
}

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
  assert.ok(!/JETON|Bearer|DBZ essai|DBZ_103|123-abc/.test(j), "journal sans secret ni nom de fichier");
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

test("synchro sur 25 s : écart image/son, sauts dans la réserve sans relecture ; FLAC absent annoncé", { skip, timeout: 120_000 }, async () => {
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
  const m = await session({ mbit: 40, mute: true });
  await m.page.click("text=/Épisode 103 . sans son/");
  await m.until("lecture sans son", async () => (await m.seconds()) >= 2);
  await m.close();
});

test("fichier qui n'est pas un DVD : message clair", { skip, timeout: 30_000 }, async () => {
  const s = await session({ mbit: 100, garbage: true });
  await s.until("message", async () => /pas un ISO de DVD/.test(await s.page.textContent("#notice")));
  assert.deepEqual(s.errors, []);
  await s.close();
});
