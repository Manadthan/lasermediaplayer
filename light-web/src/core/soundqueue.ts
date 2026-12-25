/** FEAT-070 — file du son, jouée par le fil audio : rend les échantillons à leur place exacte, jamais décalés. */
import type { SoundBlock } from "./decoder.ts";

export class SoundQueue {
  /** Prochain échantillon à jouer. */
  position = 0;
  playing = false;
  /** Tout le FLAC est arrivé : ensuite, silence, et l'heure continue. */
  complete = false;
  private blocks: SoundBlock[] = [];

  reset(position: number) { this.position = position; this.playing = false; this.complete = false; this.blocks = []; }
  push(b: SoundBlock) { this.blocks.push(b); }

  /** Remplit [out] ; faux si le son manque : silence, et l'heure s'arrête là. */
  fill(out: Float32Array[]): boolean {
    const n = out[0]!.length;
    for (const c of out) c.fill(0);
    if (!this.playing) return true;
    while (this.blocks[0] && this.blocks[0].sample + this.blocks[0].channels[0]!.length <= this.position) this.blocks.shift();
    const last = this.blocks.at(-1);
    if (!this.complete && (!last || last.sample + last.channels[0]!.length < this.position + n)) { this.playing = false; return false; }
    for (const b of this.blocks) {
      const from = Math.max(0, b.sample - this.position), skip = Math.max(0, this.position - b.sample);
      if (from >= n) break;
      const m = Math.min(n - from, b.channels[0]!.length - skip);
      out.forEach((c, i) => { if (m > 0) c.set((b.channels[i] ?? b.channels[0]!).subarray(skip, skip + m), from); });
    }
    this.position += n;
    return true;
  }
}
