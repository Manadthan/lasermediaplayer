/** FEAT-070 — décodeur MPEG-2 en WebAssembly (decoder/build.sh). */
import create from "../../build/decoder.js";
import type { Votes } from "./fields.ts";

interface Wasm {
  HEAPU8: Uint8Array; HEAPF32: Float32Array;
  _web_open(): number; _web_input(n: number): number; _web_decode(n: number, pts: number): number; _web_drain(): number;
  _web_flush(): void; _web_width(): number; _web_height(): number; _web_pts(): number; _web_bt709(): number; _web_field(): number;
  _web_image(): number; _web_vote(which: number): number; _web_edges(): number; _web_quant(): number; _web_errors(): number;
  _flac_input(): number; _flac_open(): number; _flac_feed(n: number): void; _flac_next(): number; _flac_first(): number;
  _flac_data(channel: number): number; _flac_errors(): number;
  _ac3_input(): number; _ac3_reset(): number; _ac3_decode(n: number): number; _ac3_rate(): number; _ac3_channels(): number; _ac3_data(channel: number): number;
}
/** Trame à garder d'une image entrelacée : 0 aucune (image progressive), 1 haute, 2 basse. */
export type Field = 0 | 1 | 2;
/** Image décodée dans l'ordre d'affichage ; [quant] : quantificateur de chaque macrobloc ; [data] : plans Y, U, V contigus ; valables jusqu'au prochain appel. */
export interface Decoded { width: number; height: number; pts: number; bt709: boolean; field: Field; votes: Votes | null; quant: Uint8Array | null; data: Uint8Array }

/** Échantillons d'une trame FLAC ou AC-3, une table par voie ; [sample] : numéro du premier. */
export interface SoundBlock { sample: number; channels: Float32Array<ArrayBuffer>[] }
export const FLAC_INPUT = 1 << 20;

export class Decoder {
  private w: Wasm;
  private constructor(w: Wasm) { this.w = w; }

  static async open(wasmBinary: ArrayBuffer): Promise<Decoder> {
    const w = (await (create as (o: object) => Promise<unknown>)({ wasmBinary })) as Wasm;
    if (!w._web_open()) throw new Error("décodeur MPEG-2 : ouverture impossible");
    return new Decoder(w);
  }

  decode(data: Uint8Array, pts: number): Decoded | null {
    const p = this.w._web_input(data.length);
    if (!p) throw new Error("décodeur MPEG-2 : mémoire insuffisante");
    this.w.HEAPU8.set(data, p);
    return this.w._web_decode(data.length, pts) ? this.image() : null;
  }
  drain(): Decoded | null { return this.w._web_drain() ? this.image() : null; }
  flush() { this.w._web_flush(); }

  /** FLAC : [streaminfo] = 34 octets ; ensuite des octets du fichier, dans l'ordre, à partir de n'importe où. */
  openFlac(streaminfo: Uint8Array) {
    this.w.HEAPU8.set(streaminfo, this.w._flac_input());
    if (!this.w._flac_open()) throw new Error("décodeur FLAC : ouverture impossible");
  }
  /** Trames complètes contenues dans la suite du fichier ; null : fin du fichier. */
  *flac(data: Uint8Array | null, channels: number): Generator<SoundBlock> {
    const w = this.w;
    if (data) w.HEAPU8.set(data, w._flac_input());
    w._flac_feed(data?.length ?? 0);
    for (let n = w._flac_next(); n > 0; n = w._flac_next())
      yield { sample: w._flac_first(), channels: Array.from({ length: Math.min(channels, 2) }, (_, c) => w.HEAPF32.slice(w._flac_data(c) >> 2, (w._flac_data(c) >> 2) + n)) };
  }
  get flacErrors() { return this.w._flac_errors(); }

  /** AC-3 : à appeler avant la 1re trame et après chaque saut. */
  resetAc3() { if (!this.w._ac3_reset()) throw new Error("décodeur AC-3 : ouverture impossible"); }
  /** Une trame entière ; null si elle est illisible. */
  ac3(data: Uint8Array): { rate: number; channels: Float32Array<ArrayBuffer>[] } | null {
    const w = this.w;
    w.HEAPU8.set(data, w._ac3_input());
    const n = w._ac3_decode(data.length);
    return n > 0 ? { rate: w._ac3_rate(), channels: Array.from({ length: w._ac3_channels() }, (_, c) => w.HEAPF32.slice(w._ac3_data(c) >> 2, (w._ac3_data(c) >> 2) + n)) } : null;
  }

  get errors() { return this.w._web_errors(); }
  get memory() { return this.w.HEAPU8.length; }

  private votes(): Votes | null {
    const [inside, across, detailed, moving, movingInside, combed] = [0, 1, 2, 3, 4, 5].map((i) => this.w._web_vote(i)) as [number, number, number, number, number, number];
    return detailed < 0 ? null : { inside, across, detailed, moving, movingInside, combed };
  }
  /** Largeurs des contours de l'image qui vient d'être rendue. */
  edges(): Uint16Array | null { const p = this.w._web_edges() >> 0; return p ? Uint16Array.from({ length: 120 }, (_, i) => this.w.HEAPU8[p + 4 * i]! | (this.w.HEAPU8[p + 4 * i + 1]! << 8)) : null; }

  private image(): Decoded | null {
    const w = this.w, p = w._web_image(), width = w._web_width(), height = w._web_height();
    if (!p) return null;
    const c = (width + 1) >> 1, q = w._web_quant(), blocks = ((width + 15) >> 4) * ((height + 15) >> 4);
    return { quant: q ? w.HEAPU8.subarray(q, q + blocks) : null, width, height, pts: w._web_pts(), bt709: w._web_bt709() !== 0, field: w._web_field() as Field, votes: this.votes(), data: w.HEAPU8.subarray(p, p + width * height + 2 * c * ((height + 1) >> 1)) };
  }
}
