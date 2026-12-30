/** FEAT-107 — nom de l'épisode à la place de « Titre n » : table partagée avec light-core ; vrais IFO (LIGHT_EXTRACTS). */
import assert from "node:assert/strict";
import { existsSync, readdirSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { SECTOR } from "../src/core/bytes.ts";
import { Disc } from "../src/core/disc.ts";
import { Timeline } from "../src/core/timeline.ts";
import { chapterNames, DISCS, full, namesOf, sorted } from "../src/core/titles.ts";

const dir = process.env.LIGHT_EXTRACTS ?? "", skip = existsSync(dir) ? false : "extraits des disques absents";
const named = (disc: string) => Object.values(DISCS).find((d) => d.disc === disc)!;

test("FEAT-107 A1, A3 : noms, copies, inconnus, ordre des épisodes", () => {
  assert.equal(Object.keys(DISCS).length, 59); assert.equal(namesOf(""), null); assert.equal(namesOf("0".repeat(32)), null); assert.equal(namesOf("toString"), null);
  const friends = named("Friends, saison 1, disque 1"), spin = named("Spin City, saison 1, disque 1"), seiya = named("Saint Seiya, Sanctuaire, volume 9");
  assert.equal(full(friends.titles[6]!), "Épisode 1 — The Pilot"); assert.equal(friends.titles[7], undefined); assert.equal(full(spin.titles[2]!), "Épisode 1 (copie) — Pilot");
  const all = [1, 2, 3, 4, 5, 6, 7, 15].map((title) => ({ title })), order = (d: typeof friends | null) => sorted(d, all).map((t) => t.title);
  assert.deepEqual(order(friends), [6, 1, 2, 3, 4, 5, 7, 15]); assert.deepEqual(order(spin), [1, 2, 3, 4, 5, 6, 7, 15]); assert.deepEqual(order(null), [1, 2, 3, 4, 5, 6, 7, 15]);
  assert.equal(chapterNames(friends, 6), undefined); assert.equal(chapterNames(null, 1), undefined);
  // volumes 9 à 13 : la version au générique français numérote autrement ses chapitres
  assert.deepEqual(Object.keys(chapterNames(seiya, 4)!).map(Number), [2, 7, 12, 17, 22]); assert.deepEqual(Object.keys(chapterNames(seiya, 6)!).map(Number), [2, 7, 12, 15, 20]);
  assert.equal(chapterNames(seiya, 6)![15], "Épisode 52 — Le rayon satanique du Grand Pope");
});

test("FEAT-107 A2 : tous les titres montrés d'un disque relevé sont nommés ; épisodes de Saint Seiya à leur heure", { skip, timeout: 60_000 }, async () => {
  let known = 0;
  for (const name of readdirSync(dir).filter((f) => f.endsWith(".iso"))) {
    const f = await open(`${dir}/${name}`), size = (await f.stat()).size;
    const source = { size, read: async (p: number, n: number) => { const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } };
    const d = await Disc.open(source, "quelconque.iso"), names = namesOf(await d.id());
    if (names) {
      known++; for (const e of d.episodes) if (!e.minor) assert.ok(e.name, `${name} titre ${e.title}`);
      for (const e of d.episodes) if (names.titles[e.title]) assert.equal(e.detail ? `${e.name} — ${e.detail}` : e.name, full(names.titles[e.title]!));
    }
    if (name === "SAINT_SEIYA_SANCTUAIRE_VOL_1.iso") for (const [title, first] of [[4, 24 * 60 + 26], [14, 24 * 60 + 26]] as const) {
      const e = d.episodes.find((x) => x.title === title)!, t = await Timeline.build(await d.cells({ title }), (s) => source.read(s * SECTOR, SECTOR));
      const at = t.chapters(Infinity).map((s) => s / 90_000), starts = Object.keys(e.chapterNames!).map((c) => at[Number(c) - 1]!);
      assert.equal(e.chapterNames![title === 14 ? 6 : 7], "Épisode 2 — Que brûlent les météores de Pégase !"); assert.ok(Math.abs(starts[1]! - first) < 3, `${title} : ${starts}`);
      starts.slice(1).forEach((s, i) => assert.ok(s - starts[i]! > 23 * 60 && s - starts[i]! < 25 * 60, `${title} : ${starts}`));
    }
    await f.close();
  }
  console.log(`A2 : ${known} disques relevés`); assert.ok(known >= 28);
});
