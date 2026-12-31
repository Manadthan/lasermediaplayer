/**
 * FEAT-110 — toute la bibliothèque en cases, pour la grille, la liste et la recherche, sans rien demander à Drive. Portage de `HomeShelf.kt` (light-core),
 * qui fait foi ; égalité vérifiée par test/home.test.ts.
 */
import type { Cd, CdEntry } from "./cd.ts";
import { entries, keyOf, natural, OTHER, titleOf, type Entry, type Series, type ShelfDisc } from "./library.ts";
import { filmDisc, gtDisc, gtTitle } from "./series.ts";
import { full, namesOf } from "./titles.ts";

export const VIEWS = { rows: "Rangées", grid: "Grille", list: "Liste" } as const;
export const SORTS = { name: "Nom", played: "Dernier lu", added: "Ajout récent" } as const;
export const TYPES = { all: "Tout", dvd: "DVD", cd: "CD" } as const;
export const STATUSES = { going: "En cours", unseen: "Non vus", kept: "Téléchargés" } as const;
export type View = keyof typeof VIEWS;
export type Sort = keyof typeof SORTS;
export type Kind = keyof typeof TYPES;
export type Status = keyof typeof STATUSES;
/** Un type et au plus un état. */
export interface HomeFilter { kind: Kind; status: Status | null }
export const EVERYTHING: HomeFilter = { kind: "all", status: null };
/** Valeur gardée par une autre version, ou abîmée : [other]. */
export const known = <K extends string>(all: Record<K, string>, v: unknown, other: K): K => (typeof v === "string" && Object.hasOwn(all, v) ? (v as K) : other);
export const nextSort = (s: Sort): Sort => { const all = Object.keys(SORTS) as Sort[]; return all[(all.indexOf(s) + 1) % all.length]!; };
/** Retoucher un état l'enlève. */
export const toggle = (f: HomeFilter, s: Status): HomeFilter => ({ ...f, status: f.status === s ? null : s });
/** S11 — hors ligne : ni CD, ni choix du type, ni « Téléchargés » (tous le sont). */
export const offlineFilter = (f: HomeFilter): HomeFilter => ({ kind: "all", status: f.status === "kept" ? null : f.status });

/** Ce que l'appareil sait de chaque disque ; une date à 0 : inconnue. */
export interface HomeFacts {
  /** Tout vu ; au moins un épisode vu ou commencé. */ seen(d: ShelfDisc): boolean; touched(d: ShelfDisc): boolean;
  kept(d: ShelfDisc): boolean; playedAt(d: ShelfDisc): number;
  /** S8 : identifiant lu dans le disque ouvert. */ openedId(d: ShelfDisc): string | null;
  cdStarted(d: Cd): boolean; cdPlayedAt(d: Cd): number;
}
interface Common { title: string; subtitle: string; count: number; going: boolean; unseen: boolean; kept: boolean; playedAt: number; addedAt: number; words: SearchWords }
export interface DvdCase extends Common { kind: "dvd"; series: Series; entry: Entry; name: string }
export interface CdCase extends Common { kind: "cd"; entry: CdEntry }
export type HomeCase = DvdCase | CdCase;
/** S7 — « Épisode 1 — The Pilot », dans « Friends, Saison 1 · Disque 1 ». */
export interface HomeEpisode { title: string; place: string; series: Series; disc: ShelfDisc }
export interface HomeResult { dvds: DvdCase[]; cds: CdCase[]; episodes: HomeEpisode[] }

/** Texte cherchable : casse, accents et ponctuation ignorés ; un nombre cherché est un nombre entier (« 3 » ne trouve pas « 13 »). */
class SearchWords {
  private readonly text: string; private readonly numbers: Set<string>;
  constructor(parts: (string | null)[]) {
    this.text = keyOf(parts.filter((p) => p !== null).join(" "));
    this.numbers = new Set((this.text.match(/[0-9]+/g) ?? []).map(bare));
  }
  has(token: string): boolean {
    if (!/^[0-9]+$/.test(token)) return this.text.includes(token);
    const n = bare(token);
    return this.numbers.has(n) || (n.length >= REFERENCE && [...this.numbers].some((x) => x.startsWith(n)));
  }
}
const bare = (n: string) => n.replace(/^0+/, "");
/** Un nombre aussi long est le début d'une référence (« 1037 » pour DSSD10371). */
const REFERENCE = 4;
export const tokensOf = (query: string) => keyOf(query).split(" ").filter(Boolean);

/** Nom de case qui ne dit rien sans celui de sa série. */
const VAGUE = /^((vol|volume|tome|partie|part|saison|season|coffret|box|disque|disc|dvd|film) [0-9]|the movies$|[0-9]+$)/;
const REPEATED = /^Épisodes |\(copie\)$/;
const discsOf = (e: CdEntry) => e.discs?.map((d) => d.cd) ?? [e.cd];
const playable = (d: Cd) => d.tracks.some((t) => t.file);
const latest = (all: number[]) => Math.max(0, ...all);

export class HomeShelf {
  /** Dans l'ordre « Nom », DVD puis CD. */
  readonly cases: HomeCase[];
  private readonly facts: HomeFacts;
  private readonly found = new Map<DvdCase, { episode: HomeEpisode; own: SearchWords; all: SearchWords }[]>();
  constructor(series: Series[], cds: CdEntry[], facts: HomeFacts) {
    this.facts = facts;
    const other = (s: Series) => Number(s.name === OTHER);
    this.cases = [...[...series].sort((a, b) => other(a) - other(b) || natural(a.key, b.key)).flatMap((s) => entries(s).map((e) => this.dvd(s, e))),
      ...cds.map((e) => this.cd(e)).sort((a, b) => natural(a.title, b.title))];
  }

  show(filter: HomeFilter, sort: Sort, query = ""): HomeResult {
    const tokens = tokensOf(query), kept = sorted(this.cases.filter((c) => matches(c, filter)), sort), found = kept.filter((c) => tokens.every((t) => c.words.has(t)));
    return {
      dvds: found.filter((c) => c.kind === "dvd"), cds: found.filter((c) => c.kind === "cd"),
      // le nom de la série seul ne fait pas sortir tous ses épisodes
      episodes: tokens.length ? kept.filter((c) => c.kind === "dvd").flatMap((c) => this.episodesOf(c)).filter((e) => tokens.every((t) => e.all.has(t)) && tokens.some((t) => e.own.has(t))).map((e) => e.episode) : [],
    };
  }
  /** S5 — nombre de cases que montrerait [filter]. */
  count(filter: HomeFilter, query = ""): number { const tokens = tokensOf(query); return this.cases.filter((c) => matches(c, filter) && tokens.every((t) => c.words.has(t))).length; }

  private dvd(s: Series, entry: Entry): DvdCase {
    const { box, discs } = entry, f = this.facts, name = box?.name ?? discs[0]!.label, other = s.name === OTHER, touched = discs.some((d) => f.touched(d));
    const vague = !other && VAGUE.test(keyOf(name));
    return {
      kind: "dvd", series: s, entry, name, count: discs.length,
      title: vague ? s.name : name, subtitle: vague ? name : other || keyOf(name) === keyOf(s.name) ? "DVD" : s.name,
      going: touched && !discs.every((d) => f.seen(d)), unseen: !touched, kept: discs.some((d) => f.kept(d)),
      playedAt: latest(discs.map((d) => f.playedAt(d))), addedAt: latest(discs.map((d) => d.file.added ?? 0)),
      words: new SearchWords([s.name, name, ...discs.map((d) => titleOf(d.file)), discs.length === 1 ? discs[0]!.label : ""]),
    };
  }
  private cd(entry: CdEntry): CdCase {
    const discs = discsOf(entry), artist = entry.discs || playable(entry.cd) ? entry.artist : "Indisponible";
    return {
      kind: "cd", entry, title: entry.title, subtitle: artist ?? "CD audio", count: discs.length, going: discs.some((d) => this.facts.cdStarted(d)), unseen: false, kept: false,
      playedAt: latest(discs.map((d) => this.facts.cdPlayedAt(d))), addedAt: latest(discs.map((d) => d.added ?? 0)), words: new SearchWords([entry.title, ...discs.flatMap((d) => [d.title, d.artist, d.discTitle])]),
    };
  }

  private episodesOf(c: DvdCase) {
    const old = this.found.get(c); if (old) return old;
    const all = c.entry.discs.flatMap((d) => {
      const place = [c.subtitle === "DVD" ? c.title : `${c.series.name}, ${c.name}`, ...(c.count > 1 ? [`Disque ${d.box!.number}`] : [])].join(" · ");
      return this.titlesOf(d).map((title) => ({ episode: { title, place, series: c.series, disc: d }, own: new SearchWords([title]), all: new SearchWords([title, place, titleOf(d.file)]) }));
    });
    this.found.set(c, all); return all;
  }
  /** « Épisode 105 », « Épisode 1 — The Pilot », « Fusions » : sans les bonus, ni les titres qui en répètent d'autres. */
  private titlesOf(d: ShelfDisc): string[] {
    const file = titleOf(d.file);
    if (d.episodes) {
      const [a, b] = d.episodes, gt = d.volume === null && gtDisc(file) !== null;
      return Array.from({ length: b - a + 1 }, (_, i) => [`Épisode ${a + i}`, gt ? gtTitle(a + i) : ""].filter(Boolean).join(" — "));
    }
    const id = this.facts.openedId(d) ?? d.file.discId, t = id ? namesOf(id) : null;
    const named = t ? [...Object.values(t.titles).filter(([label, detail]) => detail && !REPEATED.test(label)), ...Object.values(t.starts ?? {}).flatMap((s) => s.map((_, i) => t.episodes![i]!))].map(full) : [];
    return [...(filmDisc(file)?.films ?? []), ...new Set(named)];
  }
}
export const matches = (c: HomeCase, { kind, status }: HomeFilter) => (kind === "all" || c.kind === kind) && (status === null || c[status]);
/** Tri stable : à date égale ou inconnue (à la fin), l'ordre « Nom ». */
const sorted = (all: HomeCase[], sort: Sort) => (sort === "name" ? all : [...all].sort(sort === "played" ? (a, b) => b.playedAt - a.playedAt : (a, b) => b.addedAt - a.addedAt));
