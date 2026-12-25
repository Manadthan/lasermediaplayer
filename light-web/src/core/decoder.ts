/** FEAT-070 — décodeur MPEG-2 en WebAssembly (decoder/build.sh). */
import create from "../../build/decoder.js";

interface Wasm {
  HEAPU8: Uint8Array;
  _web_open(): number; _web_input(n: number): number; _web_decode(n: number, pts: number): number; _web_drain(): number;
  _web_flush(): void; _web_width(): number; _web_height(): number; _web_pts(): number; _web_bt709(): number;
  _web_image(): number; _web_errors(): number;
}
/** Image décodée dans l'ordre d'affichage ; [data] : plans Y, U, V contigus, valable jusqu'au prochain appel. */
export interface Decoded { width: number; height: number; pts: number; bt709: boolean; data: Uint8Array }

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
  get errors() { return this.w._web_errors(); }
  get memory() { return this.w.HEAPU8.length; }

  private image(): Decoded | null {
    const w = this.w, p = w._web_image(), width = w._web_width(), height = w._web_height();
    if (!p) return null;
    const c = (width + 1) >> 1;
    return { width, height, pts: w._web_pts(), bt709: w._web_bt709() !== 0, data: w.HEAPU8.subarray(p, p + width * height + 2 * c * ((height + 1) >> 1)) };
  }
}
