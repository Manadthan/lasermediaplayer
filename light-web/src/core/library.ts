/**
 * FEAT-076 — l'accueil : disques rangés par série, coffrets en une case, jaquettes, d'après les seuls noms des fichiers. Portage de `SeriesShelf`,
 * `DiscName`, `BoxShelf`, `CoverIds` et `BackCover` (light-core), qui font foi ; égalité vérifiée par test/library.test.ts.
 */
import { Choices, seats, type Kept, type Naming } from "./choices.ts";
import { episodesIn, firstEpisode, volumeOf } from "./disc.ts";
import type { IsoFile } from "./drive.ts";
import { FILMS_NAME, filmDisc, GT_BONUS, GT_NAME, gtDisc, gtEpisodes, sameDisc } from "./series.ts";
import { US_NAME, usDisc, type UsDisc } from "./us.ts";

export const OTHER = "Autres DVD";
/** Place du disque d'après son nom ; [auto] faux : jamais mis en coffret d'office. */
interface Slot { group: string; base: string; part: string | null; number: number | null; explicit: boolean; auto: boolean; /** Clé du coffret ; [folder] : dossier de 2e niveau qui le fait et le nomme (FEAT-087). */ key: string; folder: string | null }
/** Coffret du disque : clé commune, nom, numéro de la pastille. */
export interface Box { key: string; name: string; number: number }
export interface ShelfDisc { file: IsoFile; label: string; detail: string; episodes: [number, number] | null; cover: IsoFile | null; slot: Slot; box: Box | null;
  /** Série automatique (clé), et volume DBZ : pour renommer (voir `Choices`). */ auto: string | null; volume: number | null }
export interface Series { key: string; name: string; naming: Naming; discs: ShelfDisc[] }
/** Case de l'accueil : un disque, ou un coffret de plusieurs. */
export interface Entry { box: Box | null; discs: ShelfDisc[] }

const plain = (s: string) => s.trim().normalize("NFD").replace(/\p{M}+/gu, "").toLowerCase();
export const keyOf = (name: string) => plain(name).replace(/[\s_.,;:'’-]+/g, " ").trim();
const norm = (s: string) => s.toLowerCase().replace(/[^a-z0-9]+/g, ""), stem = (name: string) => name.replace(/\.[^.]*$/, "");
const upper = (s: string) => s.charAt(0).toUpperCase() + s.slice(1);
export const titleOf = (f: { name: string }) => f.name.replace(/\.iso$/i, "");
/** « disque 10 » après « disque 2 ». */
export function natural(a: string, b: string): number {
  const x = plain(a).match(/\d+|\D+/g) ?? [], y = plain(b).match(/\d+|\D+/g) ?? [];
  for (let i = 0; i < Math.min(x.length, y.length); i++) {
    const p = x[i]!, q = y[i]!, digits = /^\d/.test(p) && /^\d/.test(q), c = digits ? Number(p) - Number(q) : p < q ? -1 : p > q ? 1 : 0;
    if (c) return c;
  }
  return x.length - y.length;
}

interface DiscName { pretty: string; base: string; season?: number; volume?: number; disc?: number; box?: number; prefix?: string; number?: number; tagged: boolean }
const spaced = (raw: string) => raw.replace(/[_.\s]+|\s+-\s+/g, " ").trim();
/** « MA_SERIE » → « Ma Serie » ; noms en minuscules, sigles et chiffres romains gardés. */
export function prettyName(raw: string): string {
  const s = spaced(raw);
  if (/\p{Ll}/u.test(s)) return s;
  return s.split(" ").map((w) => (/^[IVX]+$/.test(w) || !/[AEIOUYÀÂÉÈÊËÎÏÔÙÛÜ]/.test(w) ? w : w.charAt(0) + w.slice(1).toLowerCase())).join(" ");
}
const trimmed = (s: string) => s.replace(/^[ ,-]+|[ ,-]+$/g, "");
export function parseName(raw: string): DiscName {
  let rest = spaced(raw), season: number | undefined, volume: number | undefined, disc: number | undefined, box: number | undefined;
  let m = /^(.*?)[\s(\[-]*\bs0*(\d{1,2})\s*d0*(\d{1,2})[)\]]*$/i.exec(rest);
  if (m) { rest = m[1]!; season = Number(m[2]); disc = Number(m[3]); }
  else if ((m = /^(.*?)[\s(\[-]*\bc0*(\d{1,2})\s*d0*(\d{1,2})[)\]]*$/i.exec(rest))) { rest = m[1]!; box = Number(m[2]); disc = Number(m[3]); }
  while ((m = /^(.*?)[\s(\[,-]*\b(coffret|season|saison|disc|disk|disque|dvd|cd|volume|vol|tome)[\s-]*0*(\d{1,3})[)\]]*$/i.exec(rest))) {
    const n = Number(m[3]), what = m[2]!.toLowerCase();
    if (what === "coffret") { if (disc === undefined) break; box ??= n; }               // « Série Coffret 2 » sans disque : un simple numéro
    else if (/^s/.test(what)) season ??= n;
    else if (/^(vol|tome)/.test(what)) volume ??= n;
    else disc ??= n;
    rest = m[1]!;
  }
  const pretty = prettyName(raw), base = prettyName(trimmed(rest));
  if (season !== undefined || volume !== undefined || disc !== undefined) return { pretty, base, season, volume, disc, box, tagged: base !== "" };
  m = /^(.*?[^\d\s-])[\s-]*(\d{1,8})$/.exec(rest);
  const n = Number(m?.[2]);
  if (!m || (m[2]!.length === 4 && n >= 1900 && n <= 2099)) return { pretty, base, tagged: false };   // une année fait partie du titre
  return { pretty, base, prefix: prettyName(m[1]!.replace(/^[ -]+|[ -]+$/g, "")), number: n, tagged: false };
}

interface Placed { file: IsoFile; name: DiscName; volume: number | null; gt: number | null; us: UsDisc | null; film: { number: number; films: string[] } | null; series: string; folder: string | null; apart: boolean; auto: string | null; numbered: boolean; group: string; number: number | null }
/** Dossiers de rangement qui ne nomment pas une série. */
const PLAIN = new Set(["iso", "isos", "dvd", "dvds", "video", "videos"]);

/** FEAT-087 — « série/coffret/ » : les deux premiers dossiers après le dernier dossier de rangement. */
interface Place { series: string; box: string | null }
function placeOf(path: string | undefined): Place | null {
  const all = (path ?? "").split("/").map((f) => f.trim()).filter(Boolean), from = all.map((f) => PLAIN.has(keyOf(f))).lastIndexOf(true) + 1;
  return all[from] === undefined ? null : { series: all[from]!, box: all[from + 1] ?? null };
}
/**
 * FEAT-084 — où ranger un disque copié à côté : la série des dossiers dont tous les disques reconnus sont de sa famille ; deux séries possibles : aucune.
 * FEAT-087 : dans cette série, le seul dossier qui ait aussi son coffret et sa saison ([part]).
 */
function homesOf(discs: { place: Place | null; family: string | null; part: string }[]): (family: string, part: string) => Place | null {
  const leaves = new Map<string, { place: Place; families: Set<string>; parts: Set<string> }>();
  for (const { place, family, part } of discs) if (place && family !== null) {
    const k = `${keyOf(place.series)}/${place.box === null ? "" : keyOf(place.box)}`, l = leaves.get(k) ?? { place, families: new Set<string>(), parts: new Set<string>() };
    leaves.set(k, l); l.families.add(family); l.parts.add(part);
  }
  return (family, part) => {
    const mine = [...leaves.values()].filter((l) => l.families.size === 1 && l.families.has(family)), same = mine.filter((l) => l.parts.size === 1 && l.parts.has(part));
    return new Set(mine.map((l) => keyOf(l.place.series))).size === 1 ? { series: mine[0]!.place.series, box: same.length === 1 ? same[0]!.place.box : null } : null;
  };
}

/** FEAT-109 S9 — n° de chaque coffret-dossier, dit par ses disques ; vide si l'un n'en a pas un seul, ou si deux ont le même. */
function boxNumbers(members: Placed[]): Map<string, number> {
  const said = new Map<string, Set<number>>(), out = new Map<string, number>();
  for (const p of members) if (p.folder !== null) {
    const k = keyOf(p.folder), n = p.us?.box ?? p.name.box ?? p.name.season, all = said.get(k) ?? new Set<number>();
    said.set(k, all); if (n !== undefined) all.add(n);
  }
  for (const [k, all] of said) if (all.size === 1) out.set(k, [...all][0]!);
  return new Set(out.values()).size < said.size ? new Map() : out;
}

/** [folders] : chemin de chaque sous-dossier de Drive, depuis celui choisi comme racine ; [playedAt] : date de la dernière lecture (0 : jamais). */
export function arrange(files: IsoFile[], images: IsoFile[] = [], folders: ReadonlyMap<string, string> = new Map(), playedAt: (f: IsoFile) => number = () => 0, kept: Kept = {}): Series[] {
  const choices = new Choices(kept, keyOf);
  const names = files.map((f) => parseName(titleOf(f))), numbers = new Map<string, number[]>(), covers = coverFinder(images);
  for (const n of names) if (n.prefix !== undefined) numbers.set(keyOf(n.prefix), [...(numbers.get(keyOf(n.prefix)) ?? []), n.number!]);
  const seen = files.map((file, i) => {
    const name = names[i]!, title = titleOf(file), manual = choices.seriesOf(file.id), place = placeOf(folders.get(file.folder ?? "")), folder = place?.series ?? null;
    const gt = gtDisc(title), us = gt ? null : usDisc(title);
    let volume = gt || us ? null : volumeOf(title);
    // « Dragon Ball film 3 » rangé à la main ou dans un dossier n'est pas le Vol. 3 : seul « Z » le dit
    if (volume && (folder || manual) && !/dbz|dragon[\s_.-]*ball[\s_.-]*z(?![a-z])/i.test(title)) volume = null;
    const film = volume || gt || us ? null : filmDisc(title), key = name.prefix === undefined ? null : keyOf(name.prefix);
    const own = volume ? "Dragon Ball Z" : gt ? GT_NAME : us ? US_NAME : film ? FILMS_NAME : null, alone = own ?? (name.tagged ? name.base : name.prefix ?? null);
    // ce qui rapproche deux disques : la série connue, sinon les deux premiers mots du nom (« Saint Seiya … »)
    const family = own ? `=${keyOf(own)}` : alone === null ? null : keyOf(alone).split(" ").slice(0, 2).join(" ") || null;
    const part = us ? `${us.box}|` : `${name.box ?? ""}|${name.season ?? ""}`;
    return { name, manual, place, part, folder, gt, us, volume, film, key, own, alone, family };
  });
  // un disque sorti de son dossier à la main ne compte plus ; renommer la série du dossier ne l'en sort pas
  const homes = homesOf(seen.filter(({ manual, folder }) => manual === null || (folder !== null && keyOf(choices.nameOf(keyOf(folder)) ?? folder) === keyOf(manual))));
  const placed = files.map((file, i): Placed => {
    const { name, manual, place, part, folder, gt, us, volume, film, key, own, alone, family } = seen[i]!, numbered = key !== null && (numbers.get(key)!.length > 1 || choices.nameOf(key) !== null);
    // copié à côté des dossiers de série : il rejoint le sien, sauf si sa série automatique a été renommée
    const home = folder || family === null || (alone !== null && choices.nameOf(keyOf(alone)) !== null) ? null : homes(family, part);
    const suggested = folder ?? home?.series ?? own ?? (name.tagged ? name.base : numbered ? name.prefix! : null), before = folder ?? alone;
    const series = suggested === null ? OTHER : choices.nameOf(keyOf(suggested)) ?? suggested;
    // déplacé vers une autre série, le disque quitte aussi son coffret
    return { file, name, volume, gt, us, film, numbered, auto: before === null ? null : keyOf(before), series: manual ?? series, folder: manual === null || keyOf(manual) === keyOf(series) ? (place ?? home)?.box ?? null : null, apart: choices.box("box_disc|", file.id) === "apart", group: keyOf(own ?? (name.tagged ? name.base : numbered ? name.prefix! : name.pretty)),
      number: volume ?? gt ?? (us ? (us.box - 1) * 6 + us.disc : null) ?? film?.number ?? name.volume ?? name.disc ?? (numbered ? name.number! : null) };
  });
  const groups = new Map<string, Placed[]>();
  for (const p of placed) groups.set(keyOf(p.series), [...(groups.get(keyOf(p.series)) ?? []), p]);
  const far = (n: number | null) => n ?? Infinity, by = (a: number, b: number) => (a === b ? 0 : a - b);
  const all = [...groups].map(([key, members]): Series & { at: number } => {
    const ranks = boxNumbers(members), rank = (p: Placed) => (p.folder === null ? 0 : ranks.get(keyOf(p.folder)) ?? 0);
    const sorted = [...members].sort((a, b) => Number(a.folder === null) - Number(b.folder === null) || by(rank(a), rank(b)) || natural(a.folder ?? "", b.folder ?? "") || natural(a.group, b.group) || by(a.us ? 0 : a.name.season ?? 0, b.us ? 0 : b.name.season ?? 0) || by(a.name.box ?? 0, b.name.box ?? 0) ||
      by(far(a.number), far(b.number)) || by(a.name.disc ?? 0, b.name.disc ?? 0) || natural(a.name.pretty, b.name.pretty));
    const other = key === keyOf(OTHER), name = other ? OTHER : members[0]!.series, naming = choices.namingOf(key);
    return { key, name, naming, at: Math.max(...members.map((p) => playedAt(p.file))), discs: boxes(name, other, label(sorted, numbers, key, other, naming, covers), choices) };
  });
  return all.sort((a, b) => Number(a.key === keyOf(OTHER)) - Number(b.key === keyOf(OTHER)) || b.at - a.at || natural(a.key, b.key)).map(({ key, name, naming, discs }) => ({ key, name, naming, discs }));
}

function label(sorted: Placed[], numbers: Map<string, number[]>, key: string, other: boolean, naming: Naming, covers: (f: IsoFile) => IsoFile | null): ShelfDisc[] {
  const known = (p: Placed) => p.volume !== null || p.gt !== null || p.us !== null, bases = new Set(sorted.filter((p) => !known(p) && !p.film && p.name.tagged).map((p) => p.group)).size;
  const own = sorted.map((p) => {
    if (!p.numbered || known(p) || p.film || p.name.tagged) return p.number;
    const first = Math.min(...numbers.get(keyOf(p.name.prefix!))!), rank = p.name.number! - first + 1;          // « DSSD10371 » : rang dans la suite ; « Film 3 » : le numéro écrit
    return first >= 100 ? (rank <= 99 ? rank : null) : p.name.number!;
  });
  // FEAT-087 : numéros et noms propres à chaque coffret-dossier d'au moins deux disques
  const all = sorted.map((p) => (p.folder === null || p.apart ? null : keyOf(p.folder))), scope = all.map((k) => (k !== null && all.filter((x) => x === k).length > 1 ? k : null));
  const slots = sorted.map((p, i) => slotOf(p, own[i]!)), places = new Map<number, number>(), uniform = new Set<string>();
  for (const k of new Set(scope)) if (k !== null) {
    const members = scope.flatMap((x, i) => (x === k ? [i] : [])), taken = () => members.flatMap((i) => places.get(i) ?? []);
    for (const i of members) { const n = slots[i]!.number; if (n !== null && !taken().includes(n)) places.set(i, n); }
    for (const i of members) if (!places.has(i)) places.set(i, Math.max(0, ...taken()) + 1);
    // tous les disques numérotés disent le même coffret et la même saison : inutile de les répéter
    if (new Set(members.filter((i) => slots[i]!.explicit).map((i) => `${slots[i]!.group}|${slots[i]!.part ?? ""}`)).size === 1) uniform.add(k);
  }
  const auto = sorted.map((p, i) => {
    const n = p.name;
    if (other) return n.pretty;
    if (scope[i] != null && uniform.has(scope[i]!) && slots[i]!.explicit && !p.gt) return `Disque ${slots[i]!.number}`;
    if (p.volume) return `Vol. ${p.volume}`;
    if (p.gt) return `Disque ${p.gt}${p.gt === GT_BONUS ? " — bonus" : ""}`;
    if (p.us) return `Coffret ${p.us.box}, disque ${p.us.disc}`;
    if (p.film) return `Disque ${p.film.number}`;
    if (n.tagged) {
      const subset = bases < 2 ? null : p.group.startsWith(`${key} `) ? n.base.slice(key.length).replace(/^[ ,:-]+|[ ,:-]+$/g, "") : p.group !== key ? n.base : null;
      return upper([subset, n.box !== undefined && `coffret ${n.box}`, n.season !== undefined && `saison ${n.season}`, n.volume !== undefined && `vol. ${n.volume}`, n.disc !== undefined && `disque ${n.disc}`].filter((x) => x !== null && x !== false).join(", "));
    }
    return p.numbered ? `Disque ${own[i] ?? i + 1}` : n.pretty;
  });
  const free = sorted.flatMap((_, i) => (scope[i] === null ? [i] : [])), usable = free.every((i) => own[i] !== null) && new Set(free.map((i) => own[i])).size === free.length;
  return sorted.map((p, i): ShelfDisc => {
    const n = places.get(i) ?? (usable ? own[i]! : free.indexOf(i) + 1), text = naming === "DISC" ? `Disque ${n}` : naming === "VOLUME" ? `Volume ${n}` : naming === "FILE" ? titleOf(p.file) : auto.filter((x, j) => x === auto[i] && (scope[i] === null || scope[j] === scope[i])).length > 1 ? p.name.pretty : auto[i]!, file = titleOf(p.file);     // jamais deux noms identiques
    const episodes: [number, number] | null = p.volume ? [firstEpisode(p.volume), firstEpisode(p.volume) + episodesIn(p.volume) - 1] : p.gt ? gtEpisodes(p.gt) : p.us ? [p.us.first, p.us.last] : null;
    const detail = episodes ? `ép. ${episodes[0]}-${episodes[1]}` : p.gt ? "téléfilm et bonus" : p.film ? p.film.films.join(" · ") : text === file || text === p.name.pretty || p.name.tagged ? "DVD" : file;
    return { file: p.file, label: text, detail, episodes, cover: covers(p.file), slot: p.folder === null ? slots[i]! : { ...slots[i]!, folder: p.folder, key: `f:${keyOf(p.folder)}`, number: places.get(i) ?? slots[i]!.number, auto: true }, box: null, auto: p.auto, volume: p.volume };
  });
}

function slotOf(p: Placed, number: number | null): Slot {
  const n = p.name, slot = (base: string, part: string | null, x: number | null, explicit: boolean, auto = true): Slot => ({ group: p.group, base, part, number: x, explicit, auto, key: `a:${p.group}|${part ?? ""}`, folder: null });
  if (p.volume) return slot("Dragon Ball Z", null, number, false, false);
  if (p.gt) return slot(GT_NAME, null, number, true);
  if (p.us) return slot(US_NAME, `Coffret ${p.us.box}`, p.us.disc, true);
  if (p.film) return slot(FILMS_NAME, null, number, true);
  if (n.tagged) return slot(n.base, upper([n.box !== undefined && `coffret ${n.box}`, n.season !== undefined && `saison ${n.season}`, n.volume !== undefined && n.disc !== undefined && `vol. ${n.volume}`].filter(Boolean).join(", ")) || null,
    n.disc ?? n.volume ?? null, n.disc !== undefined);
  return p.numbered ? slot(n.prefix!, null, number, false) : slot(n.pretty, null, null, false, false);
}

/** Coffrets : dossier de 2e niveau (FEAT-087) ou choix de l'utilisateur ; sinon même sous-ensemble et même saison, numéros distincts, une seule image au plus ; sans aucune image, seulement si les noms disent « disque ». */
function boxes(series: string, other: boolean, discs: ShelfDisc[], choices: Choices): ShelfDisc[] {
  const bases = new Set(discs.map((d) => d.slot.group)).size, names = new Map<string, string>();
  const place = seats(discs, (d) => choices.box("box_disc|", d.file.id), (d) => (!other && d.slot.auto && d.slot.number !== null ? { key: d.slot.key, number: d.slot.number } : null), (all) => {
    if (all.every((d) => d.slot.folder !== null)) return true;
    const pictures = new Set(all.flatMap((d) => (d.cover ? [d.cover.md5 ?? d.cover.id] : []))).size;
    return pictures === 1 || (!pictures && all.every((d) => d.slot.explicit));
  });
  for (const key of new Set([...place.values()].map((p) => p.key))) {
    const slots = discs.filter((d) => place.get(d)?.key === key), folder = slots.find((d) => d.slot.folder !== null && d.slot.key === key)?.slot.folder;
    if (folder) { names.set(key, folder); continue; }
    const one = <T>(all: T[]): T | null => (new Set(all).size === 1 ? all[0]! : null);
    const base = (bases > 1 || other) && one(slots.map((d) => d.slot.group)) !== null ? slots[0]!.slot.base : null, part = one(slots.map((d) => d.slot.part));
    names.set(key, [base, base === null ? part : part?.toLowerCase()].filter(Boolean).join(", ") || (other ? slots[0]!.label : series));
  }
  return discs.map((d) => { const p = place.get(d); return { ...d, box: p ? { ...p, name: names.get(p.key)! } : null }; });
}

/** Cases de la série : un coffret est à la place de son premier disque, ses disques par numéro. */
export function entries(s: Series): Entry[] {
  const seen = new Set<string>();
  return s.discs.flatMap((d): Entry[] => {
    if (!d.box) return [{ box: null, discs: [d] }];
    if (seen.has(d.box.key)) return [];
    seen.add(d.box.key);
    return [{ box: d.box, discs: s.discs.filter((x) => x.box?.key === d.box!.key).sort((a, b) => a.box!.number - b.box!.number) }];
  });
}
/** Jaquette du disque, sinon celle de son coffret, sinon de sa série (jamais dans « Autres DVD »). */
export const coverIn = (s: Series, d: ShelfDisc): IsoFile | null =>
  d.cover ?? (s.name === OTHER ? null : (d.box && s.discs.find((x) => x.cover && x.box?.key === d.box!.key)?.cover) || s.discs.find((x) => x.cover)?.cover || null);

/** Recherche : chaque mot dans la série, le nom, les films ou le fichier ; un nombre trouve aussi le disque de cet épisode. */
export function search(all: Series[], text: string): { series: Series; disc: ShelfDisc }[] {
  const words = plain(text).split(/\s+/).filter(Boolean);
  return all.flatMap((series) => series.discs.map((disc) => ({ series, disc }))).filter(({ series, disc }) => {
    const hay = plain(`${series.name} ${disc.label} ${disc.detail} ${titleOf(disc.file)} ${titleOf(disc.file).replace(/_/g, " ")}`);
    return words.every((w) => hay.includes(w) || (/^\d+$/.test(w) && disc.episodes !== null && Number(w) >= disc.episodes[0] && Number(w) <= disc.episodes[1]));
  });
}

const IMAGE = /\.(jpe?g|png)$/i, COVER_MAX = 5 * 2 ** 20, BOX_MAX = 15 * 2 ** 20;
export const isImage = (name: string) => IMAGE.test(name);
/** Images de la page d'un disque (dos de la boîte, disque) : fins de nom admises. */
export const KINDS = { back: ["Dos de la boîte", /-back$/i], disk: ["Image du disque", /-dis[ck]$/i] } as const;
export type ImageKind = keyof typeof KINDS;

/** À côté de l'ISO, au même nom ; sinon une image à son nom, majuscules et ponctuation ignorées. */
function coverFinder(images: IsoFile[]): (f: IsoFile) => IsoFile | null {
  const beside = new Map<string, IsoFile>(), named = new Map<string, IsoFile>();
  for (const i of images) if (isImage(i.name) && i.size > 0 && i.size <= COVER_MAX) {
    const b = `${i.folder}/${stem(i.name)}`, n = norm(stem(i.name));
    if (!beside.has(b)) beside.set(b, i);
    if (n && !named.has(n)) named.set(n, i);
  }
  return (f) => beside.get(`${f.folder}/${titleOf(f)}`) ?? named.get(norm(titleOf(f))) ?? null;
}
/** Dos ou image du disque : au nom de l'ISO dans son dossier, à l'identifiant du disque, puis au nom de l'ISO ou à l'étiquette n'importe où. */
export function boxImage(images: IsoFile[], f: IsoFile, label: string, id: string, kind: ImageKind): IsoFile | null {
  const end = KINDS[kind][1], all = images.filter((i) => isImage(i.name) && i.size > 0 && i.size <= BOX_MAX && end.test(stem(i.name))), base = (i: IsoFile) => stem(i.name).replace(end, ""), iso = titleOf(f);
  return all.find((i) => i.folder === f.folder && base(i).toLowerCase() === iso.toLowerCase()) ?? all.find((i) => id !== "" && base(i).toLowerCase() === id.toLowerCase()) ??
    [iso, label].map((n) => sameDisc(norm(n))).filter(Boolean).map((n) => all.find((i) => sameDisc(norm(base(i))) === n)).find(Boolean) ?? null;
}
