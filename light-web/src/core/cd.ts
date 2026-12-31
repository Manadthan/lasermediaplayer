/** FEAT-081 — CD copiés sur Drive (`CD/<dossier>/album.json`) : = `CdLibrary`, `CdQueue`, `CdResumeStore` et `CdShelf` de light-core. */
import { Choices, seats, type Kept } from "./choices.ts";
import type { IsoFile } from "./drive.ts";
import { keyOf } from "./library.ts";

export interface CdFolder { id: string; name: string; files: IsoFile[] }
export interface CdTrack { number: number; title: string; artist: string | null; ms: number; file: IsoFile | null }
export const CD_IMAGES = { front: ["Pochette", ["front"]], back: ["Dos de la pochette", ["back"]], disc: ["Image du disque", ["disc", "disk"]] } as const;
export type CdImage = keyof typeof CD_IMAGES;
/** [readable] faux : `album.json` illisible ; [number] : place dans un coffret. */
export interface Cd { id: string; title: string; artist: string | null; year: string | null; readable: boolean; tracks: CdTrack[]; images: Record<CdImage, IsoFile[]>; number: number | null; discTitle: string | null; /** Arrivée d'`album.json` sur Drive (ms). */ added?: number }
/** Une case de la rangée : un CD, ou les disques d'un même album. */
export interface CdEntry { /** du coffret */ key: string | null; title: string; artist: string | null; year: string | null; discs: { number: number; cd: Cd }[] | null; cd: Cd }

const MAX_IMAGE = 15 * 1024 * 1024, DISC = /[\s([,_-]+(?:disque|disc|disk|cd)[\s_.-]*0*(\d{1,2})[)\]]*$/i, COPY = /\s*\([0-9A-Za-z]{8}\)$/;
export const numberOf = (name: string): number | null => Number(DISC.exec(name.trim().replace(COPY, ""))?.[1] ?? 0) || null;
export const albumOf = (title: string): string => title.trim().replace(DISC, "").trim() || title;
const clean = (x: unknown): string | null => (typeof x === "string" && x.trim() ? x.trim() : null);

interface Album { id: string; artist?: string | null; title?: string | null; year?: string | null; discNumber?: unknown; discTitle?: unknown; tracks: { number: number; title?: string | null; artist?: string | null; durationMs?: number; file?: string }[] }
function parse(json: string | null): Album | null {
  try {
    const a = JSON.parse(json ?? "") as Album, text = (x: unknown) => x === undefined || x === null || typeof x === "string";
    return typeof a.id === "string" && [a.artist, a.title, a.year].every(text) && Array.isArray(a.tracks) && a.tracks.length > 0 &&
      a.tracks.every((t) => Number.isInteger(t.number) && text(t.title) && text(t.artist) && (t.file === undefined || typeof t.file === "string") && (t.durationMs === undefined || Number.isInteger(t.durationMs))) ? a : null;
  } catch { return null; }
}

/** = `CdFiles.safe` : nom accepté par Drive, Windows et Android ; [end] reste entier même si [name] est coupé. */
const safe = (name: string, end = "") => (name.normalize("NFC").replace(/[\x00-\x1f/\\:*?"<>|]/g, "_").slice(0, 120 - end.length).replace(/^[ .]+|[ .]+$/g, "") || "_") + end;
/**
 * FEAT-104 — nom d'un dossier de CD, comparé à celui que la copie lui a donné (= `CdNames.folder`). [changed] : ce n'est plus lui.
 * [title] : le titre choisi par l'utilisateur ; null si seul un numéro de disque a changé, ou un caractère remplacé par la copie.
 */
function folderName(folder: string, a: Album, number: number | null): { changed: boolean; title: string | null } {
  const id = [...a.id].filter((c) => /[\p{L}\p{Nd}]/u.test(c)).join("").slice(0, 8), end = ` (${id})`, bare = (s: string) => (s.endsWith(end) ? s.slice(0, -end.length) : s);
  const name = folder.normalize("NFC").trim().replaceAll("∕", "/"), title = clean(a.title), artist = clean(a.artist);
  const base = title === null ? `CD inconnu ${id}` : artist === null ? title : `${artist} - ${title}`, plain = safe(base), numbered = title !== null && number !== null ? safe(base, ` (Disque ${number})`) : plain;
  const changed = ![plain, numbered].flatMap((x) => [x, safe(x + end)]).concat(safe(`CD inconnu ${id}`)).includes(safe(name));
  // un nom coupé à 120 caractères l'est plus tôt avec un numéro
  const album = albumOf(bare(safe(name))); if (!changed || album === plain || (number !== null && album === albumOf(numbered))) return { changed, title: null };
  const by = artist === null ? null : safe(`${artist} - x`).slice(0, -1), own = bare(name);
  const rest = by !== null && safe(`${own.slice(0, by.length)}x`).slice(0, -1).toLowerCase() === by.toLowerCase() ? own.slice(by.length).trim() : own;
  return { changed, title: rest || own || null };
}

/** Le CD d'un dossier ; ne lève jamais d'erreur. */
export function cdOf(f: CdFolder, json: string | null): Cd {
  const a = parse(json), artist = clean(a?.artist), files = new Map(f.files.map((x) => [x.name, x])), raw = Number(a?.discNumber ?? 0);
  const images = (kind: CdImage) => {
    const names: readonly string[] = CD_IMAGES[kind][1], base = (x: IsoFile) => x.name.slice(0, x.name.lastIndexOf(".")).toLowerCase(), fits = (x: IsoFile) => x.size > 0 && x.size <= MAX_IMAGE;
    const found = f.files.filter((x) => fits(x) && /\.(jpe?g|png)$/i.test(x.name) && names.includes(base(x))).sort((x, y) => names.indexOf(base(x)) - names.indexOf(base(y)) || (x.name < y.name ? -1 : 1)), cover = files.get("cover.jpg");
    return kind === "front" && cover && fits(cover) ? [...found, cover] : found;
  };
  const written = Number.isInteger(raw) && raw > 0 ? raw : null, ended = numberOf(f.name), name = a && folderName(f.name, a, written);
  return {
    id: clean(a?.id) ?? `CD/${f.name}/`, title: name?.title ?? clean(a?.title) ?? f.name, artist, year: clean(a?.year), readable: a !== null,
    tracks: (a?.tracks ?? []).map((t) => { const by = clean(t.artist), file = files.get(t.file ?? ""); return { number: t.number, title: clean(t.title) ?? `Piste ${t.number}`, artist: by === artist ? null : by, ms: t.durationMs ?? 0, file: file && file.size > 0 ? file : null }; }),
    images: { front: images("front"), back: images("back"), disc: images("disc") }, number: name?.changed ? ended ?? written : written ?? ended, discTitle: a && clean(a.discTitle), ...(files.get("album.json")?.added ? { added: files.get("album.json")!.added } : {}),
  };
}

/** Coffrets de CD : choix de l'utilisateur ; sinon même artiste, même album, numéro connu et distinct, à la place du premier. */
export function shelf(cds: Cd[], kept: Kept = {}): CdEntry[] {
  const choices = new Choices(kept, keyOf), place = seats(cds, (d) => choices.box("box_cd|", d.id), (d) => (d.readable && d.number ? { key: `a:${keyOf(d.artist ?? "")}|${keyOf(albumOf(d.title))}`, number: d.number } : null), () => true), done = new Set<string>();
  return cds.flatMap((d): CdEntry[] => {
    const at = place.get(d);
    if (!at) return [{ key: null, title: d.title, artist: d.artist, year: d.year, discs: null, cd: d }];
    if (done.has(at.key)) return [];
    done.add(at.key);
    const discs = cds.filter((x) => place.get(x)?.key === at.key).map((cd) => ({ number: place.get(cd)!.number, cd })).sort((a, b) => a.number - b.number), first = (discs.find((x) => x.cd.readable) ?? discs[0]!).cd;
    return [{ key: at.key, title: albumOf(first.title), artist: first.artist, year: first.year, discs, cd: discs[0]!.cd }];
  });
}

/** Pistes présentes, dans l'ordre : rangs dans le CD. */
export class CdQueue {
  private order: number[];
  constructor(d: Cd) { this.order = d.tracks.flatMap((t, i) => (t.file ? [i] : [])); }
  /** [track], ou la première présente après elle. */
  from(track: number): number | null { return this.order.find((i) => i >= track) ?? null; }
  after(track: number): number | null { return this.order.find((i) => i > track) ?? null; }
  /** « Précédent » : début de la piste après 3 s, sinon la piste d'avant. */
  before(track: number, ms: number): number { return ms > 3_000 ? track : this.order.filter((i) => i < track).at(-1) ?? track; }
  remove(track: number) { this.order = this.order.filter((i) => i !== track); }
}

export interface CdPoint { track: number; ms: number }
/** Points de reprise, un par CD, par numéro de piste : le CD peut être recopié ; 3e champ : date de l'écoute (FEAT-110), comme `CdResumeStore`. */
export function keep(all: Kept, d: Cd, track: number, ms: number, now = Date.now()): Kept {
  const { [d.id]: _, ...rest } = all, t = d.tracks[track];
  return !t ? all : track === 0 && ms < 5_000 ? rest : { ...rest, [d.id]: `${t.number};${Math.max(0, Math.floor(ms))};${now}` };
}
export const playedAt = (all: Kept, d: Cd): number => Number(/^-?\d+;-?\d+;(\d+)$/.exec(all[d.id] ?? "")?.[1] ?? 0);
export function pointOf(all: Kept, d: Cd): CdPoint | null {
  const m = /^(-?\d+);(-?\d+)/.exec(all[d.id] ?? "");
  if (!m) return null;
  const track = d.tracks.findIndex((t) => t.number === Number(m[1]) && t.file), ms = Number(m[2]);
  return track < 0 ? null : { track, ms: d.tracks[track]!.ms >= 1 && ms >= d.tracks[track]!.ms ? 0 : ms };
}
