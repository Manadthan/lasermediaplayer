/**
 * FEAT-070 — réserve de l'épisode : morceaux de l'ISO lus d'avance, et un peu en arrière, gardés d'un saut à l'autre.
 * Les morceaux ont des bornes fixes : un saut dans la réserve ne relit rien. Mémoire et lectures simultanées bornées.
 */
import { SECTOR, type ByteSource } from "./bytes.ts";
import type { Timeline } from "./timeline.ts";

export interface Chunk { virtual: number; data: Uint8Array }
export const CHUNK = 512 * 1024, PARALLEL = 6, WINDOW = 24 * 1024 * 1024, BEHIND = 14 * 1024 * 1024;
interface Entry { size: number; data: Promise<Uint8Array>; done: boolean; failed: boolean; ctl: AbortController }

export class Store {
  private open: (signal: AbortSignal) => ByteSource;
  private timeline: Timeline;
  private plan: { iso: number; virtual: number; count: number }[] = [];
  private entries = new Map<number, Entry>();
  private from = 0;
  private stopped = true;

  constructor(open: (signal: AbortSignal) => ByteSource, timeline: Timeline) {
    this.open = open; this.timeline = timeline;
    let v = 0;
    for (const [start, count] of timeline.runsFrom(0))
      for (let o = 0; o < count; ) {
        const n = Math.min(CHUNK / SECTOR, count - o);
        this.plan.push({ iso: start + o, virtual: v, count: n });
        o += n; v += n;
      }
  }

  get chunks() { return this.plan.length; }
  /** Morceau qui contient le secteur virtuel [v]. */
  index(v: number): number {
    let lo = 0, hi = this.plan.length - 1;
    while (lo < hi) { const m = (lo + hi + 1) >> 1; if (this.plan[m]!.virtual <= v) lo = m; else hi = m - 1; }
    return lo;
  }
  has(i: number) { return this.entries.get(i)?.done === true; }
  /** Octets reçus ou demandés. */
  get held() { let n = 0; for (const e of this.entries.values()) n += e.size; return n; }
  /** Octets reçus d'affilée à partir du prochain morceau à décoder. */
  get ready() { let n = 0; for (let i = this.from; this.has(i); i++) n += this.entries.get(i)!.size; return n; }
  /** Rien de plus n'arrivera seul : tout est là, ou la suite a échoué (la lecture annonce la panne en y arrivant). */
  get complete() { let i = this.from; while (this.has(i)) i++; return i >= this.plan.length || this.entries.get(i)?.failed === true; }

  private bytes(i: number) { return this.plan[i]!.count * SECTOR; }

  private start(i: number): Entry {
    const p = this.plan[i]!, ctl = new AbortController();
    const e: Entry = { size: this.bytes(i), done: false, failed: false, ctl, data: this.open(ctl.signal).read(p.iso * SECTOR, this.bytes(i)) };
    this.entries.set(i, e);
    e.data.then(() => { e.done = true; if (this.entries.get(i) === e) this.fill(); }, () => { e.failed = true; });
    return e;
  }

  private fill() {
    if (this.stopped) return;
    let ahead = 0, active = 0;
    for (const e of this.entries.values()) { if (e.failed) return; if (!e.done) active++; }
    for (let i = this.from; i < this.plan.length && active < PARALLEL; i++) {
      if (ahead >= WINDOW) break;
      ahead += this.bytes(i);
      if (!this.entries.has(i)) { this.start(i); active++; }
    }
  }

  /** La lecture reprend au morceau [i] : ce qui sort de la fenêtre est oublié, ou n'est plus attendu. */
  aim(i: number) {
    this.stopped = false; this.from = i;
    for (const [k, e] of this.entries) {
      const far = k < i ? (this.plan[i]?.virtual ?? this.timeline.sectors) - this.plan[k]!.virtual > BEHIND / SECTOR : this.plan[k]!.virtual - this.plan[i]!.virtual > WINDOW / SECTOR;
      if (e.failed || far || (k < i && !e.done)) { this.entries.delete(k); if (!e.done) e.ctl.abort(); }
    }
    this.fill();
  }

  private async get(i: number, signal: AbortSignal): Promise<Uint8Array> {
    signal.throwIfAborted();
    const e = this.entries.get(i) ?? this.start(i);
    let stop = () => {};
    try {
      return await Promise.race([e.data, new Promise<never>((_, no) => { stop = () => no(signal.reason); signal.addEventListener("abort", stop); })]);
    } finally { signal.removeEventListener("abort", stop); }
  }

  /** Morceau [i], qui devient le point de lecture ; null après le dernier. */
  async take(i: number, signal: AbortSignal): Promise<Chunk | null> {
    if (i >= this.plan.length) return null;
    const data = await this.get(i, signal);
    this.aim(i + 1);
    return { virtual: this.plan[i]!.virtual, data };
  }

  /** Un secteur de l'ISO qui appartient à l'épisode, lu avec son morceau : la suite sert à la lecture. */
  async sector(iso: number, signal: AbortSignal): Promise<Uint8Array> {
    const c = this.timeline.cells.find((x) => iso >= x.cell.first && iso <= x.cell.last)!;
    const v = c.virtual + iso - c.cell.first, i = this.index(v);
    if (!this.has(i)) this.aim(i);
    const o = (v - this.plan[i]!.virtual) * SECTOR;
    return (await this.get(i, signal)).subarray(o, o + SECTOR);
  }

  /** Fin de la lecture : tout est rendu. */
  clear() { this.stopped = true; for (const e of this.entries.values()) if (!e.done) e.ctl.abort(); this.entries.clear(); }
}
