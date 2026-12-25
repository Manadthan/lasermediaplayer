/** FEAT-070 — image de l'épisode ↔ instant du FLAC (= `FlacTimeMap` et `FrameScheduler` de light-core, rate_factor 1). En 90 kHz. */
export type Steps = [fromMs: number, offsetMs: number][];

export class TimeMap {
  private steps: Steps;
  /** Paliers triés, le premier à 0 ; aucun : identité. */
  constructor(steps: Steps | null) { this.steps = steps?.length ? steps : [[0, 0]]; }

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
