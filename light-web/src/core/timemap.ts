/**
 * FEAT-070 — image de l'épisode ↔ instant du son (= `FlacTimeMap` et `FrameScheduler` de light-core, rate_factor 1). En 90 kHz.
 * FEAT-075 — films : là où l'image n'a pas de VF (début, palier qui recule de plus de [SILENCE_MIN] ms), la VF se tait au lieu que l'image
 * saute ; l'instant du son compte alors ces silences en plus du FLAC.
 */
export type Steps = [fromMs: number, offsetMs: number][];

/** Un silence : instant du FLAC où il est placé, et sa durée. */
export interface Silence { file: number; length: number }
const SILENCE_MIN = 300;

export class TimeMap {
  /** Paliers, silences déjà passés compris. */
  private steps: Steps;
  readonly silences: Silence[] = [];
  /** Paliers triés, le premier à 0 ; aucun : identité. */
  constructor(steps: Steps | null, film = false) {
    let added = 0, before = 0;
    this.steps = (steps?.length ? steps : [[0, 0] as [number, number]]).map(([from, off]) => {
      const gap = before - off;
      if (film && gap > SILENCE_MIN) { this.silences.push({ file: (from + before) * 90, length: gap * 90 }); added += gap; }
      before = off;
      return [from, off + added];
    });
  }
  /** Instant du FLAC à l'instant [sound] du son ; dans un silence, celui où la VF reprend. */
  toFile(sound: number): number {
    let sum = 0;
    for (const { file, length } of this.silences) {
      if (sound < file + sum) break;
      if (sound < file + sum + length) return file;
      sum += length;
    }
    return sound - sum;
  }


  toSound(video: number): number {
    const t = Math.max(0, video), ms = Math.floor(t / 90);
    let i = this.steps.length - 1;
    while (i > 0 && this.steps[i]![0] > ms) i--;
    return Math.max(0, t + this.steps[i]![1] * 90);
  }
  /** Inverse ; dans le trou d'un palier qui avance : début du palier. */
  toVideo(sound: number): number {
    for (let i = this.steps.length - 1; ; i--) {
      const [from, off] = this.steps[i]!;
      if (i === 0 || sound >= (from + off) * 90)
        return Math.max(from * 90, Math.min(sound - off * 90, (this.steps[i + 1]?.[0] ?? Infinity) * 90));
    }
  }
}

/** Images à ne pas montrer : celles qu'un palier qui recule rendrait antérieures à la précédente. Dans l'ordre d'affichage. */
export class Skipper {
  private end = -Infinity;
  /** Vrai : l'image à l'instant [sound] est montrée. */
  show(sound: number, duration: number): boolean {
    if (sound < this.end - 90) return false;
    this.end = sound + duration;
    return true;
  }
}
