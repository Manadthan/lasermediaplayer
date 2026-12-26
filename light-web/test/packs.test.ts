/** FEAT-086 A1 — copie d'un vrai titre : octets d'origine, reprise sans relire, journal tronqué, fichier remplacé, place pleine, pause. */
import assert from "node:assert/strict";
import { existsSync } from "node:fs";
import { open } from "node:fs/promises";
import { test } from "node:test";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { Disc } from "../src/core/disc.ts";
import { DriveError } from "../src/core/drive.ts";
import { Packs, type Disk } from "../src/core/packs.ts";
import { Timeline } from "../src/core/timeline.ts";
import type { Playable } from "../src/protocol.ts";

const path = `${process.env.LIGHT_EXTRACTS ?? ""}/SPIN_CITY_SEASON_1_DISC_1.iso`, skip = existsSync(path) ? false : "extraits des disques absents";
function memory(room = Infinity): Disk & { files: Map<string, Uint8Array>; room: number } {
  const files = new Map<string, Uint8Array>(), of = (n: string) => { const b = files.get(n); if (!b) throw new Error(`absent : ${n}`); return b; };
  return { files, room, async list() { return [...files.keys()]; }, async size(n) { return of(n).length; }, async read(n, at = 0, len) { return of(n).slice(at, len === undefined ? undefined : at + len); }, async remove(n) { files.delete(n); }, async free() { return this.room; },
    async open(n) { files.set(n, files.get(n) ?? new Uint8Array()); return { write(d, at) { let b = of(n); const end = Math.max(b.length, at + d.length); if (end > b.buffer.byteLength) { const x = new Uint8Array(end * 2); x.set(b); b = x; } b = new Uint8Array(b.buffer, 0, end); b.set(d, at); files.set(n, b); }, truncate(s) { files.set(n, of(n).subarray(0, s)); }, flush() {}, close() {} }; } };
}
const settle = async (ok: () => boolean) => { for (let n = 0; !ok(); n++) { assert.ok(n < 2000, "trop long"); await new Promise((r) => setTimeout(r, 5)); } };

test("FEAT-086 A1 : copie, reprise, lecture sans Drive, défauts", { skip, timeout: 60_000 }, async () => {
  const f = await open(path), size = (await f.stat()).size, sound = new Uint8Array(9_000_001).map((_, i) => (i * 7) & 255), asked: string[] = []; let left = Infinity, slow = false;
  const drive = (x: { id: string; size: number }, signal?: AbortSignal): ByteSource => ({ size: x.size, read: async (p, n) => {
    if (left-- <= 0) throw new DriveError("network", "connexion impossible"); if (slow) await new Promise((r) => setTimeout(r, 20)); signal?.throwIfAborted(); asked.push(`${x.id} ${p} ${n}`);
    if (x.id === "son") return sound.slice(p, p + n); const b = new Uint8Array(n); await f.read(b, 0, n, p); return b; } });
  const file = { id: "iso", name: "SPIN.iso", size }, d = await Disc.open(drive(file), file.name);
  const short = (await Promise.all(d.episodes.map(async (e) => ({ e, t: await Timeline.build(await d.cells(e), (s) => drive(file).read(s * SECTOR, SECTOR)).catch(() => null) })))).filter((x) => x.t && x.t.sectors * SECTOR > 20e6).sort((a, b) => a.t!.sectors - b.t!.sectors)[0]!;
  const episode = { ...short.e, flacs: { fr_vf: { file: { id: "son", name: "x.flac", size: sound.length }, steps: null } }, sounds: [], subtitles: {}, dvdSubtitles: [], palette: [], lines: 480, aspect: 1 } as unknown as Playable, disc = { name: "Spin", id: "0a", label: "SPIN" };
  const store = memory(), lines: string[] = [], make = () => new Packs(store, drive, () => {}, (l) => lines.push(l)); let p = make(); const key = `iso.${episode.title}`, state = () => p.list()[0]!;
  store.room = 1e6; await assert.rejects(p.add(file, disc, episode), /Pas assez de place/); assert.equal(store.files.size, 0); store.room = Infinity;
  // coupure au milieu, page rouverte, reprise : rien n'est relu
  await p.add(file, disc, episode); left = 3; await settle(() => state().state === "partial"); assert.match(state().error!, /connexion/); const got = state().got; assert.ok(got > 0 && got < state().total);
  assert.equal(p.of(file).length, 0); store.files.set(`${key}.log`, new Uint8Array([...store.files.get(`${key}.log`)!, 57]));                       // ligne « 9 » sans fin : ignorée
  p = make(); await p.load(); assert.equal(state().got, got); left = Infinity; asked.length = 0; p.resume(key); await settle(() => state().state === "done");
  assert.equal(asked.reduce((a, l) => a + Number(l.split(" ")[2]), 0), state().total - got); assert.equal(store.files.get(`${key}.bin`)!.length, state().total);
  // sans Drive : le disque s'ouvre, l'épisode entier et le son sont ceux d'origine
  p = make(); await p.load(); const dead: ByteSource = { size, read: async () => { throw new Error("Drive demandé"); } }, src = p.over(file, dead), again = await Disc.open(src, file.name), t = await Timeline.build(await again.cells(episode), (s) => src.read(s * SECTOR, SECTOR));
  assert.equal(t.duration, short.t!.duration); let bytes = 0;
  for (const [start, count] of t.runsFrom(0)) for (let o = 0; o < count; o += 777) { const n = Math.min(777, count - o) * SECTOR, want = Buffer.alloc(n); await f.read(want, 0, n, (start + o) * SECTOR); assert.ok(want.equals(await src.read((start + o) * SECTOR, n))); bytes += n; }
  assert.deepEqual(await p.over({ id: "son", size: sound.length }, dead).read(4_000_000, 5_000_001), sound.slice(4_000_000)); console.log(`A1 : ${(bytes / 1e6).toFixed(0)} Mo identiques`);
  await assert.rejects(p.over({ ...file, size: size + 1 }, dead).read(0, 2048), /Drive demandé/); await assert.rejects(src.read(size - 2048, 2048), /Drive demandé/);
  // copie abîmée : Drive ; données tronquées : à reprendre ; en-tête illisible ou données seules : effacés
  const whole = store.files.get(`${key}.bin`)!; store.files.set(`${key}.bin`, whole.slice(0, 5_000_000)); assert.equal((await p.over(file, { size, read: async () => new Uint8Array([1]) }).read((t.runsFrom(0).at(-1)![0] + t.runsFrom(0).at(-1)![1] - 1) * SECTOR, SECTOR)).length, 1); assert.ok(lines.some((l) => /copie illisible/.test(l)));
  p = make(); await p.load(); assert.equal(state().state, "partial"); assert.ok(state().got <= 5_000_000); store.files.set("seul.bin", new Uint8Array(9)); store.files.set("faux.log", new Uint8Array([123, 10])); p = make(); await p.load(); assert.deepEqual([...store.files.keys()].sort(), [`${key}.bin`, `${key}.log`]);
  // une lecture met en pause, garde la place ; arrêt à la main ; suppression en route
  slow = true; p.resume(key); await settle(() => state().state === "active"); p.pause(true); await settle(() => state().state === "waiting"); await new Promise((r) => setTimeout(r, 40)); const n = asked.length; await new Promise((r) => setTimeout(r, 60)); assert.equal(asked.length, n);
  p.pause(false); await settle(() => state().state === "active"); p.stop(key); await new Promise((r) => setTimeout(r, 60)); assert.equal(state().state, "partial"); assert.equal(state().error, undefined);
  // supprimer l'un n'attend pas la fin de l'autre
  const twin = { ...file, id: "autre" }; await p.add(twin, disc, episode); await settle(() => p.list().some((x) => x.key.startsWith("autre") && x.state === "active")); await p.remove(key);
  assert.deepEqual([...store.files.keys()].sort(), [`autre.${episode.title}.bin`, `autre.${episode.title}.log`]); assert.equal(state().state, "active"); await p.remove(state().key); assert.equal(store.files.size, 0);
  await p.add(file, disc, episode); await settle(() => state().state === "active"); await p.remove(key); assert.equal(store.files.size, 0); assert.deepEqual(p.list(), []); await f.close();
});
