/** FEAT-070 — l'épisode mis bout à bout, recalé d'après ses packs NAV (= `Nav` et `EpisodeTimeline` de light-core). */
import { be16, be32, DiscError, SECTOR, u8 } from "./bytes.ts";
import type { Cell } from "./disc.ts";

export const startCode = (b: Uint8Array, o: number, id: number) => b[o] === 0 && b[o + 1] === 0 && b[o + 2] === 1 && b[o + 3] === id;

/** Début et fin de présentation (90 kHz) du VOBU dont ce secteur est le pack NAV, ou null. */
export function navPtm(b: Uint8Array, at = 0): [number, number] | null {
  if (b.length < at + SECTOR || !startCode(b, at, 0xba) || (u8(b, at + 4) & 0xc0) !== 0x40) return null;
  let o = at + 14 + (u8(b, at + 13) & 7);
  if (!startCode(b, o, 0xbb)) return null;
  o += 6 + be16(b, o + 4);
  if (!startCode(b, o, 0xbf) || u8(b, o + 6) !== 0) return null;
  return [be32(b, o + 7 + 12), be32(b, o + 7 + 16)];
}

export interface TimedCell { cell: Cell; start: number; duration: number; offset: number; virtual: number; sPtm: number }
/** Secteur virtuel où reprendre, instant (90 kHz) de ce point. */
export interface SeekPoint { sector: number; time: number; reads: number }
export type ReadSector = (sector: number) => Promise<Uint8Array>;

export class Timeline {
  readonly cells: TimedCell[];
  readonly duration: number;
  readonly sectors: number;

  constructor(cells: TimedCell[]) {
    this.cells = cells;
    this.duration = cells.reduce((a, c) => a + c.duration, 0);
    this.sectors = cells.reduce((a, c) => a + c.cell.last - c.cell.first + 1, 0);
  }

  static async build(cells: Cell[], read: ReadSector): Promise<Timeline> {
    const navs = await Promise.all(cells.map(async (c) => {
      const [a, b] = await Promise.all([read(c.first), read(c.lastVobu)]);
      const s = navPtm(a), e = navPtm(b);
      if (!s || !e) throw new DiscError("DVD illisible : repère de temps absent (ISO encore chiffré ?).");
      return [s[0], e[1]] as const;
    }));
    let start = 0, virtual = 0;
    return new Timeline(cells.map((cell, i) => {
      const [s, e] = navs[i]!;
      const t = { cell, start, duration: e - s, offset: start - s, virtual, sPtm: s };
      start += e - s; virtual += cell.last - cell.first + 1;
      return t;
    }));
  }

  /** Début (90 kHz) de chaque chapitre ; [most] : les suivants comptent avec le dernier (épisodes, comme Light). */
  chapters(most = Infinity): number[] {
    return this.cells.filter((c, i, all) => !i || Math.min(c.cell.chapter, most) !== Math.min(all[i - 1]!.cell.chapter, most)).map((c) => c.start);
  }

  cellAt(v: number): number {
    let i = this.cells.length - 1;
    while (i > 0 && this.cells[i]!.virtual > v) i--;
    return i;
  }

  /** Suites contiguës de secteurs de l'ISO à partir du secteur virtuel [v] : [secteur, nombre]. */
  runsFrom(v: number): [number, number][] {
    let i = this.cellAt(v);
    const c0 = this.cells[i]!;
    let start = c0.cell.first + (v - c0.virtual), count = c0.cell.last - start + 1;
    const out: [number, number][] = [];
    while (++i < this.cells.length) {
      const c = this.cells[i]!.cell, n = c.last - c.first + 1;
      if (c.first === start + count) count += n;
      else { out.push([start, count]); start = c.first; count = n; }
    }
    out.push([start, count]);
    return out;
  }

  /**
   * Début de VOBU à moins d'environ 1 s avant [time], jamais après : départ d'après la table de temps de l'IFO, puis
   * lecture d'au plus [maxReads] packs NAV pour connaître l'instant exact.
   */
  async seek(time: number, read: ReadSector, maxReads = 4): Promise<SeekPoint> {
    const t = Math.min(Math.max(time, 0), this.duration - 1);
    let i = this.cells.length - 1;
    while (i > 0 && this.cells[i]!.start > t) i--;
    const c = this.cells[i]!, v = c.cell.vobus, at = t - c.start;
    let lo = 0, loTime = 0, hi = v.length, hiTime = c.duration, reads = 0;
    const hint = c.cell.times.filter(([, x]) => x <= at).at(-1);
    let guess = hint ? v.indexOf(hint[0]) : -1;
    while (reads < maxReads && hi - lo > 1 && at - loTime > SEEK_SLACK) {
      if (guess <= lo || guess >= hi) guess = lo + Math.floor(((hi - lo) * (at - loTime)) / (hiTime - loTime));
      guess = Math.min(Math.max(guess, lo + 1), hi - 1);
      const nav = navPtm(await read(v[guess]!));
      reads++;
      if (!nav) break;
      const x = nav[0] - c.sPtm;
      if (x <= at) { lo = guess; loTime = x; } else { hi = guess; hiTime = x; }
      guess = -1;
    }
    return { sector: c.virtual + (lo ? v[lo]! - c.cell.first : 0), time: c.start + loTime, reads };
  }
}
const SEEK_SLACK = 90_000;
