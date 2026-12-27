/** FEAT-088 A1-A3, A5, A6 — menus des vrais disques : le moteur de la page contre celui de Light (`DvdMenuReferenceTest`) et contre ffmpeg. */
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { open } from "node:fs/promises";
import { before, test } from "node:test";
import type { ByteSource } from "../src/core/bytes.ts";
import type { Decoded, Decoder } from "../src/core/decoder.ts";
import { Demuxer } from "../src/core/demux.ts";
import { Disc } from "../src/core/disc.ts";
import { BROKEN, EVENT, Handoff, MenuReader, MenuSession, Navigator, type MenuButton } from "../src/core/menu.ts";
import { rgba } from "../src/core/yuv.ts";
import { walk } from "./menuwalk.ts";

const iso = process.env.LIGHT_ISO ?? "", dir = process.env.LIGHT_EXTRACTS ?? "", reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.menus`;
const skip = existsSync(iso) ? false : "ISO absent", skipReference = existsSync(iso) && existsSync(dir) && existsSync(reference) ? false : "ISO, extraits ou relevé de Light absents";
let nav: Navigator, dec: Decoder;
before(async () => {
  Object.assign(globalThis, { self: { location: { href: "file:///" } }, WorkerGlobalScope: class {} });
  const bytes = (n: string) => { const b = readFileSync(new URL(`../build/${n}`, import.meta.url)); return b.buffer.slice(b.byteOffset, b.byteOffset + b.length) as ArrayBuffer; };
  nav = await Navigator.load(bytes("menu.wasm")); dec = await (await import("../src/core/decoder.ts")).Decoder.open(bytes("decoder.wasm"));
});
/** Fichier local qui répond plus tard, comme Drive ; [patch] : octets changés. */
async function withSource<T>(path: string, use: (s: ByteSource) => Promise<T>, patch: [number, Uint8Array][] = []): Promise<T> {
  const f = await open(path), size = (await f.stat()).size;
  const read = async (p: number, n: number) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); for (const [at, v] of patch) for (let i = 0; i < v.length; i++) if (at + i >= p && at + i < p + n) b[at + i - p] = v[i]!; await new Promise((ok) => setImmediate(ok)); return b; };
  try { return await use({ size, read }); } finally { await f.close(); }
}
interface Seen { images: Decoded[]; buttons: MenuButton[]; bytes: number; to: { title: number; chapter: number } }
/** Une séance entière : à chaque nouveau menu, le bouton suivant de [path]. */
async function visit(source: ByteSource, disc: Disc, path: number[], signal = new AbortController().signal): Promise<Seen> {
  const reader = new MenuReader(source, signal), target = await disc.targets(), images: Decoded[] = [], left = [...path]; let buttons: MenuButton[] = [], bytes = 0, page = "";
  const session = new MenuSession(nav, reader, dec, {
    image: async (d) => { images.push({ ...d, data: d.data.slice() }); }, drawing: () => {}, wanted: (t, c) => target(t, c) !== null, unknown: () => assert.fail("titre inconnu"),
    buttons: (all) => { const now = JSON.stringify(all); bytes ||= all.length ? reader.bytes : 0; if (!all.length || now === page) return; page = now; buttons = all; const b = left.shift(); if (b) setTimeout(() => session.activate(b), 5); },
  }, signal, false);
  return { to: await session.run(), images, buttons, bytes };
}

test("FEAT-088 A1 : menus, boutons, titres, secteurs et surbrillance de cinq disques = Light", { skip: skipReference }, async () => {
  const want = readFileSync(reference, "utf8").split("== ").filter(Boolean).map((x) => x.trimEnd().split("\n")); let menus = 0, titles = 0, drawn = 0;
  assert.deepEqual(want.map((w) => w[0]), ["VOL18", "DBGT_01", "SPIN_CITY_SEASON_1_DISC_1", "DRAGON_BOX_S1_D1", "DSSD10374"]);
  for (const [name, ...lines] of want) {
    const got = await withSource(name === "VOL18" ? iso : `${dir}/${name}.iso`, (s) => walk(nav, s));
    assert.deepEqual(got, lines, name);
    menus += got.filter((l) => / M /.test(l)).length; titles += got.filter((l) => / T /.test(l)).length; drawn += got.filter((l) => /:\w+$/.test(l)).length;
  }
  assert.ok(menus >= 50 && titles >= 50 && drawn >= 50, `${menus} menus, ${titles} titres, ${drawn} dessins`);
});

test("FEAT-088 A2 : Vol. 18, chaque bouton mène au bon épisode, « tout lire » au bon endroit", { skip }, () => withSource(iso, async (source) => {
  const disc = await Disc.open(source, "DBZ_VOL_18.iso"), target = await disc.targets(), at = (t: number, c: number) => { const x = target(t, c); return x && [x.episode.number, x.chapter]; };
  assert.ok(disc.hasMenu);
  const all: number[] = [];
  for (const path of [[3, 1], [3, 2], [3, 3], [3, 5, 1], [3, 5, 2], [3, 5, 3], [1], [2]]) { const { to, bytes } = await visit(source, disc, path); all.push(target(to.title, to.chapter)!.episode.number); assert.ok(bytes < 15e6, `${bytes} octets avant le menu`); }
  assert.deepEqual(all, [103, 104, 105, 106, 107, 108, 103, 103]);
  assert.deepEqual([1, 5, 6, 11, 30].map((c) => at(1, c)), [[103, 1], [103, 5], [104, 1], [105, 1], [108, 5]]);
  assert.equal(target(99, 1), null);
}));
test("FEAT-088 A2, S6 : autres disques ; menus vides de Kai et Saint Seiya", { skip: skipReference }, async () => {
  const of = <T>(n: string, use: (d: Disc) => Promise<T>) => withSource(`${dir}/${n}.iso`, async (s) => use(await Disc.open(s, `${n}.iso`)));
  for (const n of ["DBZ_KAI_C1D1", "DBZ_KAI_C1D9", "SAINT_SEIYA_SANCTUAIRE_VOL_1", "SAINT_SEIYA_SANCTUAIRE_VOL_6"]) assert.equal(await of(n, async (d) => d.hasMenu), false, n);
  for (const [n, want] of Object.entries({
    DBGT_01: [[3, 1, 1, 1], [8, 1, 6, 1], [1, 1, 1, 1]], DRAGON_BOX_S1_D1: [[25, 1, 1, 1], [25, 6, 2, 1], [25, 31, 7, 1]], SPIN_CITY_SEASON_1_DISC_1: [[3, 1, 3, 1], [15, 1, 15, 1]], DSSD10374: [[1, 1, 1, 1], [2, 4, 2, 4]],
  })) await of(n, async (d) => { assert.ok(d.hasMenu, n); const to = await d.targets(); for (const [t, c, episode, chapter] of want) { const x = to(t!, c!); assert.deepEqual(x && [x.episode.number, x.chapter], [episode, chapter], `${n} titre ${t} chapitre ${c}`); } });
});

test("FEAT-088 A3 : image de trois menus = ffmpeg", { skip: skipReference }, async () => {
  for (const [path, open] of [[iso, []], [`${dir}/DBGT_01.iso`, []], [`${dir}/DSSD10374.iso`, [1]]] as [string, number[]][]) await withSource(path, async (source) => {
    await nav.open(new MenuReader(source, new AbortController().signal));
    let rooted = false, whole = false; const go = async () => { for (;;) { const e = await nav.next(), n = nav.buttons.length; if (!n && !rooted && (e === EVENT.nav || e === EVENT.highlight)) { rooted = await nav.root(); continue; } if (e === EVENT.nav && n) return; if (e === EVENT.still) nav.skipStill(); } };
    await go(); for (const b of open) { await nav.activate(b); await go(); }
    const sectors = [nav.sector.slice()], images: Uint8Array[] = [], es: Uint8Array[] = []; let size = { width: 0, height: 0 }; const keep = (d: Decoded | null) => { if (d) { size = { width: d.width, height: d.height }; images.push(d.data.slice()); } };
    for (let i = 0; i < 480; i++) { const e = await nav.next(); if (e === EVENT.block || e === EVENT.nav) sectors.push(nav.sector.slice()); else if (e === EVENT.still || e === EVENT.cell) { whole = true; break; } }
    nav.close(); dec.flush();
    const demux = new Demuxer({ cellAt: () => 0, cells: [{ offset: 0 }] }, (p) => { es.push(p.data); keep(dec.decode(p.data, p.pts)); });
    demux.resync(); for (const s of sectors) demux.feed(0, s, 0); if (whole) demux.flush(); for (let d = dec.drain(); d; d = dec.drain()) keep(d); dec.flush();
    const ffmpeg = execFileSync("ffmpeg", ["-v", "error", "-flags", "+bitexact", "-idct", "simple", "-f", "mpegvideo", "-i", "-", "-f", "rawvideo", "-pix_fmt", "yuv420p", "-fps_mode", "passthrough", "-"], { input: Buffer.concat([...es, Buffer.of(0, 0, 1, 0xb7)]), maxBuffer: 1 << 30 });
    const n = (size.width * size.height * 3) / 2; assert.ok(images.length >= 1); assert.equal(ffmpeg.length, images.length * n, path);
    images.forEach((x, i) => assert.ok(ffmpeg.subarray(i * n, (i + 1) * n).equals(x), `${path}, image ${i}`));
  });
});
test("FEAT-088 : couleurs de l'image, BT.601 et BT.709", () => {
  const paint = (y: number, u: number, v: number, bt709 = false) => { const out = new Uint8ClampedArray(16); rgba({ data: Uint8Array.of(y, y, y, y, u, v), width: 2, height: 2, bt709 }, out); return [...out.subarray(12)]; };
  assert.deepEqual([paint(16, 128, 128), paint(235, 128, 128), paint(82, 90, 240), paint(145, 54, 34), paint(41, 240, 110)], [[0, 0, 0, 255], [255, 255, 255, 255], [255, 1, 0, 255], [0, 255, 1, 255], [0, 0, 255, 255]]);
  assert.deepEqual(paint(63, 102, 240, true), [255, 1, 0, 255]);
});

test("FEAT-088 : boutons invisibles avant les annonces (FEAT-062)", () => {
  const h = new Handoff(); h.shown = true; assert.equal(h.onTitle(true), "root"); assert.equal(h.onTitle(true), "stay"); h.shown = true; assert.equal(h.onTitle(true), "player");
  const chosen = new Handoff(); chosen.onChosen(); assert.equal(chosen.onTitle(false), "stay"); assert.equal(chosen.onTitle(true), "player");
});

test("FEAT-088 A5 : menu abîmé, commandes en boucle, réseau perdu, menu quitté", { skip, timeout: 30_000 }, async () => {
  const files = await withSource(iso, async (s) => (await Disc.open(s, "x") as unknown as { files: Map<string, { sector: number; length: number }> }).files), at = (n: string) => files.get(n)!.sector * 2048;
  const b = await withSource(iso, async (s) => Buffer.from(await s.read(at("VTS_01_0.IFO"), files.get("VTS_01_0.IFO")!.length)));
  const table = b.readUInt32BE(0xd0) * 2048, unit = table + b.readUInt32BE(table + 12), root = unit + b.readUInt32BE(unit + 12), command = root + b.readUInt16BE(root + 0xe4) + 8;
  const broken: Record<string, [number, Uint8Array][]> = {
    "commandes qui renvoient à elles-mêmes": [[at("VTS_01_0.IFO") + command, Buffer.from("2004000000000001", "hex")]],
    "menus effacés": [[at("VIDEO_TS.VOB"), new Uint8Array(files.get("VIDEO_TS.VOB")!.length)], [at("VTS_01_0.VOB"), new Uint8Array(files.get("VTS_01_0.VOB")!.length)]],
  };
  for (const [what, patch] of Object.entries(broken)) await withSource(iso, async (s) => assert.rejects(visit(s, await Disc.open(s, "x"), []), { message: BROKEN }, what), patch);
  await withSource(iso, async (s) => {
    const d = await Disc.open(s, "x"); let reads = 0;
    await assert.rejects(visit({ size: s.size, read: (p, n) => (++reads > 2 ? Promise.reject(new Error("coupé")) : s.read(p, n)) }, d, []), /coupé/);
    const quit = new AbortController(); setTimeout(() => quit.abort(), 300); await assert.rejects(visit(s, d, [], quit.signal), /abort/i);
    assert.equal((await visit(s, d, [1])).to.title, 1, "le moteur sert encore après chaque panne");
  });
});

test("FEAT-088 A6 : 300 ouvertures et fermetures, mémoire du moteur stable", { skip, timeout: 60_000 }, () => withSource(iso, async (source) => {
  const disc = await Disc.open(source, "x"); let after5 = 0;
  for (let i = 1; i <= 20; i++) { await visit(source, disc, [1]); if (i === 5) after5 = nav.memory; }
  assert.equal(nav.memory, after5);
  for (let i = 0; i < 280; i++) { await nav.open(new MenuReader(source, new AbortController().signal)); await nav.next(); await nav.root(); await nav.next(); nav.close(); }       // une fuite de 30 Ko par menu se verrait
  assert.equal(nav.memory, after5);
}));
