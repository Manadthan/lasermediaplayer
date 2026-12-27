/** FEAT-071 — son du DVD : paquets du flux multiplexé → trames AC-3 entières et datées (= `Ac3Reader`, instants de `VobDemuxer`). */
export interface Ac3Frame { data: Uint8Array; pts: number }
/** Durée d'une trame de 1 536 échantillons à 48 kHz (90 kHz). */
export const AC3_FRAME = 2880;
const KBPS = [32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384, 448, 512, 576, 640];

/** Octets de la trame qui commence en [o] ; 0 si ce n'est pas de l'AC-3 à 48 kHz, le seul débit d'un DVD. */
export function ac3Size(b: Uint8Array, o: number): number {
  if (b[o] !== 0x0b || b[o + 1] !== 0x77 || b[o + 4]! >> 6 !== 0) return 0;
  return 4 * (KBPS[(b[o + 4]! & 63) >> 1] ?? 0);
}

export class Ac3Parser {
  /** Octets sautés faute d'en-tête : flux abîmé. */
  lost = 0;
  private emit: (f: Ac3Frame) => void;
  private buf = new Uint8Array(16 * 1024);
  private len = 0;
  private marks: { at: number; pts: number }[] = [];
  private next = NaN;

  constructor(emit: (f: Ac3Frame) => void) { this.emit = emit; }

  /** Charge utile d'un paquet ; [pts] (−1 : aucun) est celui de la trame qui commence à l'octet [first] (−1 : aucune). */
  feed(d: Uint8Array, from: number, to: number, pts: number, first: number) {
    const n = to - from;
    if (this.len + n > this.buf.length) { const b = new Uint8Array(2 * (this.len + n)); b.set(this.buf.subarray(0, this.len)); this.buf = b; }
    if (pts >= 0 && first >= 0) this.marks.push({ at: this.len + first, pts });
    this.buf.set(d.subarray(from, to), this.len); this.len += n;
    let o = 0;
    while (o + 5 <= this.len) {
      const size = ac3Size(this.buf, o);
      if (!size) { o++; this.lost++; continue; }
      if (o + size > this.len) break;
      while (this.marks.length && this.marks[0]!.at <= o) this.next = this.marks.shift()!.pts;
      if (!Number.isNaN(this.next)) { this.emit({ data: this.buf.slice(o, o + size), pts: this.next }); this.next += AC3_FRAME; }
      o += size;
    }
    this.buf.copyWithin(0, o, this.len); this.len -= o;
    for (const m of this.marks) m.at -= o;
  }

  reset() { this.len = 0; this.marks = []; this.next = NaN; }
}
