/**
 * FEAT-107 — épisode ou bonus derrière chaque titre des DVD hors catalogue DBZ, relevé dans les menus des disques : même table que
 * light-core (`DiscTitles`), clé = `Disc.id()`. Un disque ou un titre absent garde « Titre n ».
 */
import table from "../../../light-core/src/main/resources/io/github/manadthan/lmplight/core/disc-titles.json" with { type: "json" };

/** « Épisode 2 », puis le nom de l'épisode ou la version. */
export type TitleName = [label: string, detail?: string];
/** [order] : titres dans l'ordre des épisodes, si ce n'est pas celui du DVD ; [starts] : titre → chapitre où commence chacun des [episodes]. */
export interface DiscNames { disc: string; order?: number[]; episodes?: TitleName[]; starts?: Record<string, number[]>; titles: Record<string, TitleName> }

export const DISCS = table as unknown as Record<string, DiscNames>;
export const namesOf = (id: string): DiscNames | null => (Object.hasOwn(DISCS, id) ? DISCS[id]! : null);
export const full = ([label, detail]: TitleName) => (detail ? `${label} — ${detail}` : label);
/** Les titres de [order] d'abord, puis les autres comme sur le DVD. */
export function sorted<T extends { title: number }>(names: DiscNames | null, all: T[]): T[] {
  const order = names?.order, rank = (t: T) => { const i = order!.indexOf(t.title); return i < 0 ? order!.length : i; };
  return order ? [...all].sort((a, b) => rank(a) - rank(b)) : all;
}
/** Épisodes d'un titre qui contient tout le disque : chapitre (à partir de 1) → nom. */
export function chapterNames(names: DiscNames | null, title: number): Record<number, string> | undefined {
  const starts = names?.starts?.[title];
  return starts && Object.fromEntries(starts.map((c, i) => [c, full(names!.episodes![i]!)]));
}
