/** FEAT-070 A5 — l'image de la page contre celle du banc de shaders du labo (`SHADER_BENCH`), dans Chromium. */
import assert from "node:assert/strict";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { createRequire } from "node:module";
import { after, before, test } from "node:test";
import { fileURLToPath } from "node:url";
import { build } from "esbuild";

const bench = process.env.SHADER_BENCH ?? "";
let chromium: any;
try { chromium = createRequire(process.env.PLAYWRIGHT_FROM ?? import.meta.url)("playwright").chromium; } catch { /* absent */ }
const shots = existsSync(bench) ? readdirSync(bench).filter((d) => existsSync(`${bench}/${d}/anime90s.rgba`)).sort() : [];
const skip = !shots.length ? "banc de shaders absent" : !chromium ? "Playwright absent" : false;
let browser: any, bundle = "";

before(async () => {
  if (skip) return;
  const out = await build({ stdin: { contents: 'export { Renderer } from "./render.ts";', resolveDir: fileURLToPath(new URL("../src", import.meta.url)) },
    bundle: true, write: false, format: "iife", globalName: "page", loader: { ".frag": "text", ".vert": "text" } });
  bundle = out.outputFiles[0]!.text;
  browser = await chromium.launch({ args: ["--use-gl=angle", "--use-angle=swiftshader", "--enable-unsafe-swiftshader"] });
});
after(() => browser?.close());

/** Dessine l'image du banc par le code de la page ; écarts avec la référence, sur 255. */
async function compare(shot: string, how: "plain" | "resized" | "refused" | "prepared") {
  const at = `${bench}/${shot}/anime90s`, info = JSON.parse(readFileSync(`${at}.json`, "utf8")) as { width: number; height: number; screen: [number, number]; vsPurist: { max: number; pctGt8: number } };
  const page = await browser.newPage();
  await page.addScriptTag({ content: bundle });
  const result = await page.evaluate(({ yuv, rgba, info, how }: any) => {
    const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), [w, h] = info.screen, expected = bytes(rgba);
    const canvas = document.createElement("canvas"), gl = () => canvas.getContext("webgl2")!;
    if (how === "refused") WebGL2RenderingContext.prototype.checkFramebufferStatus = () => 0;
    const r = new (globalThis as any).page.Renderer(canvas), refused: string[] = [], errors: number[] = [];
    r.onRefused = (m: string) => refused.push(m);
    const read = () => { const a = new Uint8Array(w * h * 4); gl().readPixels(0, 0, w, h, gl().RGBA, gl().UNSIGNED_BYTE, a); return a; };
    const diff = (a: Uint8Array) => {                                        // l'écran se lit de bas en haut, le banc de haut en bas
      let max = 0, over = 0;
      for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) for (let c = 0; c < 3; c++) {
        const d = Math.abs(a[((h - 1 - y) * w + x) * 4 + c]! - expected[(y * w + x) * 4 + c]!);
        max = Math.max(max, d); if (d > 8) over++;
      }
      return { max, pctGt8: +((over * 100) / (3 * w * h)).toFixed(2) };
    };
    const frame = { buffer: bytes(yuv).buffer, width: info.width, height: info.height, pts: 0, duration: 0, bt709: false, field: 0 };
    if (how === "prepared") { r.prepare(); if (r.profile !== "puriste") throw new Error("profil changé par la préparation"); }
    r.fit(w, h, w / h);
    r.draw(frame); const purist = diff(read());
    r.setProfile("anime90s");                                                 // en pause : même image, sans la renvoyer
    if (how === "resized") { r.fit(w / 2, h / 2, w / h); r.setProfile("puriste"); r.fit(w, h, w / h); r.setProfile("anime90s"); r.draw(frame); }
    const anime = diff(read());
    for (let e; (e = gl().getError()); ) errors.push(e);
    return { purist, anime, refused, errors, profile: r.profile };
  }, { yuv: readFileSync(`${at}.yuv`, "base64"), rgba: readFileSync(`${at}.rgba`, "base64"), info, how });
  await page.close();
  return { ...result, bench: info.vsPurist };
}

test("A5 : Anime 90s de la page = banc de shaders, sur ses 3 images (≤ 2/255)", { skip, timeout: 120_000 }, async () => {
  assert.equal(shots.length, 3);
  for (const r of await Promise.all(shots.map(async (s, i) => ({ s, ...(await compare(s, (["resized", "prepared", "plain"] as const)[i]!)) })))) {
    console.log(`${r.s} : écart max ${r.anime.max}/255 ; Puriste contre Anime 90s : ${r.purist.max}/255, ${r.purist.pctGt8} % des points à plus de 8`);
    assert.ok(r.anime.max <= 2, `${r.s} : ${r.anime.max}/255`);
    assert.ok(r.purist.pctGt8 > 1 && Math.abs(r.purist.pctGt8 - r.bench.pctGt8) < 0.1, "le filtre change l'image, autant que dans le banc");
    assert.deepEqual([r.errors, r.refused, r.profile], [[], [], "anime90s"]);
  }
});

/** Depuis FEAT-080, `Anime 90s` lisse plus large les images entrelacées, comme Light : vérifié par la suite « large » plus bas. */
test("FEAT-071 A5 : image entrelacée = banc de shaders, pour les deux trames (≤ 2/255)", { skip, timeout: 120_000 }, async () => {
  const at = `${bench}/${shots[0]}`, info = JSON.parse(readFileSync(`${at}/anime90s.json`, "utf8")), page = await browser.newPage();
  await page.addScriptTag({ content: bundle });
  const wanted = Object.fromEntries([1, 2].map((f) => [`${f}-puriste`, readFileSync(`${at}/interlaced-${f}-puriste.rgba`, "base64")]));
  const r = await page.evaluate(({ yuv, progressive, wanted, info }: any) => {
    const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), [w, h] = info.screen;
    const canvas = document.createElement("canvas"), r = new (globalThis as any).page.Renderer(canvas), refused: string[] = [], gl = canvas.getContext("webgl2")!;
    r.onRefused = (m: string) => refused.push(m);
    const read = () => { const a = new Uint8Array(w * h * 4); gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, a); return a; };
    const frame = (s: string, field: number) => ({ buffer: bytes(s).buffer, width: info.width, height: info.height, pts: 0, duration: 0, bt709: false, field });
    const off = (a: Uint8Array, b: Uint8Array, flip: boolean) => { let m = 0; for (let y = 0; y < h; y++) for (let x = 0; x < w * 4; x++) if (x % 4 < 3) m = Math.max(m, Math.abs(a[(flip ? h - 1 - y : y) * w * 4 + x]! - b[y * w * 4 + x]!)); return m; };
    r.fit(w, h, w / h);
    r.draw(frame(progressive, 0)); const before = read();
    const worst: Record<string, number> = {};
    for (const k of Object.keys(wanted)) { r.setProfile(k.slice(2)); r.draw(frame(yuv, Number(k[0]))); worst[k] = off(read(), bytes(wanted[k]), true); }
    r.setProfile("puriste"); r.draw(frame(yuv, 0)); const combed = off(read(), bytes(wanted["1-puriste"]), true);
    r.draw(frame(progressive, 0));
    return { worst, combed, same: off(read(), before, false), refused, error: gl.getError() };
  }, { yuv: readFileSync(`${at}/interlaced.yuv`, "base64"), progressive: readFileSync(`${at}/anime90s.yuv`, "base64"), wanted, info });
  await page.close();
  console.log(`A5 entrelacé : écarts max ${JSON.stringify(r.worst)} sur 255 ; sans désentrelacement ${r.combed}`);
  assert.ok(Object.values(r.worst).every((x) => (x as number) <= 2)); assert.ok(r.combed > 30, "l'image d'essai a bien un peigne");
  assert.deepEqual([r.same, r.refused, r.error], [0, [], 0]);                                // une image progressive ne change pas
});

test("Anime 90s refusé par le navigateur : image en Puriste et raison donnée", { skip, timeout: 60_000 }, async () => {
  const r = await compare(shots[0]!, "refused");
  assert.equal(r.profile, "puriste"); assert.equal(r.refused.length, 2, "Anime 90s, puis Léger"); for (const x of r.refused) assert.match(x, /mémoire d'image/);
  assert.deepEqual(r.anime, r.purist);
});

const sequence = shots.length > 0 && existsSync(`${bench}/${shots[0]}/sequence-grain.rgba`);
test("FEAT-080 A3 : suites de 3 images = banc de shaders (≤ 2/255) ; l'image d'avant sert vraiment, rien après un saut, rien en pause", { skip: skip || (!sequence && "suites du banc absentes"), timeout: 120_000 }, async () => {
  const at = `${bench}/${shots[0]}`, b64 = (f: string) => readFileSync(`${at}/sequence-${f}`, "base64"), names = ["grain", "pique", "leger", "brutes", "zones", "large", "basse"], page = await browser.newPage();
  await page.addScriptTag({ content: bundle });
  const r = await page.evaluate(({ sets, wanted }: any) => {
    const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), [w, h, one] = [1440, 1080, 720 * 480 * 1.5], canvas = document.createElement("canvas"), problems: string[] = [];
    const r = new (globalThis as any).page.Renderer(canvas), gl = canvas.getContext("webgl2")!; r.onRefused = r.onReduced = (m: string) => problems.push(m); r.fit(w, h, w / h);
    const read = () => { const a = new Uint8Array(w * h * 4); gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, a); return a; };
    const off = (a: Uint8Array, b: Uint8Array) => { let m = 0; for (let i = 0; i < a.length; i++) if (i % 4 < 3) m = Math.max(m, Math.abs(a[i]! - b[i]!)); return m; };
    // l'écran se lit de bas en haut comme le banc, dont les textures ont la 1re ligne en bas
    const flip = (a: Uint8Array) => { const o = new Uint8Array(a.length); for (let y = 0; y < h; y++) o.set(a.subarray(y * w * 4, (y + 1) * w * 4), (h - 1 - y) * w * 4); return o; };
    let pts = 0; const all = Object.fromEntries(Object.entries(sets).map(([k, v]) => [k, bytes(v as string)])) as Record<string, Uint8Array>;
    const frame = (set: string, i: number, field: number) => ({ buffer: all[set]!.slice(i * one, (i + 1) * one).buffer, width: 720, height: 480, pts: (pts += 3_600), duration: 0, bt709: false, field });
    const run = (name: string, set: string, profile: string, field: number) => { for (let i = 0; i < 3; i++) r.draw(frame(set, i, field)); return off(flip(read()), bytes(wanted[name])); };
    const worst: Record<string, number> = {}, other: Record<string, number> = {};
    for (const [name, set, profile, field] of [["grain", "progressive", "anime90s", 0], ["leger", "progressive", "leger", 0], ["zones", "interlaced", "puriste", 1], ["large", "interlaced", "anime90s", 1], ["basse", "interlaced", "leger", 2], ["brutes", "progressive", "puriste", 0], ["pique", "progressive", "anime90s", 0]] as const) {
      r.forget(); r.setProfile(profile); r.setSmpte(name !== "brutes");
      if (name === "pique") { const edges = new Uint16Array(120); edges[34] = edges[60 + 18] = 50; r.seen(Array.from({ length: 20 }, (_, i) => ({ pts: -90_000 + i, votes: null, edges }))); }
      worst[name] = run(name, set, profile, field);
      const kept = read(); r.redraw(); r.redraw(); if (off(read(), kept)) problems.push(`${name} : l'image redessinée change`);
      if (name === "brutes" || name === "leger") continue;
      r.seek(); if (name === "pique") r.forget(); r.draw(frame(set, 2, field)); other[name] = off(flip(read()), bytes(wanted[name]));     // sans image d'avant : différente
    }
    // comparaison : à gauche l'original, à droite le filtre ; « Maintenir : Original » partout
    r.forget(); r.setSmpte(true); r.setProfile("anime90s"); for (let i = 0; i < 3; i++) r.draw(frame("progressive", i, 0));
    const filtered = read(); r.setOriginal(true); const original = read(); r.setOriginal(false); r.setSplit(0.25); const half = read(); r.setSplit(null); const again = read();
    let split = 0; for (let i = 0; i < half.length; i++) if (i % 4 < 3) split = Math.max(split, Math.abs(half[i]! - ((i / 4) % w < w / 4 ? original : filtered)[i]!));
    return { worst, other, problems, split, again: off(again, filtered), differ: off(original, filtered), error: gl.getError() };
  }, { sets: { progressive: b64("progressive.yuv"), interlaced: b64("interlaced.yuv") }, wanted: Object.fromEntries(names.map((n) => [n, b64(`${n}.rgba`)])) });
  await page.close();
  console.log(`FEAT-080 A3 : écarts max ${JSON.stringify(r.worst)} sur 255 ; sans image d'avant ${JSON.stringify(r.other)}`);
  assert.deepEqual(r.problems, []); assert.ok(Object.keys(r.worst).length === 7 && Object.values(r.worst).every((x) => (x as number) <= 2)); assert.ok(Object.values(r.other).every((x) => (x as number) > 4));
  assert.deepEqual([r.split, r.again, r.error], [0, 0, 0]); assert.ok(r.differ > 20);
});

const coded = sequence && existsSync(`${bench}/${shots[0]}/sequence-quantifie.rgba`);
test("FEAT-100 : quantificateurs = banc de shaders (≤ 2/255) ; sans eux, nettoyage uniforme", { skip: skip || (!coded && "suite du banc absente"), timeout: 60_000 }, async () => {
  const at = `${bench}/${shots[0]}`, b64 = (f: string) => readFileSync(`${at}/sequence-${f}`, "base64"), page = await browser.newPage();
  await page.addScriptTag({ content: bundle });
  const r = await page.evaluate(({ yuv, wanted, plain }: any) => {
    const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), [w, h, one, blocks] = [1440, 1080, 720 * 480 * 1.5, 45 * 30], canvas = document.createElement("canvas"), problems: string[] = [];
    const r = new (globalThis as any).page.Renderer(canvas), gl = canvas.getContext("webgl2")!; r.onRefused = r.onReduced = (m: string) => problems.push(m); r.fit(w, h, w / h); r.setProfile("anime90s");
    const off = (s: string) => { const a = new Uint8Array(w * h * 4), b = bytes(s); let m = 0; gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, a); for (let y = 0; y < h; y++) for (let x = 0; x < w * 4; x++) if (x % 4 < 3) m = Math.max(m, Math.abs(a[y * w * 4 + x]! - b[(h - 1 - y) * w * 4 + x]!)); return m; };
    const all = bytes(yuv), run = (quant: boolean) => { r.forget(); for (let i = 0; i < 3; i++) { const b = new Uint8Array(one + blocks); b.set(all.subarray(i * one, (i + 1) * one)); for (let k = 0; k < blocks; k++) b[one + k] = 1 + (k * 7) % 45; r.draw({ buffer: b.buffer, width: 720, height: 480, pts: i * 3_600, duration: 0, bt709: false, field: 0, quant }); } };
    run(true); const same = off(wanted), differs = off(plain); run(false);
    return { same, differs, uniform: off(plain), problems, error: gl.getError() };
  }, { yuv: b64("progressive.yuv"), wanted: b64("quantifie.rgba"), plain: b64("grain.rgba") });
  await page.close();
  console.log(`FEAT-100 : écart max ${r.same}/255 ; sans quantificateur ${r.uniform} ; entre les deux ${r.differs}`);
  assert.ok(r.same <= 2 && r.uniform <= 2, "= banc"); assert.ok(r.differs > 4, "le quantificateur sert vraiment"); assert.deepEqual([r.problems, r.error], [[], 0]);
});

const nexts = sequence && existsSync(`${bench}/${shots[0]}/sequence-suivante-zones.rgba`);
test("FEAT-099 : image suivante = banc de shaders (≤ 2/255) ; rien sans elle, après une coupe ou en pause", { skip: skip || (!nexts && "suites du banc absentes"), timeout: 120_000 }, async () => {
  const at = `${bench}/${shots[0]}`, b64 = (f: string) => readFileSync(`${at}/sequence-${f}`, "base64"), names = ["suivante-zones", "suivante-basse", "suivante-large", "suivante-grain"], page = await browser.newPage();
  await page.addScriptTag({ content: bundle });
  const r = await page.evaluate(({ sets, wanted }: any) => {
    const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), [w, h, one] = [1440, 1080, 720 * 480 * 1.5], canvas = document.createElement("canvas"), problems: string[] = [];
    const r = new (globalThis as any).page.Renderer(canvas), gl = canvas.getContext("webgl2")!; r.onRefused = r.onReduced = (m: string) => problems.push(m); r.fit(w, h, w / h);
    const read = () => { const a = new Uint8Array(w * h * 4), o = new Uint8Array(a.length); gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, a); for (let y = 0; y < h; y++) o.set(a.subarray(y * w * 4, (y + 1) * w * 4), (h - 1 - y) * w * 4); return o; };
    const off = (a: Uint8Array, b: Uint8Array) => { let m = 0; for (let i = 0; i < a.length; i++) if (i % 4 < 3) m = Math.max(m, Math.abs(a[i]! - b[i]!)); return m; };
    let pts = 0; const all = Object.fromEntries(Object.entries(sets).map(([k, v]) => [k, bytes(v as string)])) as Record<string, Uint8Array>;
    const frames = (set: string, field: number) => [0, 1, 2].map((i) => ({ buffer: all[set]!.slice(i * one, (i + 1) * one).buffer, width: 720, height: 480, pts: (pts += 3_600), duration: 0, bt709: false, field }));
    const worst: Record<string, number> = {}, without: Record<string, number> = {}, cut: Record<string, number> = {}; let played = 0;
    for (const [name, set, profile, field] of [["suivante-zones", "interlaced", "puriste", 1], ["suivante-basse", "interlaced", "puriste", 2], ["suivante-large", "interlaced", "anime90s", 1], ["suivante-grain", "progressive", "anime90s", 0]] as const) {
      r.forget(); r.setProfile(profile); let [a, b, c] = frames(set, field) as [any, any, any];
      r.draw(a, b); r.draw(b, c); const shown = read(); worst[name] = off(shown, bytes(wanted[name]));
      r.redraw(); if (off(read(), shown)) problems.push(`${name} : l'image redessinée change`);
      r.draw(c, null); const last = read();                                                    // c était déjà dans les textures
      r.forget(); [a, b, c] = frames(set, field) as [any, any, any]; r.draw(a); r.draw(b); const plain = read(); without[name] = off(plain, shown); r.draw(c); played = Math.max(played, set === "interlaced" && profile === "puriste" ? off(read(), last) : 0);
      const other = { ...c, buffer: all[set]!.slice(2 * one, 3 * one).map((v, i) => (i < 720 * 480 ? 255 - v : v)).buffer };
      r.forget(); [a, b] = frames(set, field) as [any, any]; other.pts = b.pts + 3_600; r.draw(a); r.draw(b, other); cut[name] = off(read(), plain);
    }
    return { worst, without, cut, played, problems, next: r.counts.next, error: gl.getError() };
  }, { sets: { progressive: b64("progressive.yuv"), interlaced: b64("interlaced.yuv") }, wanted: Object.fromEntries(names.map((n) => [n, b64(`${n}.rgba`)])) });
  await page.close();
  console.log(`FEAT-099 : écarts max ${JSON.stringify(r.worst)} sur 255 ; sans la suivante ${JSON.stringify(r.without)} ; coupe ${JSON.stringify(r.cut)}`);
  assert.deepEqual(r.problems, []); assert.ok(Object.values(r.worst).every((x) => (x as number) <= 2), "= banc");
  assert.ok(Object.values(r.without).every((x) => (x as number) > 4), "l'image suivante sert vraiment");
  assert.deepEqual([Object.values(r.cut), r.played, r.error], [[0, 0, 0, 0], 0, 0]);
});

test("FEAT-099 : après la préparation, aucun shader compilé pendant la lecture, avec ou sans image suivante", { skip }, async () => {
  const page = await browser.newPage(); await page.addScriptTag({ content: bundle });
  const late = await page.evaluate(() => {
    let links = 0; const p = WebGL2RenderingContext.prototype, link = p.linkProgram; p.linkProgram = function (x) { links++; link.call(this, x); };
    const canvas = document.createElement("canvas"), r = new (globalThis as any).page.Renderer(canvas), out: Record<string, number> = {}; r.fit(720, 540, 4 / 3); r.setProfile("anime90s"); r.prepare();
    const image = (pts: number, field: number) => { const b = new Uint8Array(720 * 576 * 1.5).fill(128); for (let i = 0; i < 720 * 576; i++) b[i] = 40 + ((i % 720) >> 3); return { buffer: b.buffer, width: 720, height: 576, pts, duration: 3600, bt709: false, field }; };
    let pts = 0;
    for (const profile of ["puriste", "leger", "film", "film allégé", "anime90s"]) for (const field of [0, 1, 2]) {
      const n = links; r.setProfile(profile.split(" ")[0], profile.endsWith("é") ? "allege" : "complet");
      for (const next of [true, true, false, true, false, false]) { const now = image((pts += 3600), field); r.draw(now, next ? image(pts + 3600, field) : null); }
      out[`${profile} ${field}`] = links - n;
    }
    p.linkProgram = link; return { late: out, first: links > 5, counts: r.counts, ms: r.nextMs, affords: r.affordsNext };
  });
  await page.close(); assert.ok(late.ms > 0 && late.ms < 5_000 && late.affords === late.ms <= 20, "coût de l'image suivante mesuré"); assert.ok(late.first && late.counts.next > 0 && late.counts.alone < late.counts.fields); assert.deepEqual([...new Set(Object.values(late.late))], [0], JSON.stringify(late));
});

const four = shots.length > 0 && existsSync(`${bench}/${shots[0]}/anime4k-complet.rgba`);
test("FEAT-098 A1, A4, A6 : Anime4K = banc de shaders à chaque niveau (≤ 2/255), préparé un programme à la fois, textures rendues", { skip: skip || (!four && "références d'Anime4K absentes"), timeout: 300_000 }, async () => {
  const jobs = shots.flatMap((shot, i) => [{ shot, yuv: "anime90s.yuv", suffix: "", height: 480, field: 0 }, ...(i ? [] : [{ shot, yuv: "interlaced.yuv", suffix: "-entrelace", height: 480, field: 1 }, { shot, yuv: "pal.yuv", suffix: "-pal", height: 576, field: 0 }])]);
  const one = async ({ shot, yuv, suffix, height, field }: (typeof jobs)[number]) => {
    const page = await browser.newPage(), b64 = (f: string) => readFileSync(`${bench}/${shot}/${f}`, "base64"); await page.addScriptTag({ content: bundle });
    const r = await page.evaluate(({ yuv, wanted, height, field }: any) => {
      const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), [w, h] = [1440, 1080], canvas = document.createElement("canvas"), problems: string[] = [];
      // octets des textures vivantes, programmes liés
      const p = WebGL2RenderingContext.prototype, sizes = new Map<WebGLTexture, number>(); let bound: WebGLTexture | null = null, links = 0;
      const { bindTexture, texStorage2D, deleteTexture, linkProgram } = p;
      p.bindTexture = function (t, x) { bound = x; bindTexture.call(this, t, x); };
      p.texStorage2D = function (...a) { sizes.set(bound!, a[3] * a[4] * (a[2] === this.RGBA16F ? 8 : 4)); texStorage2D.apply(this, a); };
      p.deleteTexture = function (x) { if (x) sizes.delete(x); deleteTexture.call(this, x); };
      p.linkProgram = function (x) { links++; linkProgram.call(this, x); };
      const held = () => [...sizes.values()].reduce((a, b) => a + b, 0) / 1e6;
      const r = new (globalThis as any).page.Renderer(canvas), gl = canvas.getContext("webgl2")!; r.onRefused = r.onReduced = r.onLevel = (m: string) => problems.push(m); r.fit(w, h, w / h);
      const read = () => { const a = new Uint8Array(w * h * 4); gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, a); return a; };
      const same = (a: Uint8Array, b: Uint8Array) => a.every((v, i) => v === b[i]);
      r.setProfile("anime90s"); r.draw({ buffer: bytes(yuv).buffer, width: 720, height, pts: 0, duration: 0, bt709: false, field }); const before = read(), base = held();
      const worst: Record<string, number> = {}, memory: Record<string, number> = {}; let most = 0, moved = 0;
      for (const level of Object.keys(wanted)) {
        const old = read(); r.setProfile("anime4k", level); let steps = 0;
        while (r.preparing) { const n = links; r.advance(); most = Math.max(most, links - n); if (r.preparing && steps++ % 9 === 0) { r.redraw(); if (!same(read(), old)) moved++; } }
        r.redraw(); const a = read(), b = bytes(wanted[level]); let m = 0;
        for (let y = 0; y < h; y++) for (let x = 0; x < w * 4; x++) if (x % 4 < 3) m = Math.max(m, Math.abs(a[(h - 1 - y) * w * 4 + x]! - b[y * w * 4 + x]!));
        worst[level] = m; memory[level] = +(held() - base).toFixed(1);
      }
      r.setProfile("anime90s"); const after = +(held() - base).toFixed(3), back = same(read(), before);
      const e = gl.getError(); Object.assign(p, { bindTexture, texStorage2D, deleteTexture, linkProgram });
      return { worst, memory, after, back, most, moved, problems, error: e };
    }, { yuv: b64(yuv), wanted: Object.fromEntries(["complet", "moyen", "allege"].map((l) => [l, b64(`anime4k-${l}${suffix}.rgba`)])), height, field });
    await page.close(); console.log(`FEAT-098 ${shot}${suffix} : écarts max ${JSON.stringify(r.worst)} sur 255 ; Mo de textures en plus ${JSON.stringify(r.memory)}, ${r.after} après`);
    assert.ok(Object.values(r.worst).every((x) => (x as number) <= 2), "= banc"); assert.ok(Object.values(r.memory).every((x) => (x as number) <= 60), "≤ 60 Mo");
    assert.ok(r.memory.moyen < r.memory.complet / 2, "textures de trop rendues"); assert.deepEqual([r.after, r.back, r.most, r.moved, r.problems, r.error], [0, true, 1, 0, [], 0]);
  };
  for (let i = 0; i < jobs.length; i += 2) await Promise.all(jobs.slice(i, i + 2).map(one));
});

const film = shots.length > 0 && existsSync(`${bench}/${shots[0]}/film-complet-peigne-suivante.rgba`);
test("FEAT-108 A1 : Film / série = banc de shaders aux deux crans (≤ 2/255), grain, peigne, PAL et image suivante compris", { skip: skip || (!film && "références de Film / série absentes"), timeout: 180_000 }, async () => {
  const still = (shot: string, name = "", yuv = "anime90s.yuv", height = 480, field = 0) => ({ shot, name, yuv, height, field, drawn: 1, next: false }), one = shots[0]!;
  const suite = (name: string, field: number, next: boolean) => ({ shot: one, name, yuv: `sequence-${field ? "interlaced" : "progressive"}.yuv`, height: 480, field, drawn: next ? 2 : 3, next });
  const jobs = [...shots.map((s) => still(s)), still(one, "-entrelace", "interlaced.yuv", 480, 1), still(one, "-pal", "pal.yuv", 576), suite("-suite", 0, false), suite("-peigne", 1, false), suite("-suivante", 0, true), suite("-peigne-suivante", 1, true)];
  const run = async ({ shot, name, yuv, height, field, drawn, next }: (typeof jobs)[number]) => {
    const page = await browser.newPage(), b64 = (f: string) => readFileSync(`${bench}/${shot}/${f}`, "base64"); await page.addScriptTag({ content: bundle });
    const r = await page.evaluate(({ yuv, wanted, height, field, drawn, next }: any) => {
      const bytes = (s: string) => Uint8Array.from(atob(s), (c) => c.charCodeAt(0)), [w, h] = [1440, 1080], canvas = document.createElement("canvas"), problems: string[] = [], all = bytes(yuv), one = 720 * height * 1.5;
      const r = new (globalThis as any).page.Renderer(canvas), gl = canvas.getContext("webgl2")!; r.onRefused = r.onReduced = r.onLevel = (m: string) => problems.push(m); r.fit(w, h, w / h);
      const read = () => { const a = new Uint8Array(w * h * 4); gl.readPixels(0, 0, w, h, gl.RGBA, gl.UNSIGNED_BYTE, a); return a; };
      const off = (a: Uint8Array, b: Uint8Array) => { let m = 0; for (let y = 0; y < h; y++) for (let x = 0; x < w * 4; x++) if (x % 4 < 3) m = Math.max(m, Math.abs(a[(h - 1 - y) * w * 4 + x]! - b[y * w * 4 + x]!)); return m; };
      let pts = 0; const worst: Record<string, number> = {}, differ: Record<string, number> = {}, want = Object.fromEntries(Object.entries(wanted).map(([k, v]) => [k, bytes(v as string)])) as Record<string, Uint8Array>;
      for (const level of ["complet", "allege"]) {
        r.forget(); r.setProfile("film", level); const f = Array.from({ length: drawn + (next ? 1 : 0) }, (_, i) => ({ buffer: all.slice(i * one, (i + 1) * one).buffer, width: 720, height, pts: (pts += 3_600), duration: 0, bt709: false, field }));
        for (let i = 0; i < drawn; i++) r.draw(f[i], next ? f[i + 1] : null);
        const a = read(); worst[level] = off(a, want[level]!); r.redraw(); if (read().some((v, i) => v !== a[i])) problems.push(`${level} : l'image redessinée change`);
        r.setProfile("puriste"); differ[level] = off(read(), want[level]!);
      }
      return { worst, differ, crans: off(want.complet!, want.allege!), problems, error: gl.getError() };
    }, { yuv: b64(yuv), wanted: Object.fromEntries(["complet", "allege"].map((l) => [l, b64(`film-${l}${name}.rgba`)])), height, field, drawn, next });
    await page.close(); console.log(`FEAT-108 A1 ${shot}${name} : écarts max ${JSON.stringify(r.worst)} sur 255 ; contre Puriste ${JSON.stringify(r.differ)}`);
    assert.ok(Object.values(r.worst).every((x) => (x as number) <= 2), "= banc"); assert.ok(Object.values(r.differ).every((x) => (x as number) > 8), "le filtre change l'image"); assert.deepEqual([r.problems, r.error], [[], 0]);
  };
  for (let i = 0; i < jobs.length; i += 3) await Promise.all(jobs.slice(i, i + 3).map(run));
});

test("FEAT-108 A4, A5 : FSR ou sa texture refusés → allégé, netteté refusée → Léger, Anime 90s refusé → Film / série reste ; texture rendue en quittant", { skip, timeout: 120_000 }, async () => {
  const run = async (how: string, profile: string) => {
    const page = await browser.newPage(); await page.addScriptTag({ content: bundle });
    const r = await page.evaluate(({ how, profile }: any) => {
      const p = WebGL2RenderingContext.prototype, sizes = new Map<WebGLTexture, number>(), said: string[] = [], canvas = document.createElement("canvas"); let bound: WebGLTexture | null = null, wide = 0;
      const { bindTexture, texStorage2D, deleteTexture, shaderSource, checkFramebufferStatus } = p, word = { fsr: "uInputTex", nettete: "uAmount", anime90s: "uDebandStrength" }[how as "fsr"];
      p.bindTexture = function (t, x) { bound = x; bindTexture.call(this, t, x); };
      p.texStorage2D = function (...a) { sizes.set(bound!, a[3] * a[4] * 4); wide = a[3]; texStorage2D.apply(this, a); };
      p.deleteTexture = function (x) { if (x) sizes.delete(x); deleteTexture.call(this, x); };
      p.shaderSource = function (s, t) { shaderSource.call(this, s, word && t.includes(word) ? "refusé" : t); };
      const held = () => [...sizes.values()].reduce((a, b) => a + b, 0), big = () => [...sizes.values()].filter((v) => v === 1440 * 960 * 4).length;
      p.checkFramebufferStatus = function (t) { return how === "texture" && wide === 1440 && big() > 1 ? 0 : checkFramebufferStatus.call(this, t); };
      const r = new (globalThis as any).page.Renderer(canvas), gl = canvas.getContext("webgl2")!; r.fit(1440, 1080, 4 / 3);
      r.onRefused = (m: string, now: string, from: string) => said.push(`${from} → ${now}`); r.onLevel = (m: string, to: any) => said.push(`${to.profile} → ${to.level}`); r.onReduced = (m: string) => said.push(m);
      const b = new Uint8Array(720 * 480 * 1.5).fill(128); for (let i = 0; i < 720 * 480; i++) b[i] = 60 + ((i % 720) >> 3) + (i % 16 < 8 ? 30 : 0);
      const image = { buffer: b.buffer, width: 720, height: 480, pts: 3_600, duration: 3_600, bt709: false, field: 0 }, read = () => { const a = new Uint8Array(1440 * 1080 * 4); gl.readPixels(0, 0, 1440, 1080, gl.RGBA, gl.UNSIGNED_BYTE, a); return a; };
      r.setProfile(profile); r.prepare(); const told = [...said], at = r.profile; r.draw(image); const shown = read();
      const same = (name: string, level = "complet") => { r.setProfile(name, level); const a = read(); return a.every((v, i) => v === shown[i]); };
      const like = ["film complet", "film allege", "leger complet", "puriste complet"].filter((x) => { const [n, l] = x.split(" "); return same(n!, l); });
      // mémoire : une texture 2× de plus qu'`Anime 90s`, rendue
      r.setProfile("anime90s"); const base = held(); r.setProfile("film"); const more = held() - base; r.setProfile("anime90s"); const after = held() - base; r.setProfile("film", "allege"); const small = held() - base;
      let lit = false; for (let i = 0; i < shown.length; i += 4) if (shown[i]! > 40) { lit = true; break; }
      return { told, at, like, more, after, small, lit, error: gl.getError() };
    }, { how, profile });
    await page.close(); return r;
  };
  const [plain, noFsr, noTexture, noSharp, noAnime, other] = await Promise.all([run("", "film"), run("fsr", "film"), run("texture", "film"), run("nettete", "film"), run("anime90s", "film"), run("nettete", "anime90s")]);
  assert.deepEqual([plain.told, plain.at, plain.like], [[], "film", ["film complet"]]); assert.deepEqual([plain.more, plain.after, plain.small], [1440 * 960 * 4, 0, 0]);
  for (const r of [noFsr, noTexture]) { assert.ok(r.told.length >= 1 && r.told.every((x: string) => x === "film → allege"), String(r.told)); assert.equal(r.at, "film"); assert.deepEqual(r.like, ["film complet", "film allege"]); }
  assert.equal(noFsr.told.length, 1, "dit une fois");
  assert.deepEqual([noSharp.told, noSharp.at], [["film → leger"], "leger"]); assert.ok(noSharp.like.includes("leger complet") && !noSharp.like.includes("puriste complet"));
  assert.deepEqual([noAnime.told.filter((x: string) => x.includes("→")), noAnime.at], [["anime90s → leger"], "film"]);   // son piqué vertical est refusé avec lui
  assert.deepEqual([other.told, other.at], [["film → leger"], "anime90s"]);
  for (const r of [plain, noFsr, noTexture, noSharp, noAnime, other]) assert.deepEqual([r.lit, r.error], [true, 0]);
});
