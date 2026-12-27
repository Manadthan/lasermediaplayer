/** FEAT-070 — secteurs de l'épisode → images MPEG-2 datées (= `VobDemuxer` et `Mpeg2EsParser` de light-core, vidéo, et AC-3 du DVD si demandé). */
import { Ac3Parser, type Ac3Frame } from "./ac3.ts";
import { be16, SECTOR, u8 } from "./bytes.ts";
import type { SpuAssembler } from "./spu.ts";
import { navPtm, startCode, type Timeline } from "./timeline.ts";

export interface Sequence { width: number; height: number; aspect: number; period: number }
/** Une image dans l'ordre de décodage : octets, instant dans l'épisode et durée (90 kHz), 1 = I, 2 = P, 3 = B. */
export interface Picture { data: Uint8Array; pts: number; duration: number; type: number; cell: number }

const PERIODS = [3003, 3753.75, 3750, 3600, 3003, 3000, 1800, 1501.5, 1500];
const ASPECTS: Record<number, number> = { 2: 4 / 3, 3: 16 / 9, 4: 2.21 };

class EsParser {
  sequence: Sequence | null = null;
  private emitFrame: (p: Picture) => void;
  private buf = new Uint8Array(512 * 1024);
  private len = 0;
  private base = 0;
  private scan = 0;
  private pes: { at: number; pts: number; cell: number; used: boolean }[] = [];
  private synced = false;
  private gopAfterSeq = false;
  private pic: { pts: number; cell: number; type: number; tr: number; struct: number; fields: number; rff: boolean } | null = null;
  private group: (Picture & { tr: number })[] = [];
  private groupEnd = NaN;

  constructor(emit: (p: Picture) => void) { this.emitFrame = emit; }

  feed(d: Uint8Array, from: number, to: number, pts: number, cell: number) {
    this.pes.push({ at: this.base + this.len, pts, cell, used: false });
    const n = to - from;
    if (this.len + n > this.buf.length) {
      const b = new Uint8Array(Math.max(this.len + n, this.buf.length * 2));
      b.set(this.buf.subarray(0, this.len));
      this.buf = b;
    }
    this.buf.set(d.subarray(from, to), this.len);
    this.len += n;
    this.parse();
  }

  flush() { if (this.pic) this.emit(this.len); this.flushGroup(); }

  resync() {
    this.len = this.scan = this.base = 0; this.pes = []; this.synced = false; this.pic = null; this.gopAfterSeq = false;
    this.group = []; this.groupEnd = NaN;
  }

  private parse() {
    for (;;) {
      const b = this.buf, end = this.len - 3;
      let p = this.scan;
      // 3e octet du code de début d'abord : > 1 fait avancer de 3
      while (p < end) {
        const x = b[p + 2]!;
        if (x > 1) p += 3;
        else if (x === 1 && b[p] === 0 && b[p + 1] === 0) break;
        else p++;
      }
      if (p >= end) { this.scan = Math.max(this.scan, end, 0); if (!this.synced && this.scan > 0) this.shift(this.scan); return; }
      const code = b[p + 3]!;
      if (p + (code === 0 ? 6 : code === 0xb3 ? 8 : code === 0xb5 ? 9 : 4) > this.len) { this.scan = p; return; }
      this.scan = this.handle(p, code) + 4;
    }
  }

  private shift(n: number) {
    this.buf.copyWithin(0, n, this.len);
    this.len -= n; this.base += n; this.scan -= n;
    let k = 0;
    while (k + 1 < this.pes.length && this.pes[k + 1]!.at <= this.base) k++;
    if (k) this.pes.splice(0, k);
  }

  private handle(p: number, code: number): number {
    const b = this.buf;
    if (!this.synced) {
      if (code !== 0xb3) return p;
      this.shift(p); p = 0; this.synced = true;
    }
    const second = code === 0 && this.pic !== null && this.pic.struct !== 3 && this.pic.fields === 1;
    if (this.pic && (code === 0xb3 || code === 0xb8 || code === 0) && !second) { this.emit(p); this.shift(p); p = 0; }
    if (code === 0xb3 || (code === 0xb8 && !this.gopAfterSeq)) this.flushGroup();
    this.gopAfterSeq = code === 0xb3 || (this.gopAfterSeq && code === 0xb5);
    if (code === 0xb3) {
      this.sequence = {
        width: (b[p + 4]! << 4) | (b[p + 5]! >> 4), height: ((b[p + 5]! & 15) << 8) | b[p + 6]!,
        aspect: ASPECTS[b[p + 7]! >> 4] ?? 4 / 3, period: PERIODS[b[p + 7]! & 15] ?? 3003,
      };
    } else if (code === 0xb5) {
      if (b[p + 4]! >> 4 === 8 && this.pic && this.pic.fields <= 1) { this.pic.struct = b[p + 6]! & 3; this.pic.rff = ((b[p + 7]! >> 1) & 1) === 1; }
    } else if (code === 0) {
      if (second) { this.pic!.fields = 2; return p; }
      if (!this.sequence) { this.synced = false; return p; }
      let owner = this.pes[0];
      for (const x of this.pes) { if (x.at <= this.base) owner = x; else break; }
      let pts = -1;
      if (owner && owner.at <= this.base && owner.pts >= 0 && !owner.used) { owner.used = true; pts = owner.pts; }
      this.pic = { pts, cell: owner?.cell ?? 0, type: (b[p + 5]! >> 3) & 7, tr: (b[p + 4]! << 2) | (b[p + 5]! >> 6), struct: 3, fields: 1, rff: false };
    }
    return p;
  }

  private emit(end: number) {
    const c = this.pic!;
    const fields = c.struct === 3 && c.rff ? 3 : 2;
    this.group.push({ data: this.buf.slice(0, end), pts: c.pts, duration: (fields * this.sequence!.period) / 2, type: c.type, cell: c.cell, tr: c.tr });
    this.pic = null;
  }

  /** GOP complet : images placées dans l'ordre d'affichage à partir de celle dont l'instant est connu. */
  private flushGroup() {
    const g = this.group;
    if (!g.length) return;
    const pos = new Array<number>(g.length);
    let t = 0;
    for (const i of g.map((_, i) => i).sort((a, b) => g[a]!.tr - g[b]!.tr)) { pos[i] = t; t += g[i]!.duration; }
    const anchor = g.findIndex((f) => f.pts >= 0);
    const start = anchor >= 0 ? g[anchor]!.pts - pos[anchor]! : Number.isNaN(this.groupEnd) ? 0 : this.groupEnd;
    this.group = [];
    this.groupEnd = start + t;
    g.forEach((f, i) => this.emitFrame({ data: f.data, pts: f.pts >= 0 ? f.pts : Math.round(start + pos[i]!), duration: f.duration, type: f.type, cell: f.cell }));
  }
}

export class Demuxer {
  badPacks = 0;
  /** Octets d'image reçus. */
  video = 0;
  scrambled = 0;
  private timeline: Pick<Timeline, "cellAt"> & { cells: { offset: number }[] };
  private es: EsParser;
  private waitNav = false;
  private stream: number;
  private sound: Ac3Parser | null;

  private spu: SpuAssembler | null;
  /** [sound] : sous-flux AC-3 à rendre aussi ; [spu] : sous-titres du DVD, toutes pistes. */
  constructor(timeline: Pick<Timeline, "cellAt"> & { cells: { offset: number }[] }, emit: (p: Picture) => void, sound?: { stream: number; emit: (f: Ac3Frame) => void }, spu?: SpuAssembler) {
    this.spu = spu ?? null; this.timeline = timeline; this.es = new EsParser(emit);
    this.stream = sound?.stream ?? -1; this.sound = sound ? new Ac3Parser(sound.emit) : null;
  }

  get sequence() { return this.es.sequence; }

  /** Le secteur virtuel [v], lu dans [b] à partir de [off]. */
  feed(v: number, b: Uint8Array, off: number) {
    if (!startCode(b, off, 0xba) || (u8(b, off + 4) & 0xc0) !== 0x40) { this.badPacks++; return; }
    const end = off + SECTOR;
    let o = off + 14 + (u8(b, off + 13) & 7);
    if (this.waitNav) { if (!navPtm(b, off)) return; this.waitNav = false; }
    const ci = this.timeline.cellAt(v), offset = this.timeline.cells[ci]!.offset;
    while (o + 6 <= end && b[o] === 0 && b[o + 1] === 0 && b[o + 2] === 1) {
      const next = o + 6 + be16(b, o + 4);
      if (next > end) break;
      if (b[o + 3] === 0xe0) {
        if (b[o + 6]! & 0x30) this.scrambled++;
        const payload = o + 9 + b[o + 8]!;
        const pts = b[o + 7]! & 0x80 ? readPts(b, o + 9) + offset : -1;
        if (payload < next) { this.video += next - payload; this.es.feed(b, payload, next, pts, ci); }
      } else if ((this.sound || this.spu) && b[o + 3] === 0xbd) {
        // sous-flux, nombre de trames, puis rang (à partir de 1) de l'octet où commence la 1re, celle que date le paquet
        const payload = o + 9 + b[o + 8]!, pts = b[o + 7]! & 0x80 ? readPts(b, o + 9) + offset : -1;
        if (this.spu && (b[payload]! & 0xe0) === 0x20 && payload + 1 < next) this.spu.feed(b[payload]!, pts, b, payload + 1, next, offset);
        else if (this.sound && payload + 4 < next && b[payload] === this.stream) {
          if (b[o + 6]! & 0x30) this.scrambled++;
          this.sound.feed(b, payload + 4, next, pts, be16(b, payload + 2) - 1);
        }
      }
      o = next;
    }
  }

  flush() { this.es.flush(); }
  /** Plus d'image pour l'instant (menu : une image, puis de la musique) : rend la dernière ; la prochaine commencera par son en-tête. */
  settle() { this.es.flush(); this.es.resync(); }
  resync() { this.es.resync(); this.sound?.reset(); this.spu?.reset(); this.waitNav = true; }
}

const readPts = (b: Uint8Array, o: number) =>
  ((b[o]! >> 1) & 7) * 2 ** 30 + (b[o + 1]! << 22) + ((b[o + 2]! >> 1) << 15) + (b[o + 3]! << 7) + (b[o + 4]! >> 1);
