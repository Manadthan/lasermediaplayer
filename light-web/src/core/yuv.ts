/** FEAT-088 — image MPEG-2 (4:2:0, noir à 16) → rouge, vert, bleu, opaque, pour le fond des menus ; couleurs : BT.601, ou BT.709 si le flux le dit. */
import type { Decoded } from "./decoder.ts";

export function rgba({ data, width: w, height: h, bt709 }: Pick<Decoded, "data" | "width" | "height" | "bt709">, out: Uint8ClampedArray) {
  const [rv, gu, gv, bu] = bt709 ? [459, 55, 136, 541] : [409, 100, 208, 516] as const, c = (w + 1) >> 1, u0 = w * h, v0 = u0 + c * ((h + 1) >> 1);
  for (let y = 0, o = 0; y < h; y++) {
    const row = y * w, half = (y >> 1) * c;
    for (let x = 0; x < w; x++, o += 4) {
      // couleur mesurée sur les colonnes paires : moyenne des deux voisines pour les autres
      const i = half + (x >> 1), j = x & 1 && (x >> 1) + 1 < c ? i + 1 : i, l = 298 * (data[row + x]! - 16) + 128, u = ((data[u0 + i]! + data[u0 + j]! + 1) >> 1) - 128, v = ((data[v0 + i]! + data[v0 + j]! + 1) >> 1) - 128;
      out[o] = (l + rv * v) >> 8; out[o + 1] = (l - gu * u - gv * v) >> 8; out[o + 2] = (l + bu * u) >> 8; out[o + 3] = 255;
    }
  }
}
