/** FEAT-075 — VF d'un film avec ses silences : chaque échantillon du FLAC joué une fois, à sa place, bords adoucis (= `SilenceEdges` de light-core). */
import type { SoundBlock } from "./decoder.ts";

/** Durée d'un bord : 5 ms à 48 kHz. */
export const FADE = 240;

/** [blocks] : son du FLAC, bout à bout ; [silences] en échantillons du FLAC. Rend les blocs placés sur l'heure du son, sans rien pour les silences. */
export async function* withSilences(blocks: AsyncIterable<SoundBlock>, silences: { file: number; length: number }[]): AsyncGenerator<SoundBlock> {
  let next = 0, shift = 0, rise = 0;
  for await (const b of blocks) {
    const size = b.channels[0]!.length;
    for (let at = 0; at < size; ) {
      while (next < silences.length && silences[next]!.file <= b.sample + at) { if (silences[next]!.file === b.sample + at) rise = FADE; shift += silences[next++]!.length; }
      const edge = silences[next]?.file ?? Infinity, end = Math.min(size, edge - b.sample), n = end - at;
      const channels = b.channels.map((c) => (n === size ? c : c.slice(at, end)));
      const m = Math.min(rise, n);
      for (const c of channels) for (let i = 0; i < m; i++) c[i]! *= (FADE - rise + i + 1) / FADE;
      rise -= m;
      yield { sample: b.sample + at + shift, channels };
      // le son s'arrête net : sa dernière valeur descend à zéro dans le silence
      if (b.sample + end === edge) yield { sample: edge + shift, channels: channels.map((c) => Float32Array.from({ length: FADE }, (_, i) => (c[n - 1]! * (FADE - 1 - i)) / FADE)) };
      at = end;
    }
  }
}
