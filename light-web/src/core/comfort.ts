/** FEAT-079 — chapitres, « Passer l'intro », gestes et minuteur, avec les règles de Light (`Jumps`, `SkipSegmentRule`, `PlayerGestureEngine`, `SleepTimerState`). Temps en ms. */
export const NAMES = ["OP (Intro)", "Partie A", "Partie B", "Ending", "Aperçu"];
export const SPEEDS = [0.75, 1, 1.25, 1.5];
export const speedLabel = (v: number) => `${String(v).replace(".", ",")}×`;
/** « Chap. − » dans les 3 premières secondes : chapitre d'avant. */
const GRACE = 3_000, STEP = 10;

export const indexAt = (starts: number[], at: number) => Math.max(0, starts.filter((s) => at >= s).length - 1);
export function previous(starts: number[], at: number): number { const i = indexAt(starts, at); return at - starts[i]! < GRACE && i > 0 ? starts[i - 1]! : starts[i]!; }
export const following = (starts: number[], at: number): number | null => starts[indexAt(starts, at) + 1] ?? null;
export const chapterName = (starts: number[], i: number) => (starts.length === NAMES.length ? NAMES[i]! : `Chapitre ${i + 1}`);

/** Intro ou générique en cours, sur un épisode à 5 chapitres dont la partie dure de 45 à 160 s. */
export function skipAt(starts: number[], at: number): { label: string; to: number } | null {
  if (starts.length < NAMES.length) return null;
  for (const [i, label] of [[0, "Passer l'intro →"], [3, "Passer le générique →"]] as const) {
    const from = starts[i]!, to = starts[i + 1]!;
    if (to - from >= 45_000 && to - from <= 160_000 && at >= from + 1_500 && at < to - 2_000) return { label, to };
  }
  return null;
}

/** Touchers : un simple montre ou cache les commandes ; deux de suite du même côté, puis chacun des suivants, ±10 s. */
export class Taps {
  private last = -Infinity; private side = 0; private sought = -Infinity; private seekSide = 0; private total = 0;
  /** [x] : place du toucher, de 0 à 1 ; rend le total du saut (s), ou null pour un toucher simple. */
  tap(x: number, now: number): number | null {
    const side = x < 1 / 3 ? -1 : x > 2 / 3 ? 1 : 0;
    if (side && side === this.seekSide && now - this.sought <= 700) this.total += side * STEP;
    else if (side && side === this.side && now - this.last <= 300) { this.total = side * STEP; this.seekSide = side; }
    else { this.last = now; this.side = side; return null; }
    this.sought = now; this.last = -Infinity;
    return this.total;
  }
}

export const SLEEP: [minutes: number | null, label: string][] = [[null, "Désactivé"], [15, "15 min"], [30, "30 min"], [45, "45 min"], [60, "60 min"], [0, "Fin de l'épisode"]];
/** Minuteur : [minutes] à partir de maintenant, 0 = fin de l'épisode, null = aucun. */
export class Sleep {
  minutes: number | null = null;
  private until = Infinity;
  set(minutes: number | null, now: number) { this.minutes = minutes; this.until = minutes ? now + minutes * 60_000 : Infinity; }
  over(now: number) { return now >= this.until; }
  label(now: number): string | null { return this.minutes === null ? null : this.minutes === 0 ? "⏱ Fin ép." : `⏱ ${Math.max(1, Math.ceil((this.until - now) / 60_000))} min`; }
}
