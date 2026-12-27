/** FEAT-077 — sous-titres dessinés du DVD (VOBSUB) : paquets du flux, image et durée. Portage de `VobSubCollector` et `DvdSpuDecoder` ; égalité : test/spu.test.ts. */
import { be16, u8 } from "./bytes.ts";

/** Paquet complet d'une piste ; [pts] : instant dans l'épisode (90 kHz). */
export interface SpuPacket { stream: number; pts: number; data: Uint8Array }
/** Image à montrer à sa place dans un cadre de 720 de large, de [start] à [end] (ms après le paquet). */
export interface SpuImage { x: number; y: number; width: number; height: number; pixels: Uint8ClampedArray; start: number; end: number; /** N° (0 à 3) de chaque point, et sa couleur dans la palette : pour la surbrillance d'un menu. */ dots: Uint8Array; colors: number[] }
/** Sans fin écrite sur le disque. */
const DEFAULT_MS = 8_000;

/** Recolle les morceaux de chaque piste. */
export class SpuAssembler {
  private pending = new Map<number, { parts: Uint8Array[]; got: number; size: number; pts: number }>();
  private last = new Map<number, number>();
  private emit: (p: SpuPacket) => void;
  constructor(emit: (p: SpuPacket) => void) { this.emit = emit; }

  /** [pts] -1 : non écrit, celui d'avant vaut. */
  feed(stream: number, pts: number, b: Uint8Array, from: number, to: number, base: number) {
    const at = pts >= 0 ? pts : this.last.get(stream) ?? base;
    this.last.set(stream, at);
    let p = this.pending.get(stream);
    if (!p) {
      if (to - from < 2) return;
      const size = be16(b, from);
      if (size < 4) return;
      this.pending.set(stream, (p = { parts: [], got: 0, size, pts: at }));
    }
    p.parts.push(b.slice(from, to)); p.got += to - from;
    if (p.got < p.size) return;
    const data = new Uint8Array(p.got); let o = 0;
    for (const x of p.parts) { data.set(x, o); o += x.length; }
    this.pending.delete(stream);
    this.emit({ stream, pts: p.pts, data });
  }
  reset() { this.pending.clear(); this.last.clear(); }
}

const clamp = (v: number, a: number, b: number) => Math.min(b, Math.max(a, v));
/** Couleur de la palette du disque (0x00YYCrCb) → rouge, vert, bleu. */
export function rgb(entry: number): [number, number, number] {
  const y = ((entry >> 16) & 255) - 16, cr = ((entry >> 8) & 255) - 128, cb = (entry & 255) - 128;
  return [(298 * y + 409 * cr + 128) >> 8, (298 * y - 100 * cb - 208 * cr + 128) >> 8, (298 * y + 516 * cb + 128) >> 8].map((v) => clamp(v, 0, 255)) as [number, number, number];
}

/** Image du paquet avec la [palette] du titre ; null : paquet abîmé ou vide. */
export function decodeSpu(d: Uint8Array, palette: number[]): SpuImage | null {
  if (d.length < 4) return null;
  const control = be16(d, 2);
  if (control < 4 || control >= d.length || be16(d, 0) < 4) return null;
  const colors = [0, 1, 2, 3], alphas = [0, 15, 15, 15], area = [0, 719, 0, 479];
  let top = -1, bottom = -1, start = 0, end = -1;
  for (let at = control, guard = 0; at + 4 <= d.length && guard < 16; guard++) {
    const ms = Math.floor((be16(d, at) * 1024 * 1000) / 90_000), next = be16(d, at + 2);
    let p = at + 4;
    commands: while (p < d.length) {
      const c = d[p++]!, four = () => { const v = be16(d, p); p += 2; return [v & 15, (v >> 4) & 15, (v >> 8) & 15, v >> 12]; };
      switch (c) {
        case 0: case 1: start = ms; break;
        case 2: end = ms; break;
        case 3: case 4: { if (p + 2 > d.length) break commands; const [a, b, e, f] = four() as [number, number, number, number]; (c === 3 ? colors : alphas).splice(0, 4, a, b, e, f); break; }
        case 5: if (p + 6 > d.length) break commands;
          for (const i of [0, 1]) { const q = p + i * 3; area[i * 2] = (d[q]! << 4) | (d[q + 1]! >> 4); area[i * 2 + 1] = ((d[q + 1]! & 15) << 8) | d[q + 2]!; }
          p += 6; break;
        case 6: if (p + 4 > d.length) break commands; top = be16(d, p); bottom = be16(d, p + 2); p += 4; break;
        case 7: if (p + 2 > d.length) break commands; p += Math.max(2, be16(d, p)); break;
        default: break commands;
      }
    }
    if (next <= at || next >= d.length) break;
    at = next;
  }
  if (top < 0 || top >= control) return null;
  const [x1, x2, y1, y2] = area as [number, number, number, number], width = clamp(x2 - x1 + 1, 1, 720), height = clamp(y2 - y1 + 1, 1, 576), dots = new Uint8Array(width * height);
  field(d, top, bottom > top && bottom < control ? bottom : control, dots, width, height, 0);
  if (bottom >= 4 && bottom < control) field(d, bottom, control, dots, width, height, 1);
  const shades = [0, 1, 2, 3].map((i) => [...rgb(palette[colors[i]!] ?? 0xeb8080), Math.floor((alphas[i]! * 255) / 15)]), pixels = new Uint8ClampedArray(dots.length * 4);
  dots.forEach((v, i) => pixels.set(shades[v]!, i * 4));
  return { x: x1, y: y1, width, height, pixels, start, end: end > start ? end : start + DEFAULT_MS, dots, colors };
}

/** Dessin d'un menu avec le bouton [b] en surbrillance (= `SpuImage.withHighlight` de Light) : ses points en couleur pleine, sinon un cadre. */
export function highlight(image: SpuImage, b: { x1: number; y1: number; x2: number; y2: number } | undefined, palette: number[]): SpuImage {
  if (!b) return image;
  const { width: w, height: h, dots, colors } = image, out = image.pixels.slice(), x1 = clamp(b.x1 - image.x, 0, w), x2 = clamp(b.x2 - image.x, 0, w), y1 = clamp(b.y1 - image.y, 0, h), y2 = clamp(b.y2 - image.y, 0, h);
  const shades = colors.map((c) => [...rgb(palette[c] ?? 0xeb8080), 0xe0]), put = (x: number, y: number, c: number[]) => { if (x >= 0 && x < w && y >= 0 && y < h) out.set(c, (y * w + x) * 4); };
  let drawn = false;
  for (let y = y1; y < y2; y++) for (let x = x1; x < x2; x++) { const v = dots[y * w + x]!; if (v) { drawn = true; put(x, y, shades[v]!); } }
  const frame = [0xff, 0xd5, 0x4f, 0xcc];
  if (!drawn && x2 > x1 + 4 && y2 > y1 + 4) for (let t = 0; t < 3; t++) {
    for (let x = x1; x < x2; x++) { put(x, y1 + t, frame); put(x, y2 - 1 - t, frame); }
    for (let y = y1; y < y2; y++) { put(x1 + t, y, frame); put(x2 - 1 - t, y, frame); }
  }
  return { ...image, pixels: out };
}

/** Une ligne sur deux, en plages de même couleur codées sur 1 à 4 demi-octets. */
function field(d: Uint8Array, from: number, to: number, out: Uint8Array, w: number, h: number, line: number) {
  let n = from * 2, x = 0, y = line;
  const end = to * 2, half = () => { if (n >= end) return 0; const b = u8(d, n >> 1); return n++ & 1 ? b & 15 : b >> 4; };
  while (y < h && n < end) {
    let code = half();
    for (const least of [4, 16, 64]) { if (code >= least) break; code = (code << 4) | half(); }
    const run = Math.min(code >> 2 || w - x, w - x), at = y * w + x;
    out.fill(code & 3, at, at + run); x += run;
    if (x >= w) { x = 0; y += 2; n += n & 1; }
  }
}

/** Paquets d'une lecture, et image de la piste choisie à un instant ; tout s'oublie au saut. */
export class SpuTrack {
  private all: SpuPacket[] = [];
  private seen: { packet: SpuPacket; image: SpuImage | null } | null = null;
  add(p: SpuPacket) { this.all.push(p); }
  clear() { this.all = []; this.seen = null; }
  /** [at] : instant de l'image (90 kHz). Une image de la piste remplace la précédente. */
  at(stream: number, at: number, palette: number[]): SpuImage | null {
    while (this.all.length && this.all[0]!.pts < at - 60 * 90_000) this.all.shift();
    for (let i = this.all.length - 1; i >= 0; i--) {
      const p = this.all[i]!;
      if (p.stream !== stream || p.pts > at) continue;
      if (this.seen?.packet !== p) this.seen = { packet: p, image: decodeSpu(p.data, palette) };
      const image = this.seen.image, ms = (at - p.pts) / 90;
      if (image && ms >= image.start) return ms <= image.end ? image : null;           // pas encore commencée : celle d'avant peut durer encore
    }
    return null;
  }
}
