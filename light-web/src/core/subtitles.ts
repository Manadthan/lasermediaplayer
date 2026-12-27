/**
 * FEAT-072 — sous-titres SRT / WebVTT (texte seul) : lecture, réplique d'un instant, fichier d'un épisode. Portage de
 * `Subtitles.kt` et `SubtitleNames.kt` ; l'égalité est vérifiée par test/subtitles.test.ts.
 */
import type { Episode } from "./disc.ts";
import type { IsoFile } from "./drive.ts";
import { gtEpisodeOf, ownedByGt } from "./series.ts";

export const LANGS = ["fr", "en", "ja"] as const;
export type Lang = (typeof LANGS)[number];
/** Début et fin (ms) sur l'axe de l'image. */
export interface Cue { start: number; end: number; text: string }

const TIME = String.raw`(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})`;
const TIMING = new RegExp(String.raw`^\s*${TIME}\s*-->\s*${TIME}`), TAG = /<[^>]*>|\{\\[^}]*\}/g, NUMBER = /^\p{Nd}*$/u;

/** UTF-8 ou UTF-16 d'après la marque de début, UTF-8 strict, sinon Windows-1252. */
export function decodeText(b: Uint8Array): { text: string; charset: string } {
  const wide = b[0] === 0xff && b[1] === 0xfe ? "UTF-16LE" : b[0] === 0xfe && b[1] === 0xff ? "UTF-16BE" : null;
  if (wide) return { text: new TextDecoder(wide).decode(b), charset: wide };
  try { return { text: new TextDecoder("utf-8", { fatal: true }).decode(b), charset: "UTF-8" }; } catch { return { text: new TextDecoder("windows-1252").decode(b), charset: "windows-1252" }; }
}

export function parse(bytes: Uint8Array): { cues: Cue[]; ignored: number; charset: string } {
  const { text, charset } = decodeText(bytes), cues: Cue[] = [], all = text.replace(/\r\n?/g, "\n").split("\n");
  let ignored = 0, cue: Cue | null = null, garbage = false, lines: string[] = [];
  const flush = () => {
    if (cue) {
      cue.text = lines.map((l) => l.replace(TAG, "").trim()).filter(Boolean).join("\n");
      if (cue.text) cues.push(cue); else ignored++;
    } else if (garbage) ignored++;
    cue = null; garbage = false; lines = [];
  };
  all.forEach((raw, i) => {
    const line = raw.trimEnd(), m = TIMING.exec(line);
    if (m) {
      // un numéro de réplique collé au bloc d'avant (ligne vide manquante) n'est pas du texte
      if (cue && lines.length && NUMBER.test(lines.at(-1)!.trim())) lines.pop();
      flush();
      const start = ms(m, 1), end = ms(m, 5);
      if (end <= start) garbage = true; else cue = { start, end, text: "" };
    } else if (!line) flush();
    else if (cue) lines.push(line);
    else if (!garbage && !(i === 0 && line.trim().startsWith("WEBVTT")) && !(NUMBER.test(line.trim()) && TIMING.test(all[i + 1] ?? ""))) garbage = true;
  });
  flush();
  return { cues: cues.sort((a, b) => a.start - b.start), ignored, charset };
}
const ms = (m: RegExpExecArray, i: number) => ((Number(m[i] ?? 0) * 60 + Number(m[i + 1])) * 60 + Number(m[i + 2])) * 1000 + Number(m[i + 3]!.padEnd(3, "0"));

/** Texte à l'instant [at] (ms) : répliques simultanées l'une sous l'autre ; vide : rien. */
export function textAt(cues: Cue[], at: number): string {
  const out: string[] = [];
  for (const c of cues) { if (c.start > at) break; if (at < c.end) out.push(c.text); }
  return out.join("\n");
}

const WORDS: Record<Lang, string[]> = {
  fr: ["fr", "fre", "fra", "french", "francais", "vostfr", "vf"], en: ["en", "eng", "english", "vosten"], ja: ["ja", "jp", "jpn", "japanese", "japonais"],
};
const stem = (name: string) => (name.includes(".") ? name.slice(0, name.lastIndexOf(".")) : name);
function langOf(name: string): Lang | null {
  const words = new Set(stem(name.toLowerCase()).split(/[^a-z0-9]+/));
  return LANGS.find((l) => WORDS[l].some((w) => words.has(w))) ?? null;
}
/** Fichier d'un titre de DVD (`…_T01_FR.srt`) : jamais celui d'un épisode DBZ. */
const TITLE_FILE = /[\s_-]T\d{1,2}[\s_-][A-Za-z]{2,}\.[^.]+$/i;

type Found = Partial<Record<Lang, IsoFile>>;
/** Un fichier par langue : `.srt` d'abord, puis le nom le plus court ; entre deux de même nom, le plus récent (Drive ne donne pas le dossier, que Light regarde aussi). */
function byLanguage(files: IsoFile[], langOfFile: (name: string) => Lang | null): Found {
  const out: Found = {}, late = (f: IsoFile) => (/\.srt$/i.test(f.name) ? 0 : 1);
  const mine = files.filter(({ name }) => /\.(srt|vtt)$/i.test(name));
  mine.sort((a, b) => late(a) - late(b) || a.name.length - b.name.length || (a.name < b.name ? -1 : a.name > b.name ? 1 : (b.modified ?? "") < (a.modified ?? "") ? -1 : 1));
  for (const l of LANGS) { const f = mine.find((x) => langOfFile(x.name) === l); if (f) out[l] = f; }
  return out;
}
const numbered = (name: string, n: number) => new RegExp(String.raw`(?<![0-9A-Za-z])0*${n}(?![0-9])`).test(stem(name));
const plain = (name: string) => name.replace(/[\s_-]+/g, " ").trim();
/** Fichiers `<ISO>_T<nn>_<LANGUE>.srt` : la langue est lue après le n° de titre, pas dans le nom du disque. */
function forTitle(iso: string, title: number, files: IsoFile[]): Found {
  const disc = plain(iso.replace(/\.iso$/i, "")).toLowerCase(), end = new RegExp(`^ T0*${title}(?![0-9])`, "i");
  const rest = (name: string) => { const p = plain(name); return disc && p.toLowerCase().startsWith(disc) && end.test(p.slice(disc.length)) ? p.slice(disc.length).replace(end, "") : null; };
  return byLanguage(files.filter((f) => rest(f.name) !== null), (name) => langOf(rest(name)!));
}
/** Sous-titres d'un épisode ou d'un titre du disque [iso] (= `EpisodeSubtitles.forRef`) ; GT accepte les deux formes, l'épisode d'abord. */
export function subtitlesOf(e: Pick<Episode, "kind" | "number" | "title">, iso: string, files: IsoFile[]): Found {
  if (e.kind === "dbz" || e.kind === "us") return byLanguage(files.filter(({ name }) => numbered(name, e.number) && !TITLE_FILE.test(name) && !ownedByGt(name)), langOf);
  const titled = forTitle(iso, e.title, files);
  return e.kind === "title" ? titled : { ...titled, ...byLanguage(files.filter((f) => ownedByGt(f.name) && gtEpisodeOf(f.name) === e.number), langOf) };
}
