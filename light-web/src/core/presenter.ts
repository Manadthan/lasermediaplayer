/**
 * FEAT-070 — quelle image dessiner à chaque rafraîchissement, et combien ont été perdues. Logique pure : le temps vient
 * de l'appelant, c'est celui du son. Instants du FLAC en 90 kHz.
 */
export interface Timed { pts: number; duration: number }
export type State = "buffering" | "playing" | "paused" | "ended";

export class Presenter<F extends Timed> {
  state: State = "buffering";
  shown = 0;
  lost = 0;
  rebuffers = 0;
  position: number;
  /** Toutes les images de l'épisode ont été reçues. */
  complete = false;
  private queue: F[] = [];
  private onScreen = false;
  private release: (f: F) => void;

  constructor(position: number, release: (f: F) => void) { this.position = position; this.release = release; }

  get queued() { return this.queue.length; }
  /** Image qui suit celle à l'écran, si elle est arrivée. */
  get following(): F | null { return this.queue[1] ?? null; }
  push(f: F) { this.queue.push(f); }

  /** Démarre ou repart à la position courante. */
  start() { this.state = "playing"; }
  pause() { if (this.state !== "ended") this.state = "paused"; }
  buffer() { this.state = "buffering"; }

  /** 1re image en attente, à montrer fixe pendant le remplissage. */
  still(): F | null {
    const f = this.queue[0];
    if (!f || this.onScreen) return null;
    this.onScreen = true; this.shown++;
    return f;
  }

  /**
   * Rafraîchissement d'écran : [position] = ce qui s'entendra quand l'image dessinée maintenant sera visible, [slack] =
   * demi-période de l'écran. Rend l'image à dessiner, ou null si rien ne change.
   */
  tick(position: number, slack: number): F | null {
    if (this.state !== "playing") return null;
    this.position = Math.max(this.position, position);
    const target = this.position + slack;
    while (this.queue.length > 1 && this.queue[1]!.pts <= target) {
      const old = this.queue.shift()!;
      if (!this.onScreen) this.lost++;
      this.onScreen = false;
      this.release(old);
    }
    const f = this.queue[0];
    if (!f || (this.queue.length === 1 && this.position >= f.pts + f.duration)) {
      if (this.complete) { this.state = "ended"; return null; }
      if (f) this.position = f.pts + f.duration;
      this.rebuffers++; this.state = "buffering";
      return null;
    }
    if (this.onScreen || f.pts > target) return null;
    this.onScreen = true; this.shown++;
    return f;
  }

  /** Oublie tout (saut, sortie). */
  clear() { for (const f of this.queue) this.release(f); this.queue = []; this.onScreen = false; }
}

/** Relevés d'une série de mesures : médiane, 95e centile, maximum. */
export function summary(values: number[]): { median: number; p95: number; max: number } {
  const s = [...values].sort((a, b) => a - b), at = (q: number) => s[Math.min(s.length - 1, Math.floor(q * s.length))] ?? 0;
  return { median: at(0.5), p95: at(0.95), max: s.at(-1) ?? 0 };
}
