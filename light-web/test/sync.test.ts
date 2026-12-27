/** FEAT-085 A1 — datation, fusion et conflits contre light-core (LIGHT_WEB_REFERENCE.sync) ; fichiers abîmés ; plusieurs fichiers ; écriture ratée. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { BadFile, decode, EMPTY, localOf, merge, settle, stamp, sync, type Cloud, type Device, type Doc, type Local } from "../src/core/sync.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.sync`, skip = existsSync(reference) ? false : "référence light-core absente";
const bare = (l: Record<string, Local>) => Object.fromEntries(Object.entries(l).map(([k, v]) => [k.replace("DVD_VIDEO|", ""), v]));

test("FEAT-085 A1 : 1 500 cas au hasard, daté, fusionné, gardé = light-core", { skip }, () => {
  let n = 0;
  for (const line of readFileSync(reference, "utf8").split("\n").filter(Boolean)) {
    const [base, local, cloud, now, stamped, merged, kept] = line.split("\t") as [string, string, string, string, string, string, string];
    const mine = stamp(decode(base), bare(JSON.parse(local) as Record<string, Local>), Number(now), "web", "iPhone"), all = settle(merge(mine, decode(cloud)));
    assert.deepEqual(mine, JSON.parse(stamped)); assert.deepEqual(all, JSON.parse(merged)); assert.deepEqual(localOf(all), bare(JSON.parse(kept) as Record<string, Local>)); n++;
  }
  assert.equal(n, 1500);
});

const ID = "a1b2c3d4e5f60718";
/** Un appareil et son avancement. */
function device(id: string, clock: () => number): Device & { have: Record<string, Local>; busy: boolean } {
  let base: Doc = EMPTY;
  return { id, name: id, now: clock, have: {}, busy: false, base: () => base, local() { return this.busy ? null : this.have; }, apply(doc) { base = doc; this.have = localOf(doc); } };
}
function drive(...texts: string[]): Cloud & { texts: string[]; writes: number; fails: boolean } {
  return { texts, writes: 0, fails: false, async find() { return this.texts.map((text, i) => ({ id: `${i}`, text })); }, async write(id, text) { if (this.fails) throw new Error("coupure"); this.writes++; if (id === null) this.texts.push(text); else this.texts[Number(id)] = text; } };
}

test("FEAT-085 A1 : deux appareils, chacun avance hors ligne ; rien de neuf, rien d'envoyé ; effacé et « Vu » passent", async () => {
  let now = 1000; const a = device("a", () => now), b = device("b", () => now), c = drive();
  a.have = { [ID]: { points: { 103: { ms: 60_000, track: "fr_vf" } }, seen: [101] } }; assert.equal(await sync(c, a), "sent");
  now = 2000; assert.equal(await sync(c, b), "sent"); assert.deepEqual(b.have, a.have);
  now = 3000; assert.equal(await sync(c, a), "same"); assert.equal(await sync(c, b), "same");
  a.have = { [ID]: { points: { 103: { ms: 70_000, track: "fr_vf" } }, seen: [101, 102] } };
  now = 4000; b.have = { [ID]: { points: { 103: { ms: 90_000, track: "dvd:128" }, 104: { ms: 20_000, track: "" } }, seen: [] } }; await sync(c, b); now = 4500;
  const old = a.have; a.busy = true; assert.equal(await sync(c, a), "later"); assert.equal(a.have, old); a.busy = false;                        // lecture commencée : rien ne bouge
  await sync(c, a); await sync(c, b); assert.deepEqual(a.have, b.have); assert.deepEqual(a.have[ID]!.seen, [102]); assert.equal(a.have[ID]!.points[104]!.ms, 20_000);
  now = 5000; b.have = { [ID]: { points: a.have[ID]!.points, seen: [102, 103] } }; await sync(c, b); now = 5500; await sync(c, a);
  assert.deepEqual(Object.keys(a.have[ID]!.points), ["104"]);                                                                                  // vu ailleurs : plus de reprise
});

test("FEAT-085 A1 : deux fichiers rendus égaux ; écriture ratée refaite ; fichier illisible jamais réécrit", async () => {
  let now = 1000; const a = device("a", () => now), b = device("b", () => now), c = drive(), other = drive();
  a.have = { [ID]: { points: { 103: { ms: 60_000, track: "" } }, seen: [] } }; b.have = { [ID]: { points: { 104: { ms: 60_000, track: "" } }, seen: [] } };
  await sync(c, a); await sync(other, b); c.texts.push(other.texts[0]!); now = 2000; await sync(c, a);
  assert.equal(c.texts[0], c.texts[1]); assert.deepEqual(Object.keys(a.have[ID]!.points), ["103", "104"]);
  a.have = { [ID]: { points: {}, seen: [103] } }; c.fails = true; now = 3000; await assert.rejects(sync(c, a)); assert.deepEqual(a.have[ID]!.seen, [103]);
  c.fails = false; now = 9000; assert.equal(await sync(c, a), "sent"); assert.equal(decode(c.texts[0]!).discs[`DVD_VIDEO|${ID}`]!.watched[103]!.at, 3000);     // gardé à sa vraie date
  for (const bad of ["", "{", "[]", "{}", '{"version":2}', '{"version":1,"discs":[]}', '{"version":1,"discs":{"DVD_VIDEO|a":{"resume":{"ep1":{"at":"x","device":"a"}}}}}']) {
    assert.throws(() => decode(bad), BadFile, bad); const broken = drive(bad), before = a.have; await assert.rejects(sync(broken, a), BadFile); assert.equal(broken.writes, 0); assert.equal(a.have, before);
  }
  assert.throws(() => decode('{"version":2}'), /plus récente/);
});
