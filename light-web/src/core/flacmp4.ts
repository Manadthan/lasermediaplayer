/** FEAT-081 — FLAC mis en MP4 fragmenté, sans le réencoder : la balise `<audio>` de Safari joue ainsi tout un CD d'un trait, écran éteint compris. */
import type { FlacInfo } from "./flac.ts";

const CRC8 = new Uint8Array(256), CRC16 = new Uint16Array(256);
for (let i = 0; i < 256; i++) {
  let a = i, b = i << 8;
  for (let k = 0; k < 8; k++) { a = a & 128 ? ((a << 1) ^ 7) & 255 : a << 1; b = b & 0x8000 ? ((b << 1) ^ 0x8005) & 0xffff : b << 1; }
  CRC8[i] = a; CRC16[i] = b;
}
export interface FlacFrame { sample: number; length: number; data: Uint8Array }

/** En-tête de trame à [p] : 1er échantillon et nombre d'échantillons ; null si ce n'en est pas un. */
function header(b: Uint8Array, p: number, block: number): { sample: number; length: number } | null {
  if (b[p] !== 0xff || (b[p + 1]! & 0xfe) !== 0xf8 || p + 16 > b.length) return null;
  const size = b[p + 2]! >> 4, rate = b[p + 2]! & 15, first = b[p + 4]!;
  if (!size || rate === 15 || (b[p + 3]! & 1)) return null;
  let extra = 0, at = p + 5, n = first;
  if (first & 128) { while (extra < 7 && first & (64 >> extra)) extra++; if (!extra || extra > 6) return null; n = first & (63 >> extra); for (let i = 0; i < extra; i++) n = n * 64 + (b[at++]! & 63); }
  let length = size === 1 ? 192 : size < 6 ? 576 << (size - 2) : size > 7 ? 256 << (size - 8) : 0;
  if (size === 6) length = b[at++]! + 1; if (size === 7) { length = b[at]! * 256 + b[at + 1]! + 1; at += 2; }
  at += rate === 12 ? 1 : rate > 12 ? 2 : 0;
  let crc = 0; for (let i = p; i < at; i++) crc = CRC8[crc ^ b[i]!]!;
  return crc === b[at] ? { sample: b[p + 1]! & 1 ? n : n * block, length } : null;
}

/** Découpe un FLAC lu au fil de l'eau, à partir de n'importe où, en trames entières et vérifiées. */
export class FlacSplitter {
  private rest = new Uint8Array(0); private block: number;
  constructor(info: FlacInfo) { this.block = (info.streaminfo[0]! << 8) | info.streaminfo[1]!; }
  /** [last] : ces octets finissent le fichier. */
  push(data: Uint8Array, last = false): FlacFrame[] {
    const b = new Uint8Array(this.rest.length + data.length), out: FlacFrame[] = []; b.set(this.rest); b.set(data, this.rest.length);
    let p = 0, from = 0, done = 0, h = null as ReturnType<typeof header>;
    while (p < b.length && !(h = header(b, p, this.block))) p++;
    from = p;
    while (h) {
      let crc = 0, end = 0;
      for (let i = from; i < b.length; i++) {
        // une trame finit par sa somme : le reste vaut 0 juste avant l'en-tête suivant
        if (i > from + 10 && crc === 0 && b[i] === 0xff && header(b, i, this.block)?.sample === h.sample + h.length) { end = i; break; }
        crc = ((crc << 8) & 0xffff) ^ CRC16[(crc >> 8) ^ b[i]!]!;
      }
      if (!end && last && crc === 0 && b.length > from + 10) end = b.length;
      if (!end) { if (last) break; if (b.length - from < 1 << 20) break; from++; while (from < b.length && !(h = header(b, from, this.block))) from++; continue; }   // en-tête de hasard : chercher plus loin
      out.push({ ...h, data: b.slice(from, end) }); from = done = end; h = end < b.length ? header(b, end, this.block) : null;
    }
    this.rest = b.slice(h ? from : Math.max(done, b.length - 16));
    return out;
  }
}

type Part = number[] | Uint8Array;
const u16 = (v: number) => [(v >> 8) & 255, v & 255], u32 = (v: number) => [(v >>> 24) & 255, (v >>> 16) & 255, (v >>> 8) & 255, v & 255], zeros = (n: number): number[] => Array(n).fill(0);
function box(type: string, ...parts: Part[]): Uint8Array {
  const n = parts.reduce((a, x) => a + x.length, 8), out = new Uint8Array(n); let o = 8;
  out.set(u32(n)); out.set([...type].map((c) => c.charCodeAt(0)), 4);
  for (const x of parts) { out.set(x, o); o += x.length; }
  return out;
}
const MATRIX = [...u32(0x10000), ...zeros(12), ...u32(0x10000), ...zeros(12), ...u32(0x40000000)];
export const MIME = 'audio/mp4; codecs="flac"';

/** En-tête du flux, au rythme du FLAC. */
export function initSegment(f: FlacInfo): Uint8Array {
  const bits = (((f.streaminfo[12]! & 1) << 4) | (f.streaminfo[13]! >> 4)) + 1;
  const entry = box("fLaC", zeros(6), u16(1), zeros(8), u16(f.channels), u16(bits), zeros(4), u32(f.rate * 65536), box("dfLa", zeros(4), [0x80, 0, 0, 34], f.streaminfo));
  const table = box("stbl", box("stsd", zeros(4), u32(1), entry), box("stts", zeros(8)), box("stsc", zeros(8)), box("stsz", zeros(12)), box("stco", zeros(8)));
  const media = box("mdia", box("mdhd", zeros(12), u32(f.rate), zeros(4), u16(0x55c4), zeros(2)), box("hdlr", zeros(8), [...'soun'].map((c) => c.charCodeAt(0)), zeros(13)),
    box("minf", box("smhd", zeros(8)), box("dinf", box("dref", zeros(4), u32(1), box("url ", u32(1)))), table));
  const track = box("trak", box("tkhd", u32(7), zeros(8), u32(1), zeros(20), u16(0x100), zeros(2), MATRIX, zeros(8)), media);
  const parts = [box("ftyp", [...'isom'].map((c) => c.charCodeAt(0)), zeros(4), [...'isommp41'].map((c) => c.charCodeAt(0))),
    box("moov", box("mvhd", zeros(12), u32(f.rate), zeros(4), u32(0x10000), u16(0x100), zeros(10), MATRIX, zeros(24), u32(2)), track, box("mvex", box("trex", zeros(4), u32(1), u32(1), zeros(12))))];
  const out = new Uint8Array(parts[0]!.length + parts[1]!.length); out.set(parts[0]!); out.set(parts[1]!, parts[0]!.length); return out;
}

/** Trames qui se suivent, la première à l'échantillon [at] du flux. */
export function mediaSegment(sequence: number, at: number, frames: FlacFrame[]): Uint8Array {
  const moof = (offset: number) => box("moof", box("mfhd", zeros(4), u32(sequence)), box("traf", box("tfhd", u32(0x20000), u32(1)), box("tfdt", u32(0x1000000), u32(Math.floor(at / 2 ** 32)), u32(at % 2 ** 32)),
    box("trun", u32(0x301), u32(frames.length), u32(offset), frames.flatMap((f) => [...u32(f.length), ...u32(f.data.length)]))));
  const head = moof(moof(0).length + 8), size = frames.reduce((a, f) => a + f.data.length, 8), out = new Uint8Array(head.length + size); let o = head.length;
  out.set(head); out.set(u32(size), o); out.set([...'mdat'].map((c) => c.charCodeAt(0)), o + 4); o += 8;
  for (const f of frames) { out.set(f.data, o); o += f.data.length; }
  return out;
}
