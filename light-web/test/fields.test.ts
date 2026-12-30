/** FEAT-080 A1, A2, A5 — décisions d'image contre light-core (LIGHT_WEB_REFERENCE), mesures du décodeur sur les vrais disques, repli. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { firstRung, LABELS, lower, PROFILES, rungName, type Rung } from "../src/core/image.ts";
import { FieldChooser, FieldHistory, Governor, GrainHistory, LumaGrid, SoftEdges, WholeFrames } from "../src/core/fields.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.fields`, skip = existsSync(reference) ? false : "référence light-core absente";

test("FEAT-095 : LumaGrid partagé = scan direct et sameDrawing exige 0 peigne + inside >> across", () => {
  const w = 96, h = 72;
  const pic = (seed: number) => Uint8Array.from({ length: w * h }, (_, i) => ((i * 37 + seed * 91) ^ (i >> 3)) & 255);
  const directH = new FieldHistory(), sharedH = new FieldHistory(), directG = new GrainHistory(), sharedG = new GrainHistory(), grid = new LumaGrid();
  for (const [i, seed, prog] of [[0, 1, false], [1, 1, false], [2, 2, false], [3, 2, true], [4, 2, true]] as const) {
    const pts = i * 3600, luma = pic(seed);
    grid.sample(w, h, luma);
    assert.equal(directH.follows(pts, w, h, luma), sharedH.followsGrid(pts, grid));
    directG.frame(pts, prog, w, h, luma); sharedG.frameGrid(pts, prog, grid);
    assert.equal(directG.step(true), sharedG.step(true));
  }
  const c = new FieldChooser();
  const same = { inside: 400, across: 10, detailed: 900, moving: 100, movingInside: 95, combed: 0 };
  const combed = { inside: 400, across: 10, detailed: 900, moving: 100, movingInside: 95, combed: 1 };
  const across = { inside: 10, across: 400, detailed: 900, moving: 100, movingInside: 5, combed: 0 };
  const seq = [same, combed, across, same];
  for (let i = 0; i <= seq.length; i++) c.decoded(i * 3600, i === 0 ? null : seq[i - 1]!);
  assert.equal(c.sameDrawing(0), true);
  assert.equal(c.sameDrawing(0), true);
  assert.equal(c.sameDrawing(3600), false);
  assert.equal(c.sameDrawing(7200), false);
  assert.equal(c.sameDrawing(10800), true);
});

test("FEAT-080 A1 : trame, image entière, image d'avant, grain et piqué = light-core", { skip }, () => {
  let c = new FieldChooser(), w = new WholeFrames(), s = new SoftEdges(), h = new FieldHistory(), g = new GrainHistory();
  const seen: Record<string, number> = {}, count = (k: string) => { seen[k] = (seen[k] ?? 0) + 1; }, pts = (us: string) => (Number(us) * 9) / 100;
  for (const line of readFileSync(reference, "utf8").split("\n").filter(Boolean)) {
    const [k, ...v] = line.split("\t") as [string, ...string[]];
    if (k === "scene") { c = new FieldChooser(); w = new WholeFrames(); s = new SoftEdges(); h = new FieldHistory(); g = new GrainHistory(); }
    if (k === "reset") { c.reset(); w.reset(); }
    if (k === "votes") {
      const n = v[1] === "-" ? null : v[1]!.split(" ").map(Number) as [number, number, number, number, number, number], votes = n && { inside: n[0], across: n[1], detailed: n[2], moving: n[3], movingInside: n[4], combed: n[5] };
      w.decoded(pts(v[0]!), votes); c.decoded(pts(v[0]!), votes);
      const got = [c.keepBottom(pts(v[2]!)), w.whole(pts(v[2]!)), w.proven].map(String);
      assert.deepEqual(got, v.slice(3), line); count(`trame ${got[0]}`); count(`entière ${got[1]}`);
    }
    if (k === "edges") { s.decoded(v[0] === "-" ? null : Uint16Array.from(v[0]!.split(" ").map(Number))); s.image(v[1] === "true"); assert.ok(Math.abs(s.strength - Number(v[2])) < 1e-5, `${s.strength} ${v[2]}`); count(`piqué ${s.strength > 0}`); }
    if (k === "image") {
      const luma = Uint8Array.from(Buffer.from(v[7]!, "base64")), field = v[1] === "true", what = v[2], active = v[3] === "true";
      if (what === "4") g.seek(); if (what === "5") g.forget();
      let follows = false; if (field) follows = h.follows(pts(v[0]!), 48, 36, luma); else h.reset();
      g.frame(pts(v[0]!), !field, 48, 36, luma);
      const got = [String(follows), g.step(active).toUpperCase(), g.step(active).toUpperCase()]; assert.deepEqual(got, v.slice(4, 7), line.slice(0, 80)); count(`suite ${got[0]}`); count(got[1]!);
    }
  }
  console.log(`A1 : ${JSON.stringify(seen)}`); assert.ok(Object.keys(seen).length === 11 && Object.values(seen).every((n) => n > 10), "tous les cas sont essayés");
});

test("FEAT-080 A5 : repli après 25 s à plus de 2 % d'images perdues, jamais pour une pause ou une mise en mémoire", () => {
  const run = (part: number, stop = -1) => { const g = new Governor(); let lost = 0, shown = 0; for (let t = 0; t <= 60_000; t += 40) { if (t % 1000 < 1000 * part) lost++; else shown++; const p = g.tick(t, stop < 0 || t % stop !== 0, lost, shown); if (p !== null) return [t, Math.round(p)]; } return null; };
  assert.deepEqual(run(0.08), [25_000, 8]); assert.equal(run(0), null); assert.equal(run(0.08, 20_000), null);
});

test("FEAT-099 A5 : image suivante connue, une image entière isolée ne l'est plus, une suite le reste", () => {
  const c = new FieldChooser(), v = (combed: number) => ({ inside: 400, across: 10, detailed: 900, moving: 300, movingInside: 290, combed });
  [null, v(1), v(0), v(1), v(0), v(0), v(0), v(1)].forEach((x, i) => c.decoded(i * 3600, x));
  assert.deepEqual([0, 1, 2, 3, 4, 5, 6].map((i) => c.sameRun(i * 3600)), [false, false, false, true, true, true, false]); assert.equal(c.sameDrawing(3600), true);
});

test("FEAT-098 A5 : cran par cran, dans l'ordre ; le cran qui a tenu est repris, un nouveau choix repart du moyen, ou du complet s'il est forcé", () => {
  const order: string[] = []; let r: Rung | null = firstRung("anime4k", null, "moyen");
  // l'appareil perd 8 % d'images jusqu'à Léger, puis tient
  for (let g = new Governor(), lost = 0, shown = 0, t = 0; t <= 200_000 && r; t += 40) {
    const slow = r.profile !== "leger" && r.profile !== "puriste"; if (slow && t % 1000 < 80) lost++; else shown++;
    if (order.at(-1) !== rungName(r)) order.push(rungName(r));
    if (g.tick(t, true, lost, shown) !== null) r = lower(r);
  }
  assert.deepEqual(order, ["Anime4K (moyen)", "Anime4K (allégé)", "Anime 90s", "Léger"]);
  assert.equal(lower({ profile: "puriste", level: "complet" }), null); assert.deepEqual(lower({ profile: "leger", level: "complet" }), { profile: "puriste", level: "complet" });
  const held: Rung = JSON.parse(JSON.stringify({ profile: "anime4k", level: "moyen" }));
  assert.deepEqual(firstRung("anime4k", held, "moyen"), held); assert.equal(firstRung("anime4k", { profile: "leger", level: "complet" }, "moyen").profile, "leger");
  assert.deepEqual(firstRung("anime4k", null, "moyen"), { profile: "anime4k", level: "moyen" }); assert.deepEqual(firstRung("anime90s", held, "moyen"), { profile: "anime90s", level: "complet" });
  assert.deepEqual(firstRung("anime4k", { profile: "x", level: "y" } as unknown as Rung, "moyen"), { profile: "anime4k", level: "moyen" });
  // forcé : le complet, quoi qu'ait tenu l'appareil ; sans effet sur les autres filtres ; refusé par le navigateur, il laisse la place au moyen
  assert.deepEqual(firstRung("anime4k", held, "complet"), { profile: "anime4k", level: "complet" }); assert.deepEqual(firstRung("leger", held, "complet"), { profile: "leger", level: "complet" });
  assert.deepEqual(lower({ profile: "anime4k", level: "complet" }), held);
  // allégé réglé : départ à ce niveau, et le cran d'en dessous est gardé s'il ne tient pas
  assert.deepEqual(firstRung("anime4k", null, "allege"), { profile: "anime4k", level: "allege" }); assert.equal(firstRung("anime4k", lower({ profile: "anime4k", level: "allege" }), "allege").profile, "anime90s");
});

test("FEAT-108 A3 : Film / série, allégé, Léger, Puriste ; aucun autre filtre n'y descend ; chaque épisode repart du complet", () => {
  assert.deepEqual(PROFILES.map((p) => LABELS[p]), ["Puriste", "Léger", "Film / série", "Anime 90s", "Anime4K"]);
  const down = (r: Rung | null) => { const all: string[] = []; for (; r; r = lower(r)) all.push(rungName(r)); return all; };
  assert.deepEqual(down(firstRung("film", null, "moyen")), ["Film / série", "Film / série allégé", "Léger", "Puriste"]);
  assert.deepEqual(down(firstRung("anime90s", null, "moyen")), ["Anime 90s", "Léger", "Puriste"]);
  assert.deepEqual(down({ profile: "anime4k", level: "complet" }), ["Anime4K (complet)", "Anime4K (moyen)", "Anime4K (allégé)", "Anime 90s", "Léger", "Puriste"]);
  assert.deepEqual(firstRung("film", { profile: "anime4k", level: "allege" }, "allege"), { profile: "film", level: "complet" });
});

const dir = process.env.LIGHT_EXTRACTS ?? "";
/** Recalcul indépendant de `vote` : mêmes blocs de 32 × 16, écrit depuis sa description et non depuis le C. */
function votesOf(a: Uint8Array, b: Uint8Array, w: number, h: number, K: { W: number; H: number; EDGE: number; ROWS: number; COLS: number; LINES: number }) {
  const cols = Math.min(K.COLS, Math.floor((w - 2 * K.EDGE) / K.W)); let lines = Math.min(K.LINES, Math.floor((Math.floor(h / 2) - 2 * K.EDGE) / 2)); lines -= lines % K.H;
  const out = { inside: 0, across: 0, detailed: 0, moving: 0, movingInside: 0, combed: 0 }, rows = lines / K.H, block = K.W * K.H;
  for (let r = 0; r < rows; r++) for (let c = 0; c < cols; c++) {
    let same = 0, next = 0, change = 0, comb = 0;
    for (let i = r * K.H; i < (r + 1) * K.H; i++) for (let x = K.EDGE + c * K.W; x < K.EDGE + (c + 1) * K.W; x++) {
      const top = 2 * (K.EDGE + 2 * i), low = a[(top + 1) * w + x]!, a0 = a[top * w + x]!, a1 = a[(top + 2) * w + x]!, b0 = b[top * w + x]!, b1 = b[(top + 2) * w + x]!;
      same += Math.abs(low - ((a0 + a1 + 1) >> 1)); next += Math.abs(low - ((b0 + b1 + 1) >> 1)); change += Math.abs(a0 - b0); comb += Math.max(0, Math.abs(2 * low - a0 - a1) - Math.abs(a0 - a1));
    }
    const sum = same + next; if (sum <= 6 * block) continue;
    out.detailed++; const inside = 10 * (next - same) > 3 * sum, across = 10 * (same - next) > 3 * sum; if (inside) out.inside++; if (across) out.across++;
    if (change <= 8 * block) continue;
    out.moving++; if (inside) out.movingInside++; if (comb > 8 * block) out.combed++;
  }
  out.detailed = Math.max(out.detailed, Math.floor((cols * rows) / 14)); return out;
}

test("FEAT-080 A2 : mesures du décodeur = recalcul indépendant ; Kai en images entières et mou, Saint Seiya désentrelacé, GT et films inchangés", { skip: existsSync(dir) ? false : "extraits des disques absents", timeout: 170_000 }, async () => {
  const [{ Disc }, { Timeline }, { Demuxer }, { SECTOR }, { open }] = await Promise.all([import("../src/core/disc.ts"), import("../src/core/timeline.ts"), import("../src/core/demux.ts"), import("../src/core/bytes.ts"), import("node:fs/promises")]);
  (globalThis as Record<string, unknown>).self ??= { location: { href: "file:///" } }; (globalThis as Record<string, unknown>).WorkerGlobalScope ??= class {};
  const { Decoder } = await import("../src/core/decoder.ts"), wasm = readFileSync(new URL("../build/decoder.wasm", import.meta.url)), c = readFileSync(new URL("../../light/src/main/cpp/lmp_mpeg2.c", import.meta.url), "utf8");
  const known: Record<string, number> = {}, K = (n: string): number => (known[n] ??= Number(Function(`return ${/^#define (\w+)\s+(.+?)(?:\s*\/\*.*)?$/.exec(new RegExp(`^#define ${n}\\s.*$`, "m").exec(c)![0])![2]!.replace(/VOTE_\w+/g, (x) => String(K(x)))}`)()));
  const size = { W: K("VOTE_W"), H: K("VOTE_H"), EDGE: K("VOTE_EDGE"), ROWS: K("VOTE_ROWS"), COLS: K("VOTE_COLS"), LINES: K("VOTE_LINES") }, dec = await Decoder.open(wasm.buffer.slice(wasm.byteOffset, wasm.byteOffset + wasm.byteLength) as ArrayBuffer);
  const seen: Record<string, { images: number; compared: number; whole: number; bottom: number; soft: number; field: number }> = {};
  for (const [name, title, from = 0] of [["DBZ_KAI_C1D1", 6, 0.5], ["SAINT_SEIYA_SANCTUAIRE_VOL_1", 4], ["DBGT_01", 3], ["DSSD10374", 1]] as const) {
    const f = await open(`${dir}/${name}.iso`), source = { size: (await f.stat()).size, read: async (p: number, n: number) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
    const d = await Disc.open(source, `${name}.iso`), t = await Timeline.build(await d.cells(d.episodes.find((e) => e.title === title)!), (s) => source.read(s * SECTOR, SECTOR));
    const pictures: { data: Uint8Array; pts: number }[] = [], demux = new Demuxer(t, (p) => pictures.push(p)); demux.resync(); let v = Math.floor(from * t.sectors), left = 14_000;   // Kai : pas son générique, net
    for (const [start, count] of t.runsFrom(v)) for (let o = 0; o < count && left > 0; ) { const n = Math.min(512, count - o, left), b = await source.read((start + o) * SECTOR, n * SECTOR); for (let i = 0; i < n; i++) demux.feed(v++, b, i * SECTOR); o += n; left -= n; }
    await f.close();
    const whole = new WholeFrames(), chooser = new FieldChooser(), soft = new SoftEdges(), queue: { pts: number; field: number }[] = [], n = (seen[name] = { images: 0, compared: 0, whole: 0, bottom: 0, soft: 0, field: 0 });
    let before: Uint8Array | null = null, last = -1; dec.flush();
    for (const p of pictures) {
      const x = dec.decode(p.data, p.pts); if (!x) continue;
      assert.ok(x.pts > last); last = x.pts; n.images++;
      whole.decoded(x.pts, x.votes); chooser.decoded(x.pts, x.votes); if (!x.field || whole.proven) soft.decoded(dec.edges());
      if (x.votes && before && n.images % 9 === 0) { assert.deepEqual(votesOf(before, x.data, x.width, x.height, size), x.votes, `${name}, image ${n.images}`); n.compared++; }
      before = x.field === 1 ? x.data.slice(0, x.width * x.height) : null;
      queue.push({ pts: x.pts, field: x.field }); if (queue.length < 12) continue;
      const s = queue.shift()!, bottom = s.field === 1 && chooser.keepBottom(s.pts), entire = s.field !== 0 && whole.whole(s.pts);
      if (s.field) n.field++; if (entire) n.whole++; else if (bottom) n.bottom++; soft.image(!s.field || entire); if (soft.strength > 0) n.soft++;
    }
  }
  console.log(`A2 : ${JSON.stringify(seen)}`);
  const kai = seen.DBZ_KAI_C1D1!, seiya = seen.SAINT_SEIYA_SANCTUAIRE_VOL_1!, gt = seen.DBGT_01!, film = seen.DSSD10374!;
  assert.ok(kai.compared > 20 && seiya.compared > 20, "comparaisons"); assert.ok(kai.whole > 0.9 * kai.field, "Kai entier"); assert.ok(kai.soft > 0.8 * kai.images, "Kai mou"); assert.ok(seiya.field > 0.9 * seiya.images && seiya.whole === 0, "Saint Seiya désentrelacé");
  assert.ok(seiya.bottom > 0 && seiya.bottom < seiya.field, "les deux trames servent"); assert.deepEqual([gt.field, film.field, seiya.soft, film.soft], [0, 0, 0, 0]); assert.equal(gt.soft, 0);
});
