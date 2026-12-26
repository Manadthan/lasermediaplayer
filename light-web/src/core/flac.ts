/** FEAT-070 — le FLAC d'un épisode, lu et décodé au fil de l'eau à partir de n'importe quel échantillon. */
import { be16, be32, DiscError, type ByteSource } from "./bytes.ts";
import type { Decoder, SoundBlock } from "./decoder.ts";

export interface FlacInfo { rate: number; channels: number; total: number; streaminfo: Uint8Array; start: number; points: [sample: number, offset: number][] }
const HEAD = 32 * 1024, FIRST = 128 * 1024, NEXT = 128 * 1024;

/** Blocs du FLAC gardés d'un saut à l'autre (≈ 80 s), et ≈ 30 s d'avance une fois le son lancé ([eager]). */
export class Blocks implements ByteSource {
  static readonly SIZE = 128 * 1024; static readonly KEEP = 32; static readonly AHEAD = 12;
  readonly size: number;
  /** Faux tant que le premier son n'est pas là : rien ne doit le ralentir. */
  eager = false;
  private source: ByteSource;
  private blocks = new Map<number, Promise<Uint8Array>>();
  constructor(source: ByteSource) { this.source = source; this.size = source.size; }
  get held() { return this.blocks.size * Blocks.SIZE; }

  private block(k: number): Promise<Uint8Array> {
    let b = this.blocks.get(k);
    if (b) this.blocks.delete(k);
    else {
      b = this.source.read(k * Blocks.SIZE, Math.min(Blocks.SIZE, this.size - k * Blocks.SIZE));
      const mine = b;
      b.catch(() => { if (this.blocks.get(k) === mine) this.blocks.delete(k); });              // une panne se rejoue
    }
    this.blocks.set(k, b);                                                                      // le plus récent à la fin
    for (const old of this.blocks.keys()) if (this.blocks.size > Blocks.KEEP) this.blocks.delete(old); else break;
    return b;
  }
  async read(position: number, length: number): Promise<Uint8Array> {
    const out = new Uint8Array(length), first = Math.floor(position / Blocks.SIZE), last = Math.floor((position + length - 1) / Blocks.SIZE);
    const parts = Array.from({ length: last - first + 1 }, (_, i) => this.block(first + i));
    for (let k = last + 1, n = 0; this.eager && n < 3 && k <= last + Blocks.AHEAD && k * Blocks.SIZE < this.size; k++) if (!this.blocks.has(k)) { this.block(k).catch(() => {}); n++; }
    (await Promise.all(parts)).forEach((b, i) => {
      const at = (first + i) * Blocks.SIZE, from = Math.max(0, position - at);
      out.set(b.subarray(from, Math.min(b.length, position + length - at)), at + from - position);
    });
    return out;
  }
}

/** En-tête, table de recherche et début du son ; [source.read] peut être appelé plusieurs fois (jaquette dans le fichier). */
export async function openFlac(source: ByteSource): Promise<FlacInfo> {
  let b = await source.read(0, Math.min(HEAD, source.size)), at = 0;
  if (be32(b, 0) !== 0x664c6143) throw new DiscError("Le fichier du son n'est pas un FLAC.");
  const need = async (o: number, n: number) => { if (o + n > at + b.length) { at = o; b = await source.read(o, Math.min(Math.max(n, HEAD), source.size - o)); } return o - at; };
  const points: [number, number][] = [];
  let streaminfo: Uint8Array | null = null;
  for (let o = 4, last = false; !last; ) {
    let i = await need(o, 4);
    const h = be32(b, i), n = h & 0xffffff, type = (h >>> 24) & 127;
    last = h >>> 31 === 1; o += 4;
    if (type === 0) { i = await need(o, n); streaminfo = b.slice(i, i + 34); }
    if (type === 3) {
      i = await need(o, n);
      for (let k = i; k + 18 <= i + n; k += 18) if (be32(b, k) !== 0xffffffff) points.push([be32(b, k) * 2 ** 32 + be32(b, k + 4), be32(b, k + 8) * 2 ** 32 + be32(b, k + 12)]);
    }
    o += n;
    if (last) {
      if (!streaminfo) break;
      const s = streaminfo, rate = (be16(s, 10) << 4) | (s[12]! >> 4);
      return { rate, channels: ((s[12]! >> 1) & 7) + 1, total: (s[13]! & 15) * 2 ** 32 + be32(s, 14), streaminfo: s, start: o, points };
    }
  }
  throw new DiscError("Le fichier du son est illisible.");
}

/** Un essai trop tôt de plus de [EARLY] s relit trop ; [TRIES] essais au plus, puis lecture depuis le dernier point sûr. */
const EARLY = 5, TRIES = 6;

/**
 * Trames à partir de l'échantillon [target], la première coupée pour commencer exactement dessus. L'endroit où lire est estimé
 * entre les deux points connus les plus proches, 1 s avant : ceux de la table du fichier, puis ceux des essais (les JP TV n'ont pas de table).
 */
export async function* flacFrom(dec: Decoder, source: ByteSource, f: FlacInfo, target: number, signal: AbortSignal): AsyncGenerator<SoundBlock> {
  if (f.total && target >= f.total) return;
  let low: [number, number] = [0, 0], high: [number, number] = [f.total, source.size - f.start];
  for (const p of f.points) if (p[0] <= target) low = p; else { high = p; break; }
  for (let tries = 1; ; tries++) {
    const want = target - f.rate, sure = tries > TRIES || want <= low[0] || high[0] <= low[0];
    const from = sure ? low[1] : Math.floor(low[1] + ((high[1] - low[1]) * (want - low[0])) / (high[0] - low[0])), last = from <= low[1];
    dec.openFlac(f.streaminfo);
    let o = f.start + from, n = FIRST, begun = false, placed = false, again = false;
    const read = () => { const p = o < source.size ? source.read(o, Math.min(n, source.size - o)) : null; o += n; n = NEXT; p?.catch(() => {}); return p; };
    for (let next = read(), more = true; more && !again; ) {
      const data = next ? await next : null;
      signal.throwIfAborted();
      more = data !== null; next = more && (placed || last) ? read() : null;    // le morceau suivant arrive pendant le décodage
      for (const b of [...dec.flac(data, f.channels)]) {
        if (!placed) {
          placed = true;
          if (!last && b.sample > target) { high = [b.sample, from]; again = true; break; }
          if (!last && b.sample < target - EARLY * f.rate) { low = [b.sample, from]; again = true; break; }
        }
        const cut = target - b.sample;
        if (cut >= b.channels[0]!.length) continue;
        begun = true;
        yield cut > 0 ? { sample: target, channels: b.channels.map((c) => c.slice(cut)) } : b;
        signal.throwIfAborted();
      }
      if (more && !again) next ??= read();
    }
    if (begun || last) return;
    if (!placed) high = [high[0], from];                                       // aucune trame lue là : chercher avant
  }
}
