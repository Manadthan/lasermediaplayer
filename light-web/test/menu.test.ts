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
import { MenuClock } from "../src/core/menuclock.ts";
import { rgba } from "../src/core/yuv.ts";
import { walk } from "./menuwalk.ts";
import { shorten } from "./shorten.ts";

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
    image: async (d) => { images.push({ ...d, data: d.data.slice() }); }, drawing: () => {}, wanted: (t, c) => target(t, c) !== null, bonus: () => assert.fail("titre inconnu"), sound: () => {}, log: () => {},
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
  // FEAT-089 : volume de cinq épisodes, le titre 8 n'a que le générique en commun avec eux
  await withSource(iso, async (x) => { const five = await (await Disc.open(x, "DBZ_VOL_23.iso")).targets(); assert.equal(five(8, 1), null); assert.equal(five(1, 6)!.episode.title, 4); }, [[16 * 2048 + 48, Buffer.from("23")]]);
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

/** Son du menu racine tel que la page le jouera : blocs à leur place, sur [seconds] ; [paced] : à l'heure. */
async function listen(name: string, seconds: number, paced: boolean, act?: (s: MenuSession, t: number) => void) {
  return withSource(`${dir}/${name}.iso`, async (source) => {
    const quit = new AbortController(), blocks: { sample: number; n: number; at: number }[] = [], cut: number[] = [], images: { at: number; pts: number }[] = [], left: number[] = [], right: number[] = [], t0 = performance.now(); let n = 0, reads = 0;
    const s = new MenuSession(nav, new MenuReader({ size: source.size, read: (p, l) => { reads++; return source.read(p, l); } }, quit.signal), dec, {
      image: async (d) => { images.push({ at: performance.now() - t0, pts: d.pts }); }, drawing: () => {}, buttons: () => {}, wanted: () => true, bonus: () => {}, log: () => {},
      sound: (b) => { if (!b) { cut.push(performance.now() - t0); return; } blocks.push({ sample: b.sample, n: b.channels[0]!.length, at: performance.now() - t0 }); left.push(...b.channels[0]!); right.push(...(b.channels[1] ?? b.channels[0]!)); if (!paced && (n += 1536) >= seconds * 48_000) quit.abort(); },
    }, quit.signal, paced);
    if (paced) { s.heard(t0); setTimeout(() => quit.abort(), seconds * 1000); act?.(s, t0); }
    await assert.rejects(s.run(), /abort/i); return { blocks, cut, images, left, right, reads };
  });
}
/** Paquets AC-3 bruts du menu racine, lus par ffmpeg. */
async function asFfmpeg(name: string, seconds: number) {
  return withSource(`${dir}/${name}.iso`, async (source) => {
    await nav.open(new MenuReader(source, new AbortController().signal)); let rooted = false; const es: Uint8Array[] = []; let bytes = 0;
    while (bytes < seconds * 60_000) { const e = await nav.next(); if (e < 0) break;                                    // fin de l'extrait
      if (!rooted && (e === EVENT.nav || e === EVENT.highlight) && !nav.buttons.length) { rooted = await nav.root(); es.length = bytes = 0; continue; }
      const b = nav.sector; if (e === EVENT.block && b[14 + (b[13]! & 7) + 3] === 0xbd) { const o = 14 + (b[13]! & 7), p = o + 9 + b[o + 8]!; if (b[p] === 0x80) { es.push(b.slice(p + 4, o + 6 + b[o + 4]! * 256 + b[o + 5]!)); bytes += es.at(-1)!.length; } }
      if (e === EVENT.cell && bytes > 24_000 * seconds) break; }
    nav.close();
    const raw = execFileSync("ffmpeg", ["-v", "fatal", "-f", "ac3", "-i", "-", "-ac", "2", "-f", "f32le", "-c:a", "pcm_f32le", "-"], { input: Buffer.concat(es), maxBuffer: 1 << 30 });
    return new Float32Array(raw.buffer.slice(raw.byteOffset, raw.byteOffset + raw.length));
  });
}
test("FEAT-089 A1 : musique des menus de GT, Spin City, Dragon Box US et du film 4 = ffmpeg, 10 s", { skip: skipReference }, async () => {
  for (const name of ["DBGT_01", "SPIN_CITY_SEASON_1_DISC_1", "DRAGON_BOX_S1_D1", "DSSD10374"]) {
    // film 4 : 10 s de silence, puis la musique
    const s = name === "DSSD10374" ? 20 : 10, { left, right, blocks } = await listen(name, s, false), want = await asFfmpeg(name, s + 1); let worst = 0, loud = 0;
    assert.ok(left.length >= s * 48_000 && want.length >= 2 * left.length, `${name} : ${left.length} échantillons, ffmpeg ${want.length / 2}`);
    for (let i = 0; i < left.length; i++) { worst = Math.max(worst, Math.abs(left[i]! - want[2 * i]!), Math.abs(right[i]! - want[2 * i + 1]!)); loud = Math.max(loud, Math.abs(left[i]!)); }
    const holes = blocks.filter((b, i) => i && b.sample !== blocks[i - 1]!.sample + blocks[i - 1]!.n).length;
    console.log(`  ${name} : écart max ${(worst * 32768).toFixed(3)} / 32768, crête ${loud.toFixed(2)}, ${holes} trous`);
    assert.ok(worst <= 1 / 32768 && loud > 0.01, name); assert.equal(holes, 0, name);
  }
});
test("FEAT-089 S1 : musique calée sur l'image, à l'heure, sans lire plus que nécessaire", { skip: skipReference, timeout: 60_000 }, async () => {
  for (const [name, seconds] of [["DBGT_01", 5], ["DRAGON_BOX_S1_D1", 5]] as const) {
    const cpu = process.cpuUsage(), { blocks, images, cut } = await listen(name, seconds, true), used = process.cpuUsage(cpu);
    // livrée avant d'être entendue, et jamais plus de 2 s d'avance
    const early = blocks.map((b) => b.sample / 48 - b.at).slice(1); console.log(`  ${name} : avance de ${Math.min(...early).toFixed(0)} à ${Math.max(...early).toFixed(0)} ms, ${blocks.length} trames, ${images.length} images, ${Math.round((used.user + used.system) / seconds / 10_000)} % d'un cœur`);
    assert.ok(Math.min(...early) > 40 && Math.max(...early) < 2_500); assert.ok(Math.abs(blocks.length * 32 - seconds * 1000) < 2_500); assert.ok(images.length >= 1);
    assert.ok(blocks.every((b, i) => !i || b.sample >= blocks[i - 1]!.sample + blocks[i - 1]!.n), "superposition"); assert.equal(cut.length <= 2, true);
  }
});
test("FEAT-089 S1 : Dragon Box US, une image et 76 s de musique : la boucle s'enchaîne", { skip: skipReference }, async () => {
  const { blocks, images } = await listen("DRAGON_BOX_S1_D1", 100, false), gaps = blocks.slice(1).map((b, i) => (b.sample - blocks[i]!.sample - blocks[i]!.n) / 48).filter(Boolean);
  console.log(`  reprise de la musique après ${gaps.map((g) => g.toFixed(1)).join(", ") || 0} ms`);
  assert.ok(images.length >= 2 && gaps.length <= 1 && gaps.every((g) => g > 0 && g < 150));
});
test("FEAT-089 S2 : un titre hors de la liste se lit dans le menu, avec son son ; le menu revient, à la main ou à la fin", { skip, timeout: 60_000 }, async () => {
  const patch = await shorten([3], 3, true);
  await withSource(iso, async (source) => {
    const quit = new AbortController(), trail: string[] = []; let images = 0, blocks = 0, picked = 0;
    const s = new MenuSession(nav, new MenuReader(source, quit.signal), dec, {
      image: async () => { images++; }, drawing: (d) => { if (d && trail.at(-1)?.startsWith("titre")) trail.push("dessin"); }, wanted: () => false, log: () => {}, sound: (b) => { if (b && ++blocks === 60 && picked === 2) s.root(); },
      bonus: (t) => { trail.push(`titre ${t}`); images = blocks = 0; },
      buttons: (all) => { if (!all.length) return; trail.push(`menu ${all.length}, ${images} images, ${blocks} trames`); picked++; if (picked === 1) setTimeout(() => s.activate(3), 5); else if (picked === 2) setTimeout(() => s.activate(1), 5); else if (picked === 3) setTimeout(() => s.activate(1), 5); else quit.abort(); },
    }, quit.signal, false);
    await assert.rejects(s.run(), /abort/i); console.log(`  ${trail.join(" → ")}`);
    assert.equal(trail.filter((x) => x === "titre 3").length, 2, "lu deux fois : quitté à la main, puis jusqu'au bout"); assert.ok(/^menu \d/.test(trail.at(-1)!) && trail.length === 6, "retour au menu"); assert.ok(!trail.includes("dessin"));
  }, patch);
});
test("FEAT-089 S4 : son illisible : le menu marche, muet, noté une seule fois", { skip: skipReference }, async () => {
  const deaf = new Proxy(dec, { get: (d, k) => { if (k === "ac3") return () => null; const v = Reflect.get(d, k, d) as unknown; return typeof v === "function" ? (v as (...a: unknown[]) => unknown).bind(d) : v; } });
  await withSource(`${dir}/DBGT_01.iso`, async (source) => {
    const quit = new AbortController(), said: string[] = []; let images = 0, buttons = 0;
    const s = new MenuSession(nav, new MenuReader(source, quit.signal), deaf, { image: async () => { if (++images === 60) quit.abort(); }, drawing: () => {}, wanted: () => true, bonus: () => {}, sound: (b) => assert.equal(b, null), log: (l) => said.push(l), buttons: (all) => { buttons = Math.max(buttons, all.length); } }, quit.signal, false);
    await assert.rejects(s.run(), /abort/i); assert.deepEqual([images, buttons, said], [60, 3, ["son du menu illisible : menu muet"]]);
  });
});
test("FEAT-089 S1 : boucle sans blanc ni superposition ; un choix fait taire l'ancien menu", () => {
  const c = new MenuClock(); c.start(30_000, 1_000); assert.equal(c.due(30_000), 1_000); c.covers(120_000); c.seam();
  c.start(30_000, 1_900); assert.equal(c.due(30_000), 2_000, "boucle : à la fin de la précédente"); c.covers(120_000); assert.equal(c.end, 3_000); c.seam();
  c.start(121_000, 2_900); assert.ok(Math.abs(c.due(121_000) - 3_011.1) < 0.1, "suite : même horloge"); c.covers(130_000); c.seam(); c.start(30_000, 5_000); assert.equal(c.due(30_000), 5_000, "réseau en retard");
  c.reset(); c.start(9, 5_100); assert.equal(c.due(9), 5_100);
});
