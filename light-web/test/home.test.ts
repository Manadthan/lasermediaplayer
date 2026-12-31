/** FEAT-110 A1 à A3 — cases, filtres, tris, compteurs et recherche = `HomeShelf` de light-core, sur les accueils de test/home/cas.txt ; date et identifiant de Drive. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { cdOf, keep, playedAt, pointOf, shelf, type Cd } from "../src/core/cd.ts";
import { Drive, type IsoFile } from "../src/core/drive.ts";
import { EVERYTHING, HomeShelf, TYPES, known, nextSort, offlineFilter, SORTS, STATUSES, toggle, VIEWS, type HomeFilter, type HomeResult, type Kind, type Sort, type Status } from "../src/core/home.ts";
import { arrange, titleOf } from "../src/core/library.ts";
import { Progress, type Known } from "../src/core/progress.ts";
import { US_KEY, usDisc } from "../src/core/us.ts";
import { load } from "./libraries.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.home`, lines = readFileSync(new URL("home/cas.txt", import.meta.url), "utf8").split("\n").filter((l) => l && !l.startsWith("#")).map((l) => l.split("\t"));
const rows = JSON.parse(readFileSync(new URL("cds/cds.json", import.meta.url), "utf8")), nums = (s: string) => (s === "-" ? [] : s.split(" ").map(Number));

/** Un accueil, comme la page le construit : fichiers, avancement gardé, points de reprise des CD. */
function home(ops: string[][]) {
  const lib = load(ops[0]![1]!), file = (id: string) => lib.isos.find((f) => f.id === id) ?? assert.fail(id), files: Record<string, Known> = {}, discs: Record<string, unknown> = {}, kept = new Set<string>(), played: Record<string, number> = {}, points: Record<string, string> = {};
  const cds: Cd[] = rows.map((r: any) => cdOf({ id: r.name, name: r.name, files: r.files }, r.json));
  for (const [op, id, a, b, c] of ops.slice(1)) {
    if (op === "O") {
      const d = arrange(lib.isos, []).flatMap((s) => s.discs).find((x) => x.file.id === id)!, us = usDisc(titleOf(d.file)), [from, to] = d.episodes ?? [1, 0];
      files[id!] = { id: a!, keys: d.episodes ? Array.from({ length: to - from + 1 }, (_, i) => (us ? US_KEY : 0) + from + i) : null };
      const key = (n: number) => (us ? US_KEY : 0) + n;
      discs[a!] = { points: Object.fromEntries(nums(c!).map((n) => [key(n), { ms: 60_000, track: "x" }])), seen: nums(b!).map(key) };
    } else if (op === "I") file(id!).discId = a; else if (op === "K") kept.add(file(id!).id); else if (op === "P") played[file(id!).id] = Number(a); else if (op === "A") file(id!).added = Number(a);
    else if (op === "C") { const cd = cds.find((x) => x.id === id)!; if (a !== "-") points[id!] = a!; if (b !== "-") cd.added = Number(b); }
  }
  const progress = new Progress({ read: (k) => (k === "progress" ? discs : files), write: () => assert.fail("lecture seule") });
  return new HomeShelf(arrange(lib.isos, lib.images, lib.folders), shelf(cds), {
    seen: (d) => { const s = progress.of(d.file.id); return s.total > 0 && s.seen >= s.total; }, touched: (d) => !progress.matches(d.file.id, "unseen"), kept: (d) => kept.has(d.file.id),
    playedAt: (d) => played[d.file.id] ?? 0, openedId: (d) => progress.known(d.file.id)?.id ?? null, cdStarted: (d) => pointOf(points, d) !== null, cdPlayedAt: (d) => playedAt(points, d),
  });
}
const kinds = Object.keys(TYPES) as Kind[], statuses = [null, ...Object.keys(STATUSES) as Status[]], sorts = Object.keys(SORTS) as Sort[];
const text = (r: HomeResult) => [...r.dvds.map((c) => ["dvd", c.title, c.subtitle, c.count, c.going, c.unseen, c.kept, c.entry.discs[0]!.file.id]), ...r.cds.map((c) => ["cd", c.title, c.subtitle, c.count, c.going, c.unseen, c.kept, c.entry.cd.id]), ...r.episodes.map((e) => ["episode", e.title, e.place, e.disc.file.id])].map((x) => x.join("\t"));

test("FEAT-110 A1, A2 : cases, filtres, tris, compteurs et recherche = light-core", { skip: existsSync(reference) ? false : "référence light-core absente" }, () => {
  const expected = readFileSync(reference, "utf8").trimEnd().split("\n"), out: string[] = []; let episodes = 0;
  const starts = lines.flatMap((l, i) => (l[0] === "L" ? [i] : []));
  for (const [i, from] of starts.entries()) {
    const ops = lines.slice(from, starts[i + 1]), h = home(ops.filter((o) => o[0] !== "Q")), queries = ops.filter((o) => o[0] === "Q").map((o) => o[1]!); out.push(`accueil\t${ops[0]![1]}`);
    for (const kind of kinds) for (const status of statuses) {
      const f: HomeFilter = { kind, status };
      for (const sort of sorts) out.push(`montre\t${kind}\t${status}\t${sort}\t${h.count(f)}`, ...text(h.show(f, sort)));
      for (const q of queries) { const r = h.show(f, "name", q); episodes += r.episodes.length; out.push(`cherche\t${kind}\t${status}\t${q}\t${h.count(f, q)}`, ...text(r)); }
    }
  }
  for (const [i, l] of out.entries()) if (l !== expected[i]) assert.fail(`ligne ${i + 1} après « ${out.slice(0, i).reverse().find((x) => /^(montre|cherche)/.test(x))} »\n page : ${l}\nappli : ${expected[i]}`);
  assert.equal(out.length, expected.length); console.log(`A1, A2 : ${starts.length} accueils, ${out.length} lignes, ${episodes} épisodes trouvés, comme Light`); assert.ok(episodes > 100);
});

test("FEAT-110 S5, S6, S11 : filtres, tris, valeurs inconnues", () => {
  assert.deepEqual(toggle(EVERYTHING, "going"), { kind: "all", status: "going" }); assert.deepEqual(toggle({ kind: "dvd", status: "going" }, "going"), { kind: "dvd", status: null }); assert.deepEqual(toggle({ kind: "cd", status: "going" }, "unseen"), { kind: "cd", status: "unseen" });
  assert.deepEqual(offlineFilter({ kind: "cd", status: "kept" }), EVERYTHING); assert.deepEqual(offlineFilter({ kind: "dvd", status: "unseen" }), { kind: "all", status: "unseen" });
  assert.deepEqual(sorts.map(nextSort), ["played", "added", "name"]);
  for (const v of [null, undefined, "", "MOSAIC", 3, {}, "toString"]) { assert.equal(known(VIEWS, v, "grid"), "grid"); assert.equal(known(SORTS, v, "name"), "name"); }
  assert.equal(known(VIEWS, "rows", "grid"), "rows");
});

test("FEAT-110 S6, S8, S12 : date et identifiant de Drive dans la même demande ; liste d'une version d'avant", async () => {
  const asked: URL[] = [], base = { mimeType: "application/octet-stream", size: "10", modifiedTime: "2026-01-01T00:00:00Z", parents: ["R"] };
  const files = [{ ...base, id: "a", name: "A.iso", createdTime: "2026-02-03T04:05:06.000Z", properties: { discId: "abc", autre: "x" } }, { ...base, id: "b", name: "B.iso", createdTime: "jamais", properties: { discId: 4 } }, { ...base, id: "c", name: "C.iso" }];
  const d = new Drive(() => "t", { fetch: (async (u: string) => { asked.push(new URL(u)); return new Response(JSON.stringify({ files })); }) as typeof fetch, now: () => 0, sleep: async () => {}, log: () => {} });
  const got = (await d.walk("R")).files; assert.equal(asked.length, 1); assert.match(asked[0]!.searchParams.get("fields")!, /createdTime,properties\)$/);
  assert.deepEqual(got.map((f) => [f.added, f.discId]), [[Date.UTC(2026, 1, 3, 4, 5, 6), "abc"], [undefined, undefined], [undefined, undefined]]); assert.ok(!JSON.stringify(got).includes("autre"));
  const old: IsoFile[] = [{ id: "x", name: "MAIRIE_CITY_SEASON_1_DISC_1.iso", size: 1 }], h = new HomeShelf(arrange(old, []), [], { seen: () => false, touched: () => false, kept: () => false, playedAt: () => 0, openedId: () => null, cdStarted: () => false, cdPlayedAt: () => 0 });
  assert.equal(h.show(EVERYTHING, "added").dvds.length, 1); assert.deepEqual(h.show(EVERYTHING, "name", "pilot").episodes, []);
});

test("FEAT-110 S6 : date d'écoute d'un CD, point d'une version d'avant relu", () => {
  const cd = cdOf({ id: "f", name: "X", files: [{ id: "u", name: "1.flac", size: 5 }, { id: "j", name: "album.json", size: 5, added: 77 }] }, JSON.stringify({ id: "x", title: "X", tracks: [{ number: 1, file: "1.flac", durationMs: 90_000 }] }));
  assert.equal(cd.added, 77); const now = keep({}, cd, 0, 6_000, 1234); assert.deepEqual(now, { x: "1;6000;1234" }); assert.equal(playedAt(now, cd), 1234); assert.deepEqual(pointOf(now, cd), { track: 0, ms: 6_000 });
  assert.deepEqual(pointOf({ x: "1;6000" }, cd), { track: 0, ms: 6_000 }); assert.equal(playedAt({ x: "1;6000" }, cd), 0); assert.equal(playedAt({}, cd), 0);
});
