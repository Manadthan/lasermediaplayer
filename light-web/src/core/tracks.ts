/** FEAT-074 — pistes son d'un épisode ou d'un titre : noms, et celle qui se lance (= `FilmAudio.start` de light-core, plus la langue choisie en dernier). */
import type { FlacId } from "./drive.ts";

/** FLAC de Drive, ou son du DVD par son sous-flux AC-3. */
export type TrackId = FlacId | `dvd:${number}`;
export const FLACS = ["fr_vf", "jp_broadcast_tv"] as const;
/** Son du DVD ; [stream] null : la page ne sait pas le lire. */
export interface Sound { stream: number | null; lang: string; label: string }
interface Tracked { flacs: Partial<Record<FlacId, unknown>>; sounds: Sound[] }

const LANG: Record<string, string> = { ja: "Japonais", fr: "Français", en: "Anglais", de: "Allemand", es: "Espagnol", it: "Italien", pt: "Portugais", nl: "Néerlandais", zh: "Chinois", ko: "Coréen", ru: "Russe" };
/** « Japonais (DVD) », numéroté si la langue y est plusieurs fois. */
export function nameSounds(all: { stream: number | null; lang: string }[]): Sound[] {
  return all.map(({ stream, lang }, i) => {
    const same = all.filter((s) => s.lang === lang), name = `${LANG[lang] ?? (lang ? lang.toUpperCase() : "Son")} (DVD)`;
    return { stream, lang, label: same.length > 1 ? `${name} ${same.indexOf(all[i]!) + 1}` : name };
  });
}
export const isFlac = (t: TrackId): t is FlacId => !t.startsWith("dvd:");
export const streamOf = (t: TrackId): number | null => (isFlac(t) ? null : Number(t.slice(4)));
const idOf = (s: Sound): TrackId => `dvd:${s.stream!}`;
/** Pistes que la page sait lire : FLAC, puis sons du DVD. */
export const tracksOf = (e: Tracked): TrackId[] => [...FLACS.filter((t) => e.flacs[t]), ...e.sounds.filter((s) => s.stream !== null).map(idOf)];
export const labelOf = (e: Tracked, t: TrackId): string => (t === "fr_vf" ? "VF" : t === "jp_broadcast_tv" ? "JP TV" : e.sounds.find((s) => s.stream !== null && idOf(s) === t)?.label ?? "Son du DVD");
/** Choix gardé d'un disque à l'autre : le FLAC, ou la langue du son du DVD. */
export const preference = (e: Tracked, t: TrackId): string => (isFlac(t) ? t : `dvd:${e.sounds.find((s) => s.stream !== null && idOf(s) === t)?.lang ?? ""}`);

/** Piste à lancer : la 1re de [wanted] que l'épisode a (piste exacte, sinon même langue), sinon sa première. « dvd » : choix d'avant FEAT-074, le japonais. */
export function choose(e: Tracked, ...wanted: (string | null | undefined)[]): TrackId | null {
  const has = tracksOf(e);
  for (const w of wanted) {
    if (!w) continue;
    if ((has as string[]).includes(w)) return w as TrackId;
    const lang = w === "fr_vf" ? "fr" : w === "jp_broadcast_tv" || w === "dvd" ? "ja" : w.slice(4);
    if (lang === "fr" && e.flacs.fr_vf) return "fr_vf";
    const own = e.sounds.find((s) => s.stream !== null && s.lang === lang);
    if (lang && own) return idOf(own);
  }
  return has[0] ?? null;
}
