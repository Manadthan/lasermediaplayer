/** FEAT-078 A1, A2 — chapitres, point de reprise, « Vu », avancement et filtres contre light-core (LIGHT_WEB_REFERENCE) ; stockage abîmé ou plein. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { Disc, type Episode } from "../src/core/disc.ts";
import { keyOf, keysOf, Progress, seenAt, sum, type Shelf } from "../src/core/progress.ts";
import { Timeline } from "../src/core/timeline.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.progress`, dir = process.env.LIGHT_EXTRACTS ?? "", skip = existsSync(reference) && dir ? false : "référence light-core absente";
const lines = () => readFileSync(reference, "utf8").split("\n").filter(Boolean).map((l) => l.split("\t"));
const shelf = (content: Record<string, unknown> = {}): Shelf & { all: Record<string, unknown> } => ({ all: content, read: (k) => content[k] ?? null, write: (k, v) => { content[k] = JSON.parse(JSON.stringify(v)) as unknown; } });
const numbers = (s: string) => s.split(" ").filter(Boolean).map(Number);

test("FEAT-078 A1 : chapitre de chaque cellule et clé de chaque épisode, sur tous les disques = light-core", { skip }, async () => {
  const discs = new Map<string, string[][]>(); let count = 0, odd = 0;
  for (const l of lines()) if (l[0] === "episode" || l[0] === "title") discs.set(l[1]!, [...(discs.get(l[1]!) ?? []), l]);
  for (const [name, want] of discs) {
    const f = await open(`${dir}/${name}.iso`), size = (await f.stat()).size, d = await Disc.open({ size, read: async (p, n) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } }, `${name}.iso`);
    const chapters = async (e: Pick<Episode, "title" | "part">, most: number) => (await d.cells(e)).map((c) => Math.min(c.chapter, most)).join(" ");
    for (const [kind, , number, key, cells] of want) {
      if (kind === "title") { assert.equal(await chapters({ title: Number(key) }, Infinity), cells, `${name} titre ${key}`); count++; continue; }
      const e = d.episodes.find((x) => x.number === Number(number) && x.kind !== "title");
      if (!e) { odd++; continue; }
      assert.equal(await chapters(e, 5), cells, `${name} épisode ${number}`); assert.equal(keyOf(e), Number(key)); count++;
    }
    await f.close();
  }
  console.log(`A1 : ${count} épisodes et titres sur ${discs.size} disques`); assert.equal(odd, 0); assert.ok(count > 600);
});

test("FEAT-078 A1 : point gardé, « Vu », avancement, filtres = light-core", { skip }, () => {
  let points = 0, volumes = 0;
  for (const [k, ...v] of lines()) {
    if (k === "point") {
      const starts = numbers(v[0]!), of = Number(v[1]), at = Number(v[2]), p = new Progress(shelf()); p.learn("f", "d", [103]);
      p.update("f", 103, at, of, seenAt("dbz", starts, of), "fr_vf");
      assert.deepEqual([p.point("d", 103) !== null, p.seen("d", 103)], [v[3] === "true", v[4] === "true"], v.join(" ")); points++;
      if (starts.length <= 5) assert.equal(seenAt("title", starts, of), seenAt("dbz", starts, of)); else assert.equal(seenAt("title", starts, of), 0.95 * of);
    } else if (k === "volume") {
      const [file, id, keys, seen, resumed, watched, total, resume, going, unseen] = v as [string, string, string, string, string, string, string, string, string, string];
      const p = new Progress(shelf()), all = keys ? numbers(keys) : null, key = (i: number) => (all ?? Array.from({ length: 99 }, (_, x) => x + 1))[i]!;
      if (id !== "null") { p.learn(file, id, all); for (const i of numbers(seen)) p.mark(id, key(i), true); for (const i of numbers(resumed)) p.update(file, key(i), 60_000, 1e6, 1e6, "fr_vf"); }
      const s = p.of(file);
      assert.deepEqual([s.seen, s.resume, p.matches(file, "going")], [Number(watched), resume === "true", going === "true"], v.join(" "));
      if (id !== "null") assert.equal(s.total, Number(total));                                                    // jamais ouvert : pas de total, rien à montrer
      assert.equal(p.matches(file, "unseen"), all || !seen || id === "null" ? unseen === "true" : false); volumes++;                 // écart voulu : film vu
    }
  }
  assert.ok(points >= 30 && volumes >= 15);
});

test("FEAT-078 S1, S3, S4 : deux disques en cours, effacer, marquer, coffret, garder d'une ouverture à l'autre", () => {
  const box = shelf(), p = new Progress(box);
  p.learn("a.iso", "A", [103, 104]); p.learn("b.iso", "B", null);
  p.update("a.iso", 103, 754_000, 1_480_000, 1_448_000, "fr_vf"); p.update("b.iso", 1, 3_000_000, 5_400_000, 5_130_000, "dvd:0");
  const q = new Progress(box);                                                                                     // page rouverte
  assert.deepEqual(q.point("A", 103), { ms: 754_000, track: "fr_vf" }); assert.deepEqual(q.point("B", 1), { ms: 3_000_000, track: "dvd:0" });
  assert.deepEqual(q.known("a.iso")?.last, { key: 103, ms: 754_000, of: 1_480_000 });
  q.learn("a.iso", "A", [103, 104]); assert.equal(q.known("a.iso")?.last?.key, 103);                                // rouvrir le disque n'oublie rien
  q.update("a.iso", 103, 1_450_000, 1_480_000, 1_448_000, "fr_vf"); assert.equal(q.point("A", 103), null); assert.ok(q.seen("A", 103)); assert.equal(q.known("a.iso")?.last, undefined);
  assert.deepEqual(sum([q.of("a.iso"), q.of("b.iso")]), { seen: 1, total: 2, resume: true });
  q.update("a.iso", 103, 60_000, 1_480_000, 1_448_000, "fr_vf"); assert.ok(q.seen("A", 103), "revoir le début ne démarque pas");
  q.mark("A", 103, false); q.clear("a.iso", 103); assert.deepEqual(q.of("a.iso"), { seen: 0, total: 2, resume: false }); assert.ok(q.of("b.iso").resume);
  q.adopt("A", 104, { ms: 20_000, track: "" }); q.adopt("A", 104, { ms: 99_000, track: "" }); assert.equal(q.point("A", 104)!.ms, 20_000);
  assert.equal(keysOf([]), null);
});

test("FEAT-078 A2 : stockage abîmé ou plein, sans plantage", () => {
  for (const bad of [7, "x", [1], { A: null, B: 3, C: { points: { 1: null, 2: { ms: "x" } }, seen: "non" } }]) {
    const p = new Progress(shelf({ progress: bad, known: bad })); assert.equal(p.point("C", 1), null); assert.equal(p.point("C", 2), null); assert.equal(p.seen("C", 1), false);
    p.learn("f", "C", [1]); p.update("f", 1, 20_000, 1e6, 1e6, "fr_vf"); assert.equal(p.point("C", 1)!.ms, 20_000);
  }
});
