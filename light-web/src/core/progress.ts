/** FEAT-078 — où j'en suis : point de reprise et « Vu » par disque et par épisode, avec les clés et les règles de Light (`ResumeStore`, `WatchedStore`, `VolumeProgress`). */
import type { Episode } from "./disc.ts";
import { US_KEY } from "./us.ts";

/** Position dans l'image (ms) et piste écoutée. */
export interface Point { ms: number; track: string }
interface Kept { points: Record<string, Point>; seen: number[] }
/** Ce que la page sait d'un ISO déjà ouvert : identifiant du disque, clés de ses épisodes (null : DVD quelconque), dernière lecture en cours. */
export interface Known { id: string; keys: number[] | null; last?: { key: number; ms: number; of: number } }
export interface Summary { seen: number; total: number; resume: boolean }
/** Stockage clé → valeur ; écrire peut échouer (plein, refusé). */
export interface Shelf { read(key: string): unknown; write(key: string, value: unknown): void }

/** Point gardé à partir de [MIN_MS] ; « Vu » au 5e chapitre, l'aperçu. */
const MIN_MS = 10_000, PREVIEW = 4;
export const FILTERS = { all: "Tous", going: "En cours", unseen: "Non vus" } as const;
export type Filter = keyof typeof FILTERS;

export const keyOf = (e: Pick<Episode, "kind" | "number" | "title">) => (e.kind === "dbz" ? e.number : e.kind === "us" ? US_KEY + e.number : e.title);
/** Clés à compter sur le disque ; un DVD quelconque n'a pas de total. */
export const keysOf = (all: Episode[]) => (all.length && all.every((e) => e.kind !== "title") ? all.map(keyOf) : null);
/**
 * Instant (ms) à partir duquel l'épisode est vu. Un film ou un titre de plus de 5 chapitres : à 95 % — Light prend là aussi le 5e chapitre, et oublie la reprise
 * d'un film au bout d'un quart d'heure.
 */
export const seenAt = (kind: Episode["kind"], starts: number[], duration: number) => (kind === "title" && starts.length > PREVIEW + 1 ? 0.95 * duration : starts[PREVIEW] ?? duration);

const isPoint = (p: unknown): p is Point => typeof (p as Point)?.ms === "number" && typeof (p as Point).track === "string";
function clean(raw: unknown): Record<string, Kept> {
  const out: Record<string, Kept> = {};
  if (raw && typeof raw === "object") for (const [id, k] of Object.entries(raw as Record<string, Partial<Kept> | null>)) if (k && typeof k === "object")
    out[id] = { points: Object.fromEntries(Object.entries(k.points ?? {}).filter(([, p]) => isPoint(p))), seen: Array.isArray(k.seen) ? k.seen.filter((n) => typeof n === "number") : [] };
  return out;
}

export class Progress {
  private readonly shelf: Shelf;
  private readonly discs: Record<string, Kept>;
  private readonly files: Record<string, Known>;
  constructor(shelf: Shelf) {
    this.shelf = shelf; this.discs = clean(shelf.read("progress"));
    const known = shelf.read("known");
    this.files = Object.fromEntries(Object.entries(known && typeof known === "object" ? known as Record<string, Known> : {}).filter(([, k]) => typeof k?.id === "string"));
  }

  point(disc: string, key: number): Point | null { return this.discs[disc]?.points[key] ?? null; }
  seen(disc: string, key: number): boolean { return this.discs[disc]?.seen.includes(key) ?? false; }
  known(file: string): Known | null { return this.files[file] ?? null; }

  /** Disque ouvert depuis [file]. */
  learn(file: string, id: string, keys: number[] | null) {
    const old = this.files[file];
    this.files[file] = { id, keys, ...(old?.id === id && old.last ? { last: old.last } : {}) }; this.save();
  }
  /** Lecture arrivée à [ms] sur [of] ; [seenFrom] : voir [seenAt]. Garde ou efface le point, marque « Vu ». */
  update(file: string, key: number, ms: number, of: number, seenFrom: number, track: string) {
    const known = this.files[file]; if (!known) return;
    const d = this.disc(known.id);
    if (ms >= MIN_MS && ms < seenFrom) { d.points[key] = { ms: Math.round(ms), track }; known.last = { key, ms: Math.round(ms), of: Math.round(of) }; }
    else { delete d.points[key]; if (ms >= seenFrom && known.last?.key === key) delete known.last; }
    if (ms >= seenFrom && !d.seen.includes(key)) d.seen.push(key);
    this.save();
  }
  /** Point d'une version d'avant, ou d'une piste retrouvée ; n'écrase rien. */
  adopt(disc: string, key: number, point: Point) { const d = this.disc(disc); if (point.ms >= MIN_MS && !d.points[key]) { d.points[key] = point; this.save(); } }
  mark(disc: string, key: number, seen: boolean) { const d = this.disc(disc); d.seen = d.seen.filter((k) => k !== key); if (seen) d.seen.push(key); this.save(); }
  clear(file: string, key: number) {
    const known = this.files[file]; if (!known) return;
    delete this.disc(known.id).points[key]; if (known.last?.key === key) delete known.last; this.save();
  }

  /** FEAT-085 — tout, par identifiant de disque ; et ce qui revient des autres appareils, qui remplace. Vrai si quelque chose change. */
  all(): Record<string, Kept> { return this.discs; }
  replace(all: Record<string, Kept>): boolean {
    let changed = false;
    for (const [id, k] of Object.entries(all)) {
      const old = this.disc(id), text = (x: Kept) => JSON.stringify([Object.entries(x.points).map(([e, p]) => [e, p.ms, p.track]), [...x.seen].sort((a, b) => a - b)]);
      if (text(old) !== text(k)) { this.discs[id] = k; changed = true; }
    }
    if (!changed) return false;
    for (const f of Object.values(this.files)) { const p = f.last && this.discs[f.id]?.points[f.last.key]; if (p) f.last!.ms = p.ms; else delete f.last; }
    this.save(); return true;
  }

  /** Avancement d'un ISO, sans l'ouvrir. */
  of(file: string): Summary {
    const k = this.files[file], d = k && this.discs[k.id];
    if (!k || !d) return { seen: 0, total: k?.keys?.length ?? 0, resume: false };
    if (!k.keys) return { seen: 0, total: 0, resume: Object.keys(d.points).length > 0 };
    return { seen: k.keys.filter((x) => d.seen.includes(x)).length, total: k.keys.length, resume: k.keys.some((x) => d.points[x]) };
  }
  matches(file: string, filter: Filter): boolean {
    const s = this.of(file), k = this.files[file];
    if (filter === "going") return s.resume || (s.seen > 0 && s.seen < s.total);
    return filter === "all" || (!s.resume && s.seen === 0 && !(k && !k.keys && this.discs[k.id]?.seen.length));      // DVD quelconque dont un titre est vu : Light le dit encore « non vu »
  }

  private disc(id: string): Kept { return (this.discs[id] ??= { points: {}, seen: [] }); }
  private save() { this.shelf.write("progress", this.discs); this.shelf.write("known", this.files); }
}
/** Coffret : la somme de ses disques. */
export const sum = (all: Summary[]): Summary => all.reduce((a, s) => ({ seen: a.seen + s.seen, total: a.total + s.total, resume: a.resume || s.resume }), { seen: 0, total: 0, resume: false });
