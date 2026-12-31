/** FEAT-070 — la page construite, dans Chromium, contre un faux Drive : outils communs à page.test.ts et pagediscs.test.ts. */
import assert from "node:assert/strict";
import { existsSync, readFileSync, statSync } from "node:fs";
import { open, type FileHandle } from "node:fs/promises";
import { createServer, type Server } from "node:http";
import { execFileSync } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { createRequire } from "node:module";
import { after, before, afterEach } from "node:test";

export const iso = process.env.LIGHT_ISO ?? "", flac = process.env.LIGHT_FLAC ?? "", jptv = process.env.LIGHT_JP ?? "", dist = new URL("../dist/", import.meta.url);
let chromium: any;
try { chromium = createRequire(process.env.PLAYWRIGHT_FROM ?? import.meta.url)("playwright").chromium; } catch { /* absent */ }
export const skip = !existsSync(iso) || !existsSync(flac) ? "ISO ou FLAC absent" : !existsSync(jptv) ? "JP TV absente" : !existsSync(new URL("index.html", dist)) ? "page non construite" : !chromium ? "Playwright absent" : false;
const TYPES: Record<string, string> = { html: "text/html", js: "text/javascript", css: "text/css", wasm: "application/wasm", png: "image/png", webmanifest: "application/manifest+json", txt: "text/plain" };
export const STEPS: [number, number][] = [[0, -50], [60_000, -80], [600_000, 120], [1_000_000, -40]];
export const JP_STEPS: [number, number][] = [[0, -30], [60_000, -164], [600_000, -120], [1_000_000, -210]];
/** Catalogue d'essai rangé sur Drive : une JP TV calée de l'épisode 103, une VF calée de l'épisode 104. */
const CATALOG = JSON.stringify({ schema_version: 1, discs: [{ volume_id: "DBZ_VOL_18", episodes: [
  { episode: 103, dvd_title: 3, external_audio_tracks: [{ id: "jp_broadcast_tv", label: "x", lang: "ja", audio_file: "DBZ 103 - Fuji - R2J essai.flac", offset_ms: -30, segment_offsets: JP_STEPS.slice(1).map(([from_video_ms, offset_ms]) => ({ from_video_ms, offset_ms })) }] },
  { episode: 104, dvd_title: 4, external_audio_tracks: [{ id: "fr_vf", label: "x", lang: "fr", audio_file: "DBZ_104_FR_essai.flac", offset_ms: -50, segment_offsets: STEPS.slice(1).map(([from_video_ms, offset_ms]) => ({ from_video_ms, offset_ms })) }] }] }] });
/** Sous-titres inventés : une réplique par période de 2 s, de 0,3 à 1,3 s. */
const SUBS = ["DBZ_103_FR.srt", "DBZ_103_EN.srt", "DBZ_103_JA.srt", "DBZ_104_FR.srt", "DBZ_104_EN.srt"];
export const said = (ms: number, what: string) => (ms % 2000 >= 300 && ms % 2000 < 1300 ? `${what} n° ${Math.floor(ms / 2000)}` : "");
const stamp = (ms: number) => `00:${String(Math.floor(ms / 60_000)).padStart(2, "0")}:${String(Math.floor(ms / 1000) % 60).padStart(2, "0")},${String(ms % 1000).padStart(3, "0")}`;
const srt = (name: string) => Array.from({ length: 740 }, (_, k) => `${k + 1}\n${stamp(k * 2000 + 300)} --> ${stamp(k * 2000 + 1300)}\n${said(k * 2000 + 300, name.includes("JA") ? "a < b &lt;b&gt;" : name.slice(4, 10))}\n`).join("\n");
export let made = "";
let server: Server, browser: any, file: FileHandle, voice: FileHandle, size = 0, voiceSize = 0, base = "";
let japan: FileHandle, japanSize = 0, stereo: FileHandle, stereoSize = 0;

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
    if (site.down) { q.socket.destroy(); return; }
    // enregistreur des essais, dans le fil audio : celui du fil de la page saute des blocs de 128 échantillons
    if (q.url!.endsWith("/recorder.js")) { r.writeHead(200, { "content-type": "text/javascript" }).end('registerProcessor("recorder", class extends AudioWorkletProcessor { constructor() { super(); this.l = []; this.r = []; this.port.onmessage = () => this.port.postMessage([this.l, this.r]); } process([i]) { if (i.length) { this.l.push(i[0].slice()); this.r.push((i[1] ?? i[0]).slice()); } return true; } });'); return; }
    const name = new URL(q.url!, "http://x").pathname.replace("/p/", "") || "index.html", f = new URL(name, dist);
    if (!existsSync(f)) { r.writeHead(404).end(); return; }
    r.writeHead(200, { "content-type": TYPES[name.split(".").at(-1)!] ?? "text/plain" }).end(site.mixed && name === "main.js" ? readFileSync(f, "utf8").replaceAll(/version ([0-9a-f]{7}|local)/.exec(readFileSync(new URL("index.html", dist), "utf8"))![1]!, "0000000") : readFileSync(f));
  }).listen(0, "127.0.0.1");
  await new Promise((ok) => server.once("listening", ok));
  base = `http://localhost:${(server.address() as { port: number }).port}/p/`;
  browser = await chromium.launch({ args: ["--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader", "--autoplay-policy=user-gesture-required"] });
});
after(async () => { await browser?.close(); server?.close(); await file?.close(); await voice?.close(); await japan?.close(); await stereo?.close(); if (made) rmSync(made, { recursive: true }); });

/** Le serveur de la page ne répond plus (FEAT-086). */
export const site = { down: false, /** Publication à moitié arrivée : main.js d'une autre version. */ mixed: false };
/** Fichier du faux Drive : [path] sur le disque, ou [body]. */
export interface Fake { name: string; path?: string; body?: string | Buffer; size?: number; scrambled?: boolean; folder?: string; md5?: string; /** Arrivée sur Drive (ISO 8601), identifiant du disque écrit par le copieur (FEAT-110). */ created?: string; discId?: string; /** Octets changés au passage : [position, valeur]. */ patch?: [number, Buffer][] }
/** Page connectée à un faux Google : [net] règle le débit (Mbit/s), l'expiration et la panne. */
export async function session(net: { mbit: number; /** Écran tactile. */ touch?: boolean; /** La page se garde pour le hors-ligne. */ keep?: boolean; expired?: boolean; down?: boolean; mute?: boolean; garbage?: boolean; broken?: boolean; slowSubs?: boolean; badSubs?: boolean; dvdSubs?: boolean; probe?: boolean; jp?: boolean; brokenJp?: boolean; /** Avancement partagé (FEAT-085) : fichiers, à qui ils sont, portées refusées à la connexion ; chaque appel. */ cloud?: { text: string; ours: boolean }[]; calls?: string[]; noWrite?: boolean; library?: Fake[]; first?: string | null; seen?: string[]; /** Faux : dossiers à choisir. */ roots?: false; asked?: string[] }) {
  const context = await browser.newContext({ viewport: { width: 844, height: 390 }, hasTouch: net.touch === true, serviceWorkers: net.keep ? "allow" : "block" }), page = await context.newPage();
  const errors: string[] = [], outside: string[] = [], names: Record<string, [string, number][]> = {
    ".iso": [["DBGT_01 essai.iso", 5e9], ["DRAGONBALL_Z_42.iso", 5e9], ["DBZ_VOL_18.iso", size]], ".flac": [...(net.mute ? [] : [["DBZ_103_FR_essai.flac", voiceSize], ["DBZ_104_FR_essai.flac", voiceSize]]),
      ...(net.jp ? [["DBZ 103 - Fuji - R2J essai.flac", japanSize], ["DBZ 104 - Tokai - R2J essai.flac", stereoSize], ["DB103 - R2J essai.flac", 5], ["DBGT 105 - R2J essai.flac", 5]] : [])] as [string, number][],
    "catalog.json": [["ESSAI.catalog.json", CATALOG.length]], ".srt": SUBS.map((n) => [n, Buffer.byteLength(srt(n))]), ".vtt": [],
  }, ids: Record<string, string> = { ".iso": "f", ".flac": "s", "catalog.json": "c", ".srt": "t" };
  // dossiers (FEAT-084) : l'id est le chemin ; « ROOT » est le dossier des DVD, à côté d'« AILLEURS » dans Mon Drive ; un nom seul est dans « ROOT »
  const place = (f?: string) => (!f || f === "ROOT" ? "ROOT" : f.startsWith("ROOT/") || f.startsWith("AILLEURS") ? f : `ROOT/${f}`), folders = new Set(["ROOT", "AILLEURS"]), D = "application/vnd.google-apps.folder";
  /** Relu à chaque demande : des essais renomment un dossier en route (FEAT-104) ; l'ancien reste, vide. */
  const grow = () => { for (const f of net.library ?? []) { const all = place(f.folder).split("/"); all.forEach((_, i) => folders.add(all.slice(0, i + 1).join("/"))); } };
  grow();
  const above = (id: string) => (id.includes("/") ? id.slice(0, id.lastIndexOf("/")) : "root"), called = (id: string) => (id === "root" ? "Mon Drive" : id === "ROOT" ? "DVD" : id.split("/").at(-1)!);
  // relu à chaque demande : des essais retirent un fichier en route
  const all = () => net.library ? net.library.map((f, i) => ({ id: `x${i}`, name: f.name, folder: place(f.folder), size: String(f.size ?? (f.path ? statSync(f.path).size : Buffer.byteLength(f.body ?? ""))), md5Checksum: f.md5, createdTime: f.created, properties: f.discId ? { discId: f.discId } : undefined }))
    : Object.entries(names).flatMap(([k, list]) => list.map(([name, n], i) => ({ id: `${ids[k]}${i + 1}`, name, folder: "ROOT", size: String(n), md5Checksum: undefined, createdTime: undefined, properties: undefined })));
  const files = (q: string) => {
    net.asked?.push(q); const within = [...q.matchAll(/'([^']*)' in parents/g)].map((m) => m[1]!), named = /^name = '([^']*)'/.exec(q)?.[1];
    if (!within.length && named === undefined) { errors.push(`tout le Drive demandé : ${q}`); return []; }
    grow(); const dirs = [...folders].filter((f) => (named === undefined ? within.includes(above(f)) : called(f) === named)).map((f) => ({ id: f, name: called(f), mimeType: D, parents: [above(f)] }));
    return q.includes(`mimeType = '${D}'`) ? dirs : [...dirs, ...all().filter((f) => within.includes(f.folder)).map(({ folder, ...f }) => ({ ...f, parents: [folder], mimeType: /\.(jpe?g|png)$/i.test(f.name) ? "image/jpeg" : "application/octet-stream" }))];
  };
  let granted = "", logins = 0, line = Promise.resolve();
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
    // image dessinée = celle dont le plan Y est sur l'unité 0 au dessin ; la suivante est envoyée une image plus tôt (FEAT-099)
    const g = globalThis as any, of = new WeakMap<ArrayBuffer, number>(), holds = new WeakMap<WebGLTexture, number>(), W = Worker, gl = WebGL2RenderingContext.prototype as any;
    const { texSubImage2D, activeTexture, bindTexture, drawArrays } = gl, units: (WebGLTexture | null)[] = []; let unit = 0;
    g.images = [];
    g.Worker = class extends W { constructor(u: string) { super(u); this.addEventListener("message", (e) => { if (e.data.type === "frame") of.set(e.data.frame.buffer, e.data.frame.pts); }); } };
    gl.activeTexture = function (u: number) { unit = u - 0x84c0; activeTexture.call(this, u); };
    gl.bindTexture = function (t: number, x: WebGLTexture | null) { units[unit] = x; bindTexture.call(this, t, x); };
    gl.texSubImage2D = function (...a: any[]) { const pts = of.get(a.at(-2)?.buffer); if (pts !== undefined && units[unit]) holds.set(units[unit]!, pts); return texSubImage2D.apply(this, a); };
    let last = NaN;
    gl.drawArrays = function (...a: any[]) {
      const pts = units[0] ? holds.get(units[0]) : undefined;
      if (pts !== undefined && pts !== last) { last = pts; queueMicrotask(() => g.images.push([pts, document.getElementById("subtitle")!.textContent, document.getElementById("track")!.textContent])); }
      return drawArrays.apply(this, a);
    };
  });
  await page.addInitScript(() => { const A = Audio; (globalThis as any).Audio = function () { return ((globalThis as any).audio = new A()); }; });       // balise des CD, pour l'écouter
  page.on("pageerror", (e: Error) => errors.push(e.message));
  page.on("console", (m: any) => { if (/Content Security Policy|Refused/.test(m.text())) errors.push(m.text()); });
  await context.route((u: URL) => u.hostname !== "localhost", async (route: any) => {
    const u = new URL(route.request().url()), h = { "access-control-allow-origin": "*" };
    if (u.hostname === "accounts.google.com") {
      logins++; net.expired = false;
      const q = u.searchParams; granted = q.get("scope")!.split(" ").filter((x) => !net.noWrite || /readonly/.test(x)).join(" ");
      const back = `${q.get("redirect_uri")}#state=${q.get("state")}&access_token=JETON${logins}&expires_in=3599&scope=${encodeURIComponent(granted)}`;
      return route.fulfill({ status: 200, contentType: "text/html", body: `<script>location.replace(${JSON.stringify(back)})</script>` });
    }
    if (u.hostname !== "www.googleapis.com") { outside.push(u.href); return route.abort(); }
    if (net.down) return route.abort();
    if (net.expired || !/^Bearer JETON/.test(route.request().headers().authorization ?? "")) return route.fulfill({ status: 401, headers: h, body: "{}" });
    if (u.searchParams.get("fields") === "name") return route.fulfill({ status: 200, headers: h, json: { name: called(decodeURIComponent(u.pathname.split("/").at(-1)!)) } });
    if (net.cloud) {
      const kept = /\/y(\d+)$/.exec(u.pathname), method = route.request().method(), upload = u.pathname.startsWith("/upload/"), hears = { ...h, "access-control-allow-headers": "*", "access-control-allow-methods": "*" };
      if (method === "OPTIONS") return route.fulfill({ status: 204, headers: hears });
      if (/^name = 'lmpplus-progress.json'/.test(u.searchParams.get("q") ?? "")) { net.calls?.push("find"); return route.fulfill({ status: 200, headers: h, json: { files: net.cloud.map((c, i) => ({ id: `y${i}`, name: "lmpplus-progress.json", size: String(Buffer.byteLength(c.text)) })) } }); }
      if (kept && !upload) { net.calls?.push("read"); return route.fulfill({ status: 200, headers: h, body: net.cloud[Number(kept[1])]!.text }); }
      if (upload) {
        const f = kept ? net.cloud[Number(kept[1])]! : null, sent = route.request().postData() ?? "", scopes = granted.split(" "); net.calls?.push(method === "PATCH" ? "replace" : "create");
        if (!scopes.includes("https://www.googleapis.com/auth/drive") && (!scopes.includes("https://www.googleapis.com/auth/drive.file") || (f && !f.ours))) return route.fulfill({ status: 403, headers: h, body: '{"error":{"errors":[{"reason":"appNotAuthorizedToFile"}]}}' });
        if (f) { assert.equal(method, "PATCH"); f.text = sent; return route.fulfill({ status: 200, headers: h, json: { id: u.pathname.split("/").at(-1) } }); }
        assert.equal(method, "POST"); const parts = sent.split(/--lmp-[\w-]+(?:--)?/).filter((x: string) => x.trim()).map((x: string) => x.split("\r\n\r\n")[1]!.trim());
        assert.deepEqual(JSON.parse(parts[0]!), { name: "lmpplus-progress.json", parents: ["ROOT"], mimeType: "application/json" });
        net.cloud.push({ text: parts[1]!, ours: true }); return route.fulfill({ status: 200, headers: h, json: { id: `y${net.cloud.length - 1}` } });
      }
    }
    if (u.searchParams.get("alt") !== "media") return route.fulfill({ status: 200, headers: h, json: { files: files(u.searchParams.get("q")!) } });
    if (u.pathname.endsWith("/c1")) return route.fulfill({ status: 206, headers: h, body: CATALOG });
    if (/\/t\d$/.test(u.pathname)) {
      if (net.slowSubs) await new Promise((ok) => setTimeout(ok, 5_000));
      const name = SUBS[Number(u.pathname.at(-1)) - 1]!;
      return route.fulfill({ status: 206, headers: h, body: net.badSubs && name.includes("104_EN") ? "x".repeat(Buffer.byteLength(srt(name))) : srt(name) }).catch(() => {});
    }
    const extra = /\/x(\d+)$/.exec(u.pathname), fake = extra ? net.library![Number(extra[1])]! : null;
    const [, a, b] = /bytes=(\d+)-(\d+)/.exec(route.request().headers().range)!, n = Number(b) - Number(a) + 1, body = Buffer.alloc(n);
    const flac = /\/s(\d)$/.exec(u.pathname), name = flac ? names[".flac"]![Number(flac[1]) - 1]![0] : "";
    if (fake) {
      net.seen?.push(fake.name);
      if (fake.path) { const f = await open(fake.path); await f.read(body, 0, n, Number(a)); await f.close(); } else (typeof fake.body === "string" ? Buffer.from(fake.body) : fake.body!).copy(body, 0, Number(a));
      for (const [at, v] of fake.patch ?? []) for (let i = 0; i < v.length; i++) if (at + i >= Number(a) && at + i <= Number(b)) body[at + i - Number(a)] = v[i]!;
      if (fake.scrambled) for (let o = 0; o + 2048 <= n; o += 2048) { const p = o + 14 + (body[o + 13]! & 7); if (body.readUInt32BE(o) === 0x1ba && body.readUInt32BE(p) === 0x1e0) body[p + 6]! |= 0x10; }
    } else if (!net.garbage && !(net.broken && flac) && !(net.brokenJp && /R2J/.test(name))) await (!flac ? file : !/R2J/.test(name) ? voice : /104/.test(name) ? stereo : japan).read(body, 0, n, Number(a));
    if (net.dvdSubs) for (let o = body.indexOf("DVDVIDEO-VTS"); o >= 0; o = body.indexOf("DVDVIDEO-VTS", o + 1)) if (o + 0x262 <= n) Buffer.from([0, 2, 1, 0, 0x66, 0x72, 0, 0, 1, 0, 0x65, 0x6e, 0, 0]).copy(body, o + 0x254);
    const mine = line.then(() => new Promise<void>((ok) => setTimeout(ok, (n * 8) / net.mbit / 1000)));   // une seule ligne partagée
    line = mine; await mine; await new Promise((ok) => setTimeout(ok, 80));
    return route.fulfill({ status: 206, headers: h, body }).catch(() => {});
  });
  if (net.roots !== false) await page.addInitScript((cd: boolean) => { if (!localStorage.getItem("lmp.roots")) localStorage.setItem("lmp.roots", JSON.stringify({ dvd: { id: "ROOT", name: "DVD", path: "DVD" }, cd: cd ? { id: "ROOT/CD", name: "CD", path: "DVD › CD" } : null })); }, folders.has("ROOT/CD"));
  await page.goto(base);
  await page.fill("#client", "123-abc.apps.googleusercontent.com");
  await page.click("#signin");
  await page.waitForSelector("#isos:not([hidden]), #folders:not([hidden])", { state: "attached" });      // revenu de Google : la page s'est rechargée
  if (net.first !== null) await page.click(net.first ?? '#iso-list button[aria-label*="Vol. 18"]');
  const journal = () => page.evaluate(() => { dispatchEvent(new Event("pagehide")); return localStorage.getItem("lmp.journal") ?? ""; }) as Promise<string>;
  const seconds = async () => { const [m, s] = (await page.textContent("#time")).split(":").map(Number); return m * 60 + s; };
  /** Attend [ok] ; une page en train de se recharger répond « pas encore ». */
  const until = async (what: string, ok: () => Promise<boolean>, ms = 20_000) => {
    for (const t = Date.now(); !(await ok().catch((e: Error) => { if (/context was destroyed/.test(e.message)) return false; throw e; })); await page.waitForTimeout(100)) if (Date.now() - t >= ms) assert.fail(`${what}\n${await journal()}`);
  };
  const loud = () => page.evaluate(() => { const n = (globalThis as Record<string, unknown>).ear as AnalyserNode | undefined; if (!n) return 0; const b = new Float32Array(n.fftSize); n.getFloatTimeDomainData(b); return Math.sqrt(b.reduce((x, y) => x + y * y, 0) / b.length); }) as Promise<number>;
  const wake = () => page.mouse.click(420, 270);
  const tap = (id: string) => page.evaluate((x: string) => document.getElementById(x)!.click(), id) as Promise<void>;
  const slide = (to: number) => page.evaluate((v: number) => { const e = document.getElementById("seek") as HTMLInputElement; e.value = String(v); e.oninput!(new Event("input")); e.onchange!(new Event("change")); }, to) as Promise<void>;
  /** Lance un épisode de la liste depuis le début, même s'il a un point de reprise. */
  const start = async (label: RegExp) => { const li = page.locator("#episodes li").filter({ has: page.locator(".go").filter({ hasText: label }) }).first(); await li.locator(".more").click(); await li.getByText("Lire depuis le début").click(); };
  /** Choisit la piste dans le panneau. */
  const track = async (name: string) => { if (await page.isHidden("#panel")) await tap("track"); await page.evaluate((n: string) => [...document.querySelectorAll<HTMLElement>("#panel button")].find((b) => b.textContent === n)!.click(), name); };
  /** Son envoyé au haut-parleur, à gauche et à droite. */
  const clip = () => page.evaluate(() => {
    const read = (c: number) => { const b = new Float32Array(4096); ((globalThis as Record<string, unknown>).ears as AnalyserNode[])[c]!.getFloatTimeDomainData(b); return [...b]; };
    for (;;) { const l = read(0), r = read(1); if (String(l) === String(read(0))) return [l, r]; }                    // le fil audio n'a pas avancé entre les deux
  }) as Promise<number[][]>;
  /** Lecture en cours, avec du son. */
  const heard = async (what: string) => until(what, async () => (await page.isHidden("#message")) && (await loud()) > 0.0005, 30_000);
  return { page, context, errors, outside, journal, seconds, until, wake, loud, tap, slide, heard, track, clip, start, logins: () => logins, granted: () => granted, close: () => context.close() };
}

/** Une page laissée ouverte par un échec fausserait les mesures des tests suivants. */
afterEach(async () => { for (const c of browser?.contexts() ?? []) await c.close(); });

/** Ressemblance (0 à 1) entre [clip] et le meilleur endroit de [pcm] autour de [at] (s). */
export function likeness(clip: number[], pcm: Int16Array, at: number) {
  const n = clip.length, norm = Math.sqrt(clip.reduce((x, y) => x + y * y, 0));
  let best = 0;
  for (let o = Math.max(0, Math.round((at - 2) * 48_000)), end = Math.round((at + 3) * 48_000); o < end; o++) {
    let dot = 0, sq = 0;
    for (let i = 0; i < n; i++) { const y = pcm[o + i]!; dot += clip[i]! * y; sq += y * y; }
    best = Math.max(best, dot / (norm * Math.sqrt(sq) || 1));
  }
  return best;
}
