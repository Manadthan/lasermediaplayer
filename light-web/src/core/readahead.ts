/** FEAT-070 — lecture anticipée des secteurs de l'épisode : plages parallèles, rendues dans l'ordre, mémoire bornée. */
import { SECTOR, type ByteSource } from "./bytes.ts";
import type { Timeline } from "./timeline.ts";

export interface Chunk { virtual: number; data: Uint8Array }
export const FIRST_CHUNK = 256 * 1024, CHUNK = 1024 * 1024, PARALLEL = 4, WINDOW = 24 * 1024 * 1024;

export class ReadAhead {
  private source: ByteSource;
  private plan: { iso: number; virtual: number; count: number }[] = [];
  private queue: { size: number; data: Promise<Uint8Array>; done: boolean }[] = [];
  private next = 0;
  private taken = 0;
  private stopped = false;

  constructor(source: ByteSource, timeline: Timeline, from: number) {
    this.source = source;
    let v = from, size = FIRST_CHUNK / SECTOR;
    for (const [start, count] of timeline.runsFrom(from))
      for (let o = 0; o < count; ) {
        const n = Math.min(size, count - o);
        this.plan.push({ iso: start + o, virtual: v, count: n });
        o += n; v += n; size = CHUNK / SECTOR;
      }
    this.fill();
  }

  /** Octets demandés ou reçus, pas encore rendus. */
  get held() { return this.queue.slice(this.taken).reduce((a, c) => a + c.size, 0); }
  /** Octets reçus d'affilée à partir du prochain morceau. */
  get ready() {
    let n = 0;
    for (let i = this.taken; i < this.queue.length && this.queue[i]!.done; i++) n += this.queue[i]!.size;
    return n;
  }
  get complete() { return this.next === this.plan.length && this.queue.slice(this.taken).every((c) => c.done); }

  private fill() {
    while (!this.stopped && this.next < this.plan.length && this.queue.filter((c) => !c.done).length < PARALLEL && this.held < WINDOW) {
      const p = this.plan[this.next++]!, size = p.count * SECTOR;
      const c = { size, done: false, data: this.source.read(p.iso * SECTOR, size) };
      this.queue.push(c);
      c.data.then(() => { c.done = true; this.fill(); }, () => { this.stopped = true; });
    }
  }

  /** Morceau suivant, ou null à la fin de l'épisode ; une erreur de lecture est rendue à son tour. */
  async take(): Promise<Chunk | null> {
    if (this.taken >= this.plan.length) return null;
    const i = this.taken, c = this.queue[i];
    if (!c) throw new Error("lecture anticipée arrêtée");
    const data = await c.data;
    c.data = Promise.resolve(EMPTY);      // libère les octets
    this.taken = i + 1;
    this.fill();
    return { virtual: this.plan[i]!.virtual, data };
  }

  stop() { this.stopped = true; for (const c of this.queue) c.data.catch(() => {}); }
}
const EMPTY = new Uint8Array(0);
