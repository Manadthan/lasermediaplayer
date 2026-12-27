/** FEAT-089 — heure d'un menu : quand montrer ou jouer l'instant [pts] (90 kHz) d'une cellule. Une cellule suit la précédente sans blanc ni superposition. */
export class MenuClock {
  private pts = NaN; private wall = 0; private last = 0;
  /** Prochain instant : le premier d'une cellule. */
  open = true;

  /** Heure (ms) de l'instant [pts]. */
  due(pts: number) { return this.wall + (pts - this.pts) / 90; }
  /** Fin de ce qui est déjà placé (ms). */
  get end() { return this.last; }
  /** Premier instant d'une cellule, à l'heure [now] : à la suite de la précédente, sur la même horloge si elle continue. */
  start(pts: number, now: number) {
    const follows = !Number.isNaN(this.pts) && Math.abs(this.due(pts) - this.last) < 400 && this.due(pts) > now - 150;
    if (!follows) this.anchor(pts, Math.max(now, this.last));
    this.open = false;
  }
  anchor(pts: number, wall: number) { this.pts = pts; this.wall = wall; this.open = false; }
  covers(pts: number) { this.last = Math.max(this.last, this.due(pts)); }
  /** Fin de la cellule. */
  seam() { this.open = true; }
  /** Choix, retour ou pause : rien à suivre. */
  reset() { this.pts = NaN; this.last = 0; this.open = true; }
}
