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
    const frame = { buffer: bytes(yuv).buffer, width: info.width, height: info.height, pts: 0, duration: 0, bt709: false };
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

test("Anime 90s refusé par le navigateur : image en Puriste et raison donnée", { skip, timeout: 60_000 }, async () => {
  const r = await compare(shots[0]!, "refused");
  assert.equal(r.profile, "puriste"); assert.equal(r.refused.length, 1); assert.match(r.refused[0], /mémoire d'image/);
  assert.deepEqual(r.anime, r.purist);
});
