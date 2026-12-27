import assert from "node:assert/strict";
import { open } from "node:fs/promises";
import { SECTOR, type ByteSource } from "../src/core/bytes.ts";
import { Disc } from "../src/core/disc.ts";
import { navPtm } from "../src/core/timeline.ts";

const iso = process.env.LIGHT_ISO ?? "";
/** Chaque cellule des épisodes [titles] s'arrête au premier VOBU après [seconds] : le disque reste vrai, l'épisode est court.
 * [linked] : la chaîne des VOBU s'arrête aussi là, c'est elle que suivent les menus. */
export async function shorten(titles: number[], seconds: number, linked = false): Promise<[number, Buffer][]> {
  const f = await open(iso), read = async (p: number, n: number) => { const b = Buffer.alloc(n); await f.read(b, 0, n, p); return b; }, source: ByteSource = { size: (await f.stat()).size, read };
  const d = await Disc.open(source, "DBZ_VOL_18.iso"), files = [...(d as unknown as { files: Map<string, { sector: number; length: number }> }).files], out: [number, Buffer][] = [];
  for (const title of titles) for (const c of await d.cells({ title })) {
    const start = navPtm(await read(c.first * SECTOR, SECTOR))![0]; let v = c.first, end = c.last;
    for (let s = c.first; s <= c.lastVobu; ) {
      const b = await read(s * SECTOR, 512 * SECTOR); let stop = false;
      for (let i = 0; i < 512 && s + i <= c.lastVobu && !stop; i++) { const t = navPtm(b, i * SECTOR); if (!t) continue; if (t[0] - start > seconds * 90_000) { end = s + i - 1; stop = true; } else v = s + i; }
      if (stop) break; s += 512;
    }
    if (end === c.last) continue;
    const want = [c.lastVobu - c.first, c.last - c.first]; let done = 0;
    for (const [name, e] of files) if (/^VTS.*\.(IFO|BUP)$/.test(name)) { const b = await read(e.sector * SECTOR, e.length); for (let o = 0; o + 16 <= b.length; o += 2) { const first = b.readUInt32BE(o); if (b.readUInt32BE(o + 8) - first !== want[0] || b.readUInt32BE(o + 12) - first !== want[1]) continue;
      const x = Buffer.alloc(8); x.writeUInt32BE(first + v - c.first, 0); x.writeUInt32BE(first + end - c.first, 4); out.push([e.sector * SECTOR + o + 8, x]); done++; } }
    assert.ok(done, "cellule introuvable dans les IFO");
    if (linked) { const at = v * SECTOR + 1031 + 234 + 80; assert.equal((await read(at, 4)).readUInt32BE(0) & 0x3fffffff, end + 1 - v, "VOBU suivant"); out.push([at, Buffer.from([0xbf, 0xff, 0xff, 0xff])]); }
  }
  await f.close(); return out;
}
