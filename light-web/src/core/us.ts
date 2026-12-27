/** FEAT-076 — « Dragon Box US » d'après son nom : 7 coffrets de 6 disques, 7 épisodes par disque (= `UsBox` de light-core). */
export const US_NAME = "Dragon Box US";
const LABEL = /(?<![a-z0-9])dragon[\s_.-]*box[\s_.-]*s0*([1-7])[\s_.-]*d0*([1-6])(?!\d)/i, FIRST = [1, 43, 85, 127, 169, 210, 251, 292];
/** Clé d'un épisode : jamais un n° de titre du DVD (1 à 99). */
export const US_KEY = 1000;
export const LONG_MS = 60 * 60_000;
const CHAPTERS = 5, MINUTE = 60_000, OPENING = [105_000, 115_000] as const, PARTS = [["générique", ...OPENING], ["partie A", 5 * MINUTE, Infinity], ["partie B", 5 * MINUTE, Infinity], ["fin", 90_000, 105_000], ["aperçu", 25_000, 35_000]] as const;
interface UsCell { ms: number; first: number; last: number }
/** Titre du DVD : les cellules de chacun de ses chapitres. */
export interface UsTitle { title: number; chapters: UsCell[][] }
/** Épisode dans le titre de référence : chapitres [first] à [last], sans ses [skip] premières cellules. */
export interface Part { title: number; first: number; last: number; skip: number }
const total = (cells: UsCell[]) => cells.reduce((a, c) => a + c.ms, 0);
export const isLong = (t: UsTitle) => total(t.chapters.flat()) > LONG_MS;
/** Long, sans cellule répétée, dans l'ordre du disque ; un titre long qui ne l'est pas est un leurre (anti-copie). */
export const isComplete = (t: UsTitle) => isLong(t) && t.chapters.flat().every((c, i, all) => !i || c.first > all[i - 1]!.last);

/** Épisodes du disque dans le titre complet qui a le plus de chapitres (= `UsBox.layout`) ; un texte : pourquoi ils n'y sont pas. */
export function usLayout({ first, last }: UsDisc, titles: UsTitle[]): Part[] | string {
  const t = titles.filter(isComplete).reduce<UsTitle | null>((a, b) => (a && a.chapters.length >= b.chapters.length ? a : b), null);
  if (!t) return `aucun titre complet (${titles.filter(isLong).length} titres de plus d'une heure)`;
  const out: Part[] = [];
  for (let k = 0; k <= last - first; k++) {
    const skip = episodeAt(t, k);
    if (typeof skip === "string") return `titre ${t.title}, épisode ${first + k} : ${skip}`;
    out.push({ title: t.title, first: k * CHAPTERS + 1, last: (k + 1) * CHAPTERS, skip });
  }
  return typeof episodeAt(t, out.length) === "number" ? `titre ${t.title} : plus de ${out.length} épisodes` : out;
}
/** Contrôle le [k]-ième épisode ; rend le nombre de cellules courtes avant son générique. */
function episodeAt(t: UsTitle, k: number): number | string {
  const ch = t.chapters.slice(k * CHAPTERS, (k + 1) * CHAPTERS);
  if (ch.length < CHAPTERS) return `chapitre ${k * CHAPTERS + ch.length + 1} absent`;
  const skip = ch[0]!.findIndex((c) => c.ms >= OPENING[0] && c.ms <= OPENING[1]);
  if (skip < 0) return "pas de générique";
  if (total(ch[0]!.slice(0, skip)) > 30_000) return "générique trop loin";
  const ms = [ch[0]!.slice(skip), ...ch.slice(1)].map(total), all = ms.reduce((a, b) => a + b, 0);
  for (const [i, [what, low, high]] of PARTS.entries()) if (ms[i]! < low || ms[i]! > high) return `${what} de ${Math.floor(ms[i]! / 1000)} s`;
  return all < 23 * MINUTE || all > 27 * MINUTE ? `durée de ${Math.floor(all / 1000)} s` : skip;
}
export interface UsDisc { box: number; disc: number; first: number; last: number }
export function usDisc(text: string): UsDisc | null {
  const m = LABEL.exec(text);
  if (!m) return null;
  const box = Number(m[1]), disc = Number(m[2]), first = FIRST[box - 1]! + (disc - 1) * 7;
  return { box, disc, first, last: Math.min(first + 6, FIRST[box]! - 1) };
}
