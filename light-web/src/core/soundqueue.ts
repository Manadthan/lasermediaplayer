/** FEAT-070 — file du son, jouée par le fil audio : rend les échantillons à leur place exacte, jamais décalés. */
import type { SoundBlock } from "./decoder.ts";
import { Stretch } from "./stretch.ts";

export class SoundQueue {
  /** Prochain échantillon à jouer. */
  position = 0;
  playing = false;
  /** Tout le FLAC est arrivé : ensuite, silence, et l'heure continue. */
  complete = false;
  private blocks: SoundBlock[] = [];
  private pace = 1;
  private stretch: Stretch | null = null;
  /** Fondu qui reste à jouer après un retour à la vitesse normale. */
  private landing: { tail: Float32Array[]; rise: Float32Array; at: number } | null = null;

  reset(position: number) { this.position = position; this.playing = false; this.complete = false; this.blocks = []; this.landing = null; this.stretch = this.pace === 1 ? null : new Stretch(position, this.pace); }
  push(b: SoundBlock) { this.blocks.push(b); }
  /** Oublie le son qui attend ; l'heure continue. */
  drop() { this.blocks = []; }

  get speed() { return this.pace; }
  set speed(v: number) {
    if (v === this.pace) return;
    this.position = Math.round(this.position); this.pace = v;
    const last = this.stretch?.land(); this.landing = v === 1 && last ? { ...last, at: 0 } : null;
    this.stretch = v === 1 ? null : new Stretch(this.position, v);
  }

  /** Son d'origine de [at] à [at] + [length], silence là où il manque. */
  private take = (at: number, length: number, out: Float32Array[] = [new Float32Array(length), new Float32Array(length)]) => {
    for (const b of this.blocks) {
      const from = Math.max(0, b.sample - at), skip = Math.max(0, at - b.sample);
      if (from >= length) break;
      const m = Math.min(length - from, b.channels[0]!.length - skip);
      out.forEach((c, i) => { if (m > 0) c.set((b.channels[i] ?? b.channels[0]!).subarray(skip, skip + m), from); });
    }
    return out;
  };

  /** Remplit [out] ; faux si le son manque : silence, et l'heure s'arrête là. */
  fill(out: Float32Array[]): boolean {
    const n = out[0]!.length;
    for (const c of out) c.fill(0);
    if (!this.playing) return true;
    const keep = this.stretch?.keep ?? this.position, needs = this.stretch?.needs(n) ?? this.position + n;
    while (this.blocks[0] && this.blocks[0].sample + this.blocks[0].channels[0]!.length <= keep) this.blocks.shift();
    const last = this.blocks.at(-1);
    if (!this.complete && (!last || last.sample + last.channels[0]!.length < needs)) { this.playing = false; return false; }
    if (this.stretch) { this.stretch.fill(out, this.take); this.position = this.stretch.position; return true; }
    this.take(this.position, n, out);
    const l = this.landing;
    if (l) {
      const m = Math.min(n, l.rise.length - l.at);
      out.forEach((c, i) => { for (let k = 0; k < m; k++) c[k] = c[k]! * l.rise[l.at + k]! + (l.tail[i] ?? l.tail[0]!)[l.at + k]!; });
      if ((l.at += m) >= l.rise.length) this.landing = null;
    }
    this.position += n;
    return true;
  }
}
