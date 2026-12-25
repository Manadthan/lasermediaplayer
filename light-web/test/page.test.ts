/** FEAT-070 A4 (étape 1) — la page construite, dans Chromium, contre un faux Drive qui sert le vrai ISO. Ne prouve rien sur Safari. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { open, type FileHandle } from "node:fs/promises";
import { createServer, type Server } from "node:http";
import { createRequire } from "node:module";
import { after, before, test } from "node:test";

const iso = process.env.LIGHT_ISO ?? "", dist = new URL("../dist/", import.meta.url);
let chromium: any;
try { chromium = createRequire(process.env.PLAYWRIGHT_FROM ?? import.meta.url)("playwright").chromium; } catch { /* absent */ }
const skip = !existsSync(iso) ? "ISO absent" : !existsSync(new URL("index.html", dist)) ? "page non construite" : !chromium ? "Playwright absent" : false;
const TYPES: Record<string, string> = { html: "text/html", js: "text/javascript", css: "text/css", wasm: "application/wasm", png: "image/png", webmanifest: "application/manifest+json", txt: "text/plain" };
let server: Server, browser: any, file: FileHandle, size = 0, base = "";

before(async () => {
  if (skip) return;
  file = await open(iso); size = (await file.stat()).size;
  server = createServer((q, r) => {
    const name = new URL(q.url!, "http://x").pathname.replace("/p/", "") || "index.html", f = new URL(name, dist);
    if (!existsSync(f)) { r.writeHead(404).end(); return; }
    r.writeHead(200, { "content-type": TYPES[name.split(".").at(-1)!] ?? "text/plain" }).end(readFileSync(f));
  }).listen(0, "127.0.0.1");
  await new Promise((ok) => server.once("listening", ok));
  base = `http://localhost:${(server.address() as { port: number }).port}/p/`;
  browser = await chromium.launch({ args: ["--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader"] });
});
after(async () => { await browser?.close(); server?.close(); await file?.close(); });

/** Page connectée à un faux Google : [net] règle le débit (Mbit/s), l'expiration et la panne. */
async function session(net: { mbit: number; expired?: boolean; down?: boolean; name?: string; garbage?: boolean }) {
  const context = await browser.newContext({ viewport: { width: 844, height: 390 } }), page = await context.newPage();
  const errors: string[] = [], outside: string[] = [];
  let logins = 0, line = Promise.resolve();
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
    if (u.searchParams.get("alt") !== "media") return route.fulfill({ status: 200, headers: h, json: { files: [{ id: "f1", name: "DBZ essai.iso", size: String(size) }] } });
    const [, a, b] = /bytes=(\d+)-(\d+)/.exec(route.request().headers().range)!, n = Number(b) - Number(a) + 1, body = Buffer.alloc(n);
    if (!net.garbage) await file.read(body, 0, n, Number(a));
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
  const wake = () => page.mouse.click(420, 60);
  return { page, errors, outside, journal, seconds, until, wake, logins: () => logins, close: () => context.close() };
}

test("lecture, saut, pause, accès expiré puis reprise", { skip, timeout: 120_000 }, async () => {
  const net = { mbit: 40, expired: false }, s = await session(net), { page } = s;
  await page.click("text=Épisode 103");
  await s.until("lecture", async () => (await s.seconds()) >= 6);
  const shot: Buffer = await page.screenshot(process.env.SHOT ? { path: process.env.SHOT } : {});
  assert.ok(shot.length > 100_000, `image à 0:06 presque unie (${shot.length} octets)`);
  assert.ok((await page.evaluate(() => { const c = document.getElementById("video") as HTMLCanvasElement; return Math.abs(c.width / c.height - 4 / 3); })) < 0.01);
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
  await page.click("text=Se reconnecter");
  await page.click("text=/Reprendre l'épisode 103 à/");
  await s.until("reprise", async () => (await page.isHidden("#message")) && (await s.seconds()) >= held);
  assert.ok((await s.seconds()) - held < 20); assert.equal(s.logins(), 2);
  const j = await s.journal();
  assert.ok(!/JETON|Bearer|DBZ essai|123-abc/.test(j), "journal sans secret ni nom de fichier");
  assert.deepEqual(s.errors, []); assert.deepEqual(s.outside, []);
  console.log(j.split("\n").filter((l) => /10 s à|démarrage|position trouvée/.test(l)).join("\n"));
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

test("fichier qui n'est pas un DVD : message clair", { skip, timeout: 30_000 }, async () => {
  const s = await session({ mbit: 100, garbage: true });
  await s.until("message", async () => /pas un ISO de DVD/.test(await s.page.textContent("#notice")));
  assert.deepEqual(s.errors, []);
  await s.close();
});
