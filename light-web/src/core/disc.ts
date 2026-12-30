/**
 * FEAT-070 — ouverture d'un ISO de DVD : ISO 9660, VIDEO_TS.IFO, VTS_nn_0.IFO, épisodes Pony Canyon ; FEAT-074 : GT, films et titres d'un DVD quelconque. Portage du strict
 * nécessaire de `Iso9660`, `Ifo`, `VtsIfo` et `LightDisc` (light-core) ; l'égalité est vérifiée par test/media.test.ts.
 */
import { md5 } from "./md5.ts";
import { FILMS_NAME, filmDisc, filmProblem, FIRST_TITLE, GT_BONUS, GT_NAME, gtDisc, gtEpisodes, gtProblem, gtTitle, isGt, isKai, type TitleInfo } from "./series.ts";
import { chapterNames, namesOf, sorted } from "./titles.ts";
import { isComplete, isLong, US_KEY, US_NAME, usDisc, usLayout, type Part, type UsTitle } from "./us.ts";
import { ascii, be16, be32, DiscError, le32, SECTOR, u8, type ByteSource } from "./bytes.ts";

/** Cellule à lire, en secteurs absolus de l'ISO (bornes incluses), avec de quoi sauter dedans. */
export interface Cell {
  first: number; lastVobu: number; last: number;
  /** Chapitre de l'épisode, à partir de 1. */
  chapter: number;
  /** 1er secteur absolu de chaque VOBU. */
  vobus: number[];
  /** Table de temps de l'IFO : [secteur absolu, instant depuis le début de la cellule (90 kHz, approché)]. */
  times: [number, number][];
}
/**
 * Épisode ou titre à lire ; [title] : son n° sur le DVD, unique sur le disque ; un épisode de la Dragon Box US est une [part] d'un titre, et a une clé à lui. [number] : n° d'épisode, ou de titre si [kind] est « title ».
 * [name] : titre de l'épisode ou du film ; pour un titre d'un disque relevé (FEAT-107), « Épisode 2 », [detail] son nom, [chapterNames] ceux des chapitres où commence un épisode ; [ms] : durée de l'IFO (0 : non lue) ; [minor] : court, ou jumeau d'un autre ; [next] : titre à enchaîner.
 */
export interface Episode { kind: "dbz" | "gt" | "us" | "title"; number: number; title: number; name: string; ms: number; minor: boolean; next: number | null; part?: Part; detail?: string; chapterNames?: Record<number, string> }
/** Sous-titres dessinés du DVD : sous-flux, langue. */
export interface DvdSpu { stream: number; lang: string }
/** Ce que l'IFO dit d'un titre. */
export interface Title extends TitleInfo { sounds: DvdSound[]; subtitles: DvdSpu[]; wide: boolean; pal: boolean }
/** Piste son écrite dans l'IFO ; [stream] : sous-flux AC-3 (0x80 à 0x87), null si la page ne sait pas la lire. */
export interface DvdSound { stream: number | null; codec: string; lang: string }
interface FsEntry { name: string; sector: number; length: number; dir: boolean }

const HEAD = 512;
const MENU_BYTES = 500_000;
const FIVE = [23, 24, 25];
const VOLUMES = 49;
/** Titres montrés d'un DVD quelconque ; et assez longs pour s'enchaîner. */
const SHOWN_MS = 60_000, CHAINED_MS = 20 * 60_000;
/** Titre « tout lire » des volumes Pony Canyon. */
export const PLAY_ALL = 1;
export const episodesIn = (v: number) => (v < 1 || v > VOLUMES ? 0 : FIVE.includes(v) ? 5 : 6);
export const firstEpisode = (v: number) => (v - 1) * 6 + 1 - FIVE.filter((x) => x < v).length;

/** N° de volume d'après l'étiquette (`DBZ_VOL_18`, `DRAGON_BALL_Z_18`), sans les disques Dragon Ball GT ni Kai. */
export function volumeOf(label: string): number | null {
  if (!/(dbz|dragon[\s_]*ball)/i.test(label) || isGt(label) || isKai(label)) return null;
  const m = /(?<!\d)(\d{1,2})(?!.*\d)/.exec(label.replace(/\.iso$/i, ""));
  const v = m ? Number(m[1]) : 0;
  return v >= 1 && v <= VOLUMES ? v : null;
}

/** Nom d'un ISO, à montrer. */
export const pretty = (name: string) => name.replace(/\.iso$/i, "").replace(/_/g, " ").trim();
const DBZ_NAME = "Dragon Ball Z";

export class Disc {
  readonly label: string;
  /** Volume DBZ, sinon null. */
  readonly volume: number | null;
  /** « Dragon Ball Z, Vol. 18 », « Dragon Ball GT, disque 1 », sinon le nom du fichier. */
  name = "";
  episodes: Episode[] = [];
  /** Pourquoi un disque GT, US ou de films s'ouvre en simple liste de titres. */
  problem: string | null = null;
  private source: ByteSource;
  private files: Map<string, FsEntry>;
  private titles: { set: number; title: number }[];
  private vts = new Map<number, Promise<Vts>>();
  private ifos = new Map<number, Promise<Uint8Array | null>>();

  private constructor(source: ByteSource, label: string, volume: number | null, files: Map<string, FsEntry>, titles: { set: number; title: number }[]) {
    this.source = source; this.label = label; this.volume = volume; this.files = files; this.titles = titles;
  }

  private list(kind: "dbz" | "gt", first: number, count: number): Episode[] {
    return Array.from({ length: count }, (_, i) => ({ kind, number: first + i, title: FIRST_TITLE + i, name: kind === "gt" ? gtTitle(first + i) : "", ms: 0, minor: false, next: i + 1 < count ? FIRST_TITLE + i + 1 : null }));
  }

  /** Ce que contient le disque, d'après son étiquette puis le nom de l'ISO (= `LightDisc`). */
  private async arrange(isoName: string) {
    if (this.volume) { this.name = `${DBZ_NAME}, Vol. ${this.volume}`; this.episodes = this.list("dbz", firstEpisode(this.volume), episodesIn(this.volume)); return; }
    const all = await this.allTitles(), gt = gtDisc(this.label) ?? gtDisc(isoName), us = gt ? null : usDisc(this.label) ?? usDisc(isoName), box = gt || us ? null : filmDisc(this.label) ?? filmDisc(isoName);
    this.name = pretty(isoName) || pretty(this.label);
    if (gt) {
      if (gt === GT_BONUS) this.name = `${GT_NAME}, bonus`;
      else if (!(this.problem = gtProblem(gt, all))) {
        const [a, b] = gtEpisodes(gt)!;
        this.name = `${GT_NAME}, disque ${gt}`; this.episodes = this.list("gt", a, b - a + 1);
        for (const e of this.episodes) e.ms = all.find((t) => t.title === e.title)!.ms;
        return;
      }
    }
    let decoys = new Set<number>();
    if (us) {
      const titles = await this.chapters(), parts = usLayout(us, titles);
      if (typeof parts !== "string") {
        const at = titles.find((t) => t.title === parts[0]!.title)!.chapters;
        this.name = `${US_NAME}, coffret ${us.box}, disque ${us.disc}`;
        this.episodes = parts.map((part, i): Episode => ({ kind: "us", number: us.first + i, title: US_KEY + us.first + i, name: "", ms: at.slice(part.first - 1, part.last).flat().slice(part.skip).reduce((a, c) => a + c.ms, 0), minor: false, next: i + 1 < parts.length ? US_KEY + us.first + i + 1 : null, part }));
        return;
      }
      this.problem = parts;
      if (titles.some(isComplete)) decoys = new Set(titles.filter((t) => isLong(t) && !isComplete(t)).map((t) => t.title));
    }
    if (box && !(this.problem = filmProblem(box.films, all))) this.name = `${FILMS_NAME}, disque ${box.number}`;
    const known: { ms: number; key: string }[] = [], firsts = new Map<number, string[]>(), names = namesOf(await this.id());
    for (const t of sorted(names, all)) {
      const cells = await this.raw(t.title), key = cells.filter((c) => c.ms >= 1000).map((c) => c.first).join(" ");
      firsts.set(t.title, key.split(" "));
      const twin = known.some((k) => k.key === key && Math.abs(k.ms - t.ms) <= 1000);
      known.push({ ms: t.ms, key });
      const [label, detail] = names?.titles[t.title] ?? [], chapters = chapterNames(names, t.title);
      this.episodes.push({ kind: "title", number: t.title, title: t.title, name: label ?? ((box && !this.problem && box.films[t.title - 1]) || ""), ms: t.ms, minor: twin || decoys.has(t.title) || t.ms < SHOWN_MS, next: null,
        ...(detail ? { detail } : {}), ...(chapters ? { chapterNames: chapters } : {}) });
    }
    if (this.episodes.every((e) => e.minor)) for (const e of this.episodes) e.minor = false;
    // enchaînés : deux titres longs qui se suivent dans la liste, sauf si le 2e est déjà dans le 1er (« tout lire »)
    const shown = this.episodes.filter((e) => !e.minor);
    shown.forEach((e, i) => { const n = shown[i + 1]; if (n && e.ms >= CHAINED_MS && n.ms >= CHAINED_MS && !firsts.get(n.title)!.some((c) => firsts.get(e.title)!.includes(c))) e.next = n.title; });
  }

  /** Titres lisibles du DVD (= `LightDisc.allTitles`). */
  async allTitles(): Promise<Title[]> {
    const all = await Promise.all(this.titles.map(async ({ set, title }, i): Promise<Title | null> => {
      try {
        const v = await this.set(set), ptts = v.titles[title - 1] ?? [];
        const ms = [...new Set(ptts.map((p) => p.pgcn))].reduce((a, n) => a + (v.pgcs[n - 1]?.ms ?? 0), 0);
        return { title: i + 1, chapters: ptts.length, ms, sounds: v.sounds, subtitles: v.subtitles, wide: v.wide, pal: v.pal };
      } catch (e) { if (e instanceof DiscError) return null; throw e; }
    }));
    return all.filter((t) => t !== null);
  }
  /** Cellules de chaque chapitre de chaque titre lisible. */
  private async chapters(): Promise<UsTitle[]> {
    const all = await Promise.all(this.titles.map(async ({ set, title }, i): Promise<UsTitle | null> => {
      try { const v = await this.set(set); return { title: i + 1, chapters: (v.titles[title - 1] ?? []).map((_, c) => refsOf(v, title, c + 1, c + 1).map(({ pgc, cell }) => v.pgcs[pgc - 1]!.cells[cell - 1]!)) }; }
      catch (e) { if (e instanceof DiscError) return null; throw e; }
    }));
    return all.filter((t) => t !== null);
  }
  /** Cellules d'un titre, en secteurs du DVD ; vide : illisible. */
  private async raw(title: number): Promise<{ first: number; ms: number }[]> {
    const t = this.titles[title - 1]!;
    try { const v = await this.set(t.set); return refsOf(v, t.title).map(({ pgc, cell }) => ({ first: t.set * 2 ** 24 + v.pgcs[pgc - 1]!.cells[cell - 1]!.first, ms: v.pgcs[pgc - 1]!.cells[cell - 1]!.ms })); }
    catch (e) { if (e instanceof DiscError) return []; throw e; }
  }

  static async open(source: ByteSource, isoName = ""): Promise<Disc> {
    if (source.size < 17 * SECTOR) throw new DiscError("Ce fichier n'est pas un ISO de DVD (trop petit).");
    const head = await source.read(0, Math.min(HEAD * SECTOR, source.size));
    const bytes = async (sector: number, length: number) =>
      (sector * SECTOR + length <= head.length ? head.subarray(sector * SECTOR, sector * SECTOR + length) : source.read(sector * SECTOR, length));
    const pvd = 16 * SECTOR;
    if (u8(head, pvd) !== 1 || ascii(head, pvd + 1, 5) !== "CD001") throw new DiscError("Ce fichier n'est pas un ISO de DVD (pas de système de fichiers ISO 9660).");
    const label = ascii(head, pvd + 40, 32).trim();
    const root = records(await bytes(le32(head, pvd + 158), le32(head, pvd + 166)));
    const dir = root.find((e) => e.dir && e.name === "VIDEO_TS");
    if (!dir) throw new DiscError("Cet ISO n'est pas un DVD-Video (pas de dossier VIDEO_TS).");
    const files = new Map(records(await bytes(dir.sector, dir.length)).filter((e) => !e.dir).map((e) => [e.name, e]));
    const vmg = files.get("VIDEO_TS.IFO");
    if (!vmg) throw new DiscError("DVD illisible : VIDEO_TS.IFO absent.");
    const b = await bytes(vmg.sector, vmg.length);
    if (ascii(b, 0, 12) !== "DVDVIDEO-VMG") throw new DiscError("DVD illisible : VIDEO_TS.IFO sans signature.");
    const tt = be32(b, 0xc4) * SECTOR;
    const titles = Array.from({ length: be16(b, tt) }, (_, i) => ({ set: u8(b, tt + 8 + i * 12 + 6), title: u8(b, tt + 8 + i * 12 + 7) }));
    if (!titles.length) throw new DiscError("DVD illisible : aucun titre.");
    const named = volumeOf(label), volume = named !== null && titles.length >= FIRST_TITLE - 1 + episodesIn(named) ? named : null;
    const disc = new Disc(source, label, volume, files, titles);
    await disc.arrange(isoName);
    return disc;
  }

  /** Cellules de l'épisode, dans l'ordre de lecture. */
  async cells(ep: Pick<Episode, "title" | "part">): Promise<Cell[]> {
    const t = this.titles[(ep.part?.title ?? ep.title) - 1];
    if (!t) throw new DiscError(`Titre ${ep.title} absent du DVD.`);
    const nn = String(t.set).padStart(2, "0"), v = await this.set(t.set);
    return cellsOf(v, t.title, ep.part, this.files.get(`VTS_${nn}_1.VOB`)?.sector ?? this.files.get(`VTS_${nn}_0.IFO`)!.sector + v.vobs);
  }

  /** Un vrai menu : Kai et Saint Seiya n'ont que quelques secteurs vides (FEAT-088). */
  get hasMenu(): boolean { return [...this.files].reduce((a, [n, f]) => a + (/^(VIDEO_TS|VTS_\d\d_0)\.VOB$/.test(n) ? f.length : 0), 0) >= MENU_BYTES; }
  /** Où mène un titre du DVD, à partir d'un chapitre : l'épisode de la liste qui a cette cellule, et le chapitre de cet épisode. « Tout lire » partage les cellules des épisodes, et les épisodes leur générique : la plus longue suite commune fait foi.
   * Un titre hors de la liste qui n'a en commun que le générique, cellule de plusieurs épisodes, ne mène nulle part : null, un bonus (FEAT-089). */
  async targets(): Promise<(title: number, chapter: number) => { episode: Episode; chapter: number } | null> {
    const cells = async (title: number, part?: Part) => {
      const t = this.titles[title - 1]!;
      try { const v = await this.set(t.set); return refsOf(v, t.title, part?.first, part?.last).slice(part?.skip ?? 0).map((r) => ({ key: `${t.set} ${v.pgcs[r.pgc - 1]!.cells[r.cell - 1]!.first}`, chapter: r.chapter })); }
      catch (e) { if (e instanceof DiscError) return []; throw e; }
    };
    const own = await Promise.all(this.episodes.map(async (e) => ({ episode: e, cells: await cells(e.part?.title ?? e.title, e.part) }))), all = await Promise.all(this.titles.map((_, i) => cells(i + 1)));
    const shared = new Map<string, number>(); for (const o of own) for (const k of new Set(o.cells.map((c) => c.key))) shared.set(k, (shared.get(k) ?? 0) + 1);
    return (title, chapter) => {
      const at = Math.max(1, chapter), mine = own.filter(({ episode: e }) => (e.part ? e.part.title === title && at >= e.part.first && at <= e.part.last : e.title === title)), list = all[title - 1] ?? [], from = list.findIndex((c) => c.chapter === at);
      let best = mine[0] ? { episode: mine[0].episode, chapter: 1 } : null, most = 0;
      if (from >= 0) for (const o of mine.length ? mine : own) o.cells.forEach((c, i) => {
        let n = 0, proof = mine.length > 0; while (from + n < list.length && o.cells[i + n]?.key === list[from + n]!.key) proof = shared.get(list[from + n++]!.key) === 1 || proof;
        if (proof && n > most) { most = n; best = { episode: o.episode, chapter: c.chapter }; }
      });
      return best;
    };
  }

  /** Pistes son de l'épisode, sous-titres que le DVD déclare et leur [palette], format d'image, [lines] lignes. */
  async tracks(ep: Pick<Episode, "title" | "part">): Promise<{ sounds: DvdSound[]; subtitles: DvdSpu[]; palette: number[]; lines: number; aspect: number }> {
    const t = this.titles[(ep.part?.title ?? ep.title) - 1];
    if (!t) return { sounds: [], subtitles: [], palette: [], lines: 480, aspect: 4 / 3 };
    const v = await this.set(t.set), { sounds, wide, pal } = v, pgc = v.pgcs[(v.titles[t.title - 1]?.[0]?.pgcn ?? 1) - 1];
    // sous-flux du titre lui-même : Light prend ceux du 1er PGC du jeu, faux pour les épisodes de Kai
    const subtitles = v.subtitles.map((s, i) => ({ ...s, stream: pgc?.streams[i] ?? s.stream }));
    return { sounds, subtitles, palette: pgc?.palette ?? [], lines: pal ? 576 : 480, aspect: wide ? 16 / 9 : 4 / 3 };
  }

  /** Identifiant du disque dans les catalogues (= `DvdIndexer.discId`) : MD5 des dix premiers IFO, en secteurs entiers. */
  async id(): Promise<string> {
    const all = await Promise.all(Array.from({ length: 10 }, (_, n) => this.ifo(n)));
    return md5(all.filter((b) => b !== null));
  }

  private set(n: number): Promise<Vts> {
    let v = this.vts.get(n);
    if (!v) {
      v = this.ifo(n).then((b) => { if (!b) throw new DiscError(`DVD illisible : VTS_${String(n).padStart(2, "0")}_0.IFO absent.`); return parseVts(b); });
      this.vts.set(n, v); v.catch(() => this.vts.delete(n));
    }
    return v;
  }
  /** IFO du jeu [n] (0 : tout le disque), ou sa copie de secours ; gardé en mémoire. */
  private ifo(n: number): Promise<Uint8Array | null> {
    let b = this.ifos.get(n);
    if (!b) {
      const stem = n ? `VTS_${String(n).padStart(2, "0")}_0` : "VIDEO_TS", sign = n ? "DVDVIDEO-VTS" : "DVDVIDEO-VMG";
      b = (async () => {
        for (const e of [this.files.get(`${stem}.IFO`), this.files.get(`${stem}.BUP`)]) if (e?.length) {
          const x = await this.source.read(e.sector * SECTOR, Math.ceil(e.length / SECTOR) * SECTOR);
          if (ascii(x, 0, 12) === sign) return x;
        }
        return null;
      })();
      this.ifos.set(n, b); b.catch(() => this.ifos.delete(n));
    }
    return b;
  }
}

function records(d: Uint8Array): FsEntry[] {
  const out: FsEntry[] = [];
  let o = 0;
  while (o < d.length) {
    const len = u8(d, o);
    if (len === 0) { o = (Math.floor(o / SECTOR) + 1) * SECTOR; continue; }
    if (o + 33 > d.length) break;
    const n = u8(d, o + 32), name = ascii(d, o + 33, n);
    if (!(n === 1 && name.charCodeAt(0) <= 1))
      out.push({ name: name.split(";")[0]!.toUpperCase(), sector: le32(d, o + 2), length: le32(d, o + 10), dir: (u8(d, o + 25) & 2) !== 0 });
    o += len;
  }
  return out;
}

interface RawCell { mode: number; type: number; first: number; lastVobu: number; last: number; ms: number }
interface Pgc { ms: number; cells: RawCell[]; programs: number[]; map: { step: number; sectors: number[] } | null; streams: number[]; palette: number[] }
interface Vts { vobs: number; titles: { pgcn: number; pgn: number }[][]; pgcs: Pgc[]; pal: boolean; wide: boolean; vobus: number[]; sounds: DvdSound[]; subtitles: DvdSpu[] }

const bcd = (v: number) => ((v >> 4) & 15) * 10 + (v & 15);
function duration(b: Uint8Array, o: number): number {
  const f = u8(b, o + 3), fps = f >> 6 === 1 ? 25 : 30;
  return (bcd(u8(b, o)) * 3600 + bcd(u8(b, o + 1)) * 60 + bcd(u8(b, o + 2))) * 1000 + Math.floor((bcd(f & 0x3f) * 1000) / fps);
}

function parseVts(b: Uint8Array): Vts {
  if (ascii(b, 0, 12) !== "DVDVIDEO-VTS") throw new DiscError("DVD illisible : IFO sans signature.");
  const ptt = be32(b, 0xc8) * SECTOR, pgcit = be32(b, 0xcc) * SECTOR;
  if (!ptt || ptt >= b.length || !pgcit || pgcit >= b.length) throw new DiscError("DVD illisible : tables hors de l'IFO.");
  const n = be16(b, ptt);
  const off = Array.from({ length: n }, (_, i) => be32(b, ptt + 8 + i * 4));
  const titles = off.map((o, i) => {
    const end = i + 1 < n ? off[i + 1]! : be32(b, ptt + 4) + 1;
    return Array.from({ length: Math.floor((end - o) / 4) }, (_, c) => ({ pgcn: be16(b, ptt + o + c * 4), pgn: be16(b, ptt + o + c * 4 + 2) }));
  });
  const tm = be32(b, 0xd4) * SECTOR, tmCount = tm ? be16(b, tm) : 0;
  const pal = ((be16(b, 0x200) >> 12) & 3) === 1, wide = ((be16(b, 0x200) >> 10) & 3) === 3;
  const pgcs = Array.from({ length: be16(b, pgcit) }, (_, i): Pgc => {
    const p = pgcit + be32(b, pgcit + 8 + i * 8 + 4), cellsAt = p + be16(b, p + 0xe8), prog = p + be16(b, p + 0xe6);
    const cells = Array.from({ length: u8(b, p + 3) }, (_, c): RawCell => {
      const e = cellsAt + c * 24;
      return { mode: (u8(b, e) >> 6) & 3, type: (u8(b, e) >> 4) & 3, first: be32(b, e + 8), lastVobu: be32(b, e + 16), last: be32(b, e + 20), ms: duration(b, e + 4) };
    });
    const t = i < tmCount ? tm + be32(b, tm + 8 + i * 4) : 0;
    const map = t && u8(b, t) ? { step: u8(b, t), sectors: Array.from({ length: be16(b, t + 2) }, (_, k) => be32(b, t + 4 + k * 4) % 0x80000000) } : null;
    return { ms: duration(b, p + 4), cells, programs: Array.from({ length: u8(b, p + 2) }, (_, k) => u8(b, prog + k)), map,
      // sous-flux de chaque piste de sous-titres, pour une image 16:9 ou 4:3 ; palette de 16 couleurs
      streams: Array.from({ length: 32 }, (_, s) => { const v = p + 0x9c <= b.length ? be32(b, p + 0x1c + s * 4) : 0; return 0x20 + (v < 2 ** 31 ? s : (v >> (wide ? 16 : 24)) & 31); }),
      palette: Array.from({ length: 16 }, (_, c) => (p + 0xe4 <= b.length ? be32(b, p + 0xa4 + c * 4) : 0)) };
  });
  const ad = be32(b, 0xe4) * SECTOR;
  const vobus = ad && ad + 4 <= b.length ? Array.from({ length: Math.max(0, Math.floor((Math.min(be32(b, ad) + 1, b.length - ad) - 4) / 4)) }, (_, i) => be32(b, ad + 4 + i * 4)) : [];
  return { vobs: be32(b, 0xc4), titles, pgcs, pal, wide, vobus, sounds: soundsOf(b), subtitles: declaredSubtitles(b) };
}

/** Table des pistes son (= `VtsIfo.audioTracks`). */
function soundsOf(b: Uint8Array): DvdSound[] {
  return Array.from({ length: Math.min(8, be16(b, 0x202)) }, (_, i) => {
    const o = 0x204 + i * 8, kind = u8(b, o) >> 5, codec = ["AC-3", "?", "MPEG", "MPEG", "LPCM", "?", "DTS"][kind] ?? "?";
    return { stream: kind === 0 ? 0x80 + i : null, codec, lang: ((u8(b, o) >> 2) & 3) === 1 ? ascii(b, o + 2, 2).toLowerCase() : "" };
  });
}
/** Table des sous-titres de l'IFO (= `VtsIfo.spuTracks`). */
export function declaredSubtitles(b: Uint8Array): DvdSpu[] {
  const n = b.length < 0x256 ? 0 : Math.min(32, be16(b, 0x254), Math.floor((b.length - 0x256) / 6));
  return Array.from({ length: n }, (_, i) => {
    const o = 0x256 + i * 6, lang = (u8(b, o) & 3) === 1 ? ascii(b, o + 2, 2).toLowerCase() : "";
    return { stream: 0x20 + i, lang: /^[a-z]{2}$/.test(lang) ? lang : "" };
  });
}
/** Son d'origine : la piste japonaise, sinon la première. */
export const original = (all: DvdSound[]): DvdSound | null => all.find((s) => s.lang === "ja") ?? all[0] ?? null;

/** Cellules lues pour les chapitres [first] à [last] d'un titre : l'angle 1, sans doublon consécutif. */
function refsOf(v: Vts, title: number, first = 1, last = Infinity): { pgc: number; cell: number; chapter: number }[] {
  const out: { pgc: number; cell: number; chapter: number }[] = [];
  for (const [i, p] of (v.titles[title - 1] ?? []).slice(first - 1, last).entries()) {
    const pgc = v.pgcs[p.pgcn - 1], from = pgc?.programs[p.pgn - 1];
    if (!pgc || from === undefined) throw new DiscError(`DVD illisible : programme ${p.pgcn} absent.`);
    const to = p.pgn < pgc.programs.length ? pgc.programs[p.pgn]! - 1 : pgc.cells.length;
    for (let c = from; c <= to; c++) {
      const last = out.at(-1), raw = pgc.cells[c - 1]!;
      if ((last?.pgc === p.pgcn && last.cell === c) || (raw.type === 1 && raw.mode !== 1)) continue;
      out.push({ pgc: p.pgcn, cell: c, chapter: i + 1 });
    }
  }
  return out;
}
function cellsOf(v: Vts, title: number, part: Part | undefined, base: number): Cell[] {
  const out = refsOf(v, title, part?.first, part?.last).slice(part?.skip ?? 0).map(({ pgc: n, cell, chapter }): Cell => {
    const pgc = v.pgcs[n - 1]!, raw = pgc.cells[cell - 1]!;
    const start = pgc.cells.slice(0, cell - 1).filter((x) => !(x.type === 1 && x.mode !== 1)).reduce((a, x) => a + x.ms, 0);
    const times: [number, number][] = [];
    pgc.map?.sectors.forEach((s, i) => {
      const at = (i + 1) * pgc.map!.step * 1000 - start;
      if (at >= 0 && at <= raw.ms && s >= raw.first && s <= raw.last) times.push([base + s, v.pal ? at * 90 : (at * 90 * 1001) / 1000]);
    });
    return {
      first: base + raw.first, lastVobu: base + raw.lastVobu, last: base + raw.last, chapter,
      vobus: v.vobus.filter((s) => s >= raw.first && s <= raw.last).map((s) => base + s), times,
    };
  });
  if (!out.length) throw new DiscError(`DVD illisible : titre ${title} sans cellule.`);
  return out;
}
