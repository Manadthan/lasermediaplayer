/**
 * FEAT-070 — ouverture d'un ISO de DVD : ISO 9660, VIDEO_TS.IFO, VTS_nn_0.IFO, épisodes Pony Canyon. Portage du strict
 * nécessaire de `Iso9660`, `Ifo`, `VtsIfo` et `LightDisc` (light-core) ; l'égalité est vérifiée par test/media.test.ts.
 */
import { md5 } from "./md5.ts";
import { ascii, be16, be32, DiscError, le32, SECTOR, u8, type ByteSource } from "./bytes.ts";

/** Cellule à lire, en secteurs absolus de l'ISO (bornes incluses), avec de quoi sauter dedans. */
export interface Cell {
  first: number; lastVobu: number; last: number;
  /** 1er secteur absolu de chaque VOBU. */
  vobus: number[];
  /** Table de temps de l'IFO : [secteur absolu, instant depuis le début de la cellule (90 kHz, approché)]. */
  times: [number, number][];
}
export interface Episode { number: number; title: number }
/** Piste son écrite dans l'IFO ; [stream] : sous-flux AC-3 (0x80 à 0x87), null si la page ne sait pas la lire. */
export interface DvdSound { stream: number | null; codec: string; lang: string }
interface FsEntry { name: string; sector: number; length: number; dir: boolean }

const HEAD = 512;
const FIVE = [23, 24, 25];
const VOLUMES = 49, FIRST_TITLE = 3;
/** Titre « tout lire » des volumes Pony Canyon. */
export const PLAY_ALL = 1;
export const episodesIn = (v: number) => (v < 1 || v > VOLUMES ? 0 : FIVE.includes(v) ? 5 : 6);
export const firstEpisode = (v: number) => (v - 1) * 6 + 1 - FIVE.filter((x) => x < v).length;

/** N° de volume d'après l'étiquette (`DBZ_VOL_18`, `DRAGON_BALL_Z_18`), sans les disques Dragon Ball GT ni Kai. */
export function volumeOf(label: string): number | null {
  if (!/(dbz|dragon[\s_]*ball)/i.test(label) || /(dbgt|ball[\s_]*gt|(?<![a-z])kai(?![a-z]))/i.test(label)) return null;
  const m = /(?<!\d)(\d{1,2})(?!.*\d)/.exec(label.replace(/\.iso$/i, ""));
  const v = m ? Number(m[1]) : 0;
  return v >= 1 && v <= VOLUMES ? v : null;
}

/** Liste de l'accueil : volumes par numéro, puis ce que la page ne lit pas encore. */
export function shelf<F extends { name: string }>(files: F[]): { volumes: { volume: number; file: F }[]; others: F[] } {
  const volumes: { volume: number; file: F }[] = [], others: F[] = [];
  for (const file of files) { const volume = volumeOf(file.name); if (volume) volumes.push({ volume, file }); else others.push(file); }
  return { volumes: volumes.sort((a, b) => a.volume - b.volume), others };
}

export class Disc {
  readonly label: string;
  readonly volume: number;
  readonly episodes: Episode[];
  private source: ByteSource;
  private files: Map<string, FsEntry>;
  private titles: { set: number; title: number }[];
  private vts = new Map<number, Promise<Vts>>();
  private ifos = new Map<number, Promise<Uint8Array | null>>();

  private constructor(source: ByteSource, label: string, volume: number, files: Map<string, FsEntry>, titles: { set: number; title: number }[]) {
    this.source = source; this.label = label; this.volume = volume; this.files = files; this.titles = titles;
    this.episodes = Array.from({ length: episodesIn(volume) }, (_, i) => ({ number: firstEpisode(volume) + i, title: FIRST_TITLE + i }));
  }

  static async open(source: ByteSource): Promise<Disc> {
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
    const volume = volumeOf(label);
    if (volume === null || titles.length < FIRST_TITLE - 1 + episodesIn(volume))
      throw new DiscError(`Disque « ${label} » : la page ne lit pour l'instant que les volumes Dragon Ball Z.`);
    return new Disc(source, label, volume, files, titles);
  }

  /** Cellules de l'épisode, dans l'ordre de lecture. */
  async cells(ep: Episode): Promise<Cell[]> {
    const t = this.titles[ep.title - 1];
    if (!t) throw new DiscError(`Titre ${ep.title} absent du DVD.`);
    const nn = String(t.set).padStart(2, "0"), v = await this.set(t.set);
    return cellsOf(v, t.title, this.files.get(`VTS_${nn}_1.VOB`)?.sector ?? this.files.get(`VTS_${nn}_0.IFO`)!.sector + v.vobs);
  }

  /** Pistes son de l'épisode. */
  async sounds(ep: Episode): Promise<DvdSound[]> { const t = this.titles[ep.title - 1]; return t ? (await this.set(t.set)).sounds : []; }

  /** Sous-titres que le DVD déclare pour l'épisode (« FR », « Piste 2 ») : la page ne sait pas encore les montrer. */
  async subtitles(ep: Episode): Promise<string[]> { const t = this.titles[ep.title - 1]; return t ? (await this.set(t.set)).subtitles : []; }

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
interface Pgc { cells: RawCell[]; programs: number[]; map: { step: number; sectors: number[] } | null }
interface Vts { vobs: number; titles: { pgcn: number; pgn: number }[][]; pgcs: Pgc[]; pal: boolean; vobus: number[]; sounds: DvdSound[]; subtitles: string[] }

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
  const pgcs = Array.from({ length: be16(b, pgcit) }, (_, i): Pgc => {
    const p = pgcit + be32(b, pgcit + 8 + i * 8 + 4), cellsAt = p + be16(b, p + 0xe8), prog = p + be16(b, p + 0xe6);
    const cells = Array.from({ length: u8(b, p + 3) }, (_, c): RawCell => {
      const e = cellsAt + c * 24;
      return { mode: (u8(b, e) >> 6) & 3, type: (u8(b, e) >> 4) & 3, first: be32(b, e + 8), lastVobu: be32(b, e + 16), last: be32(b, e + 20), ms: duration(b, e + 4) };
    });
    const t = i < tmCount ? tm + be32(b, tm + 8 + i * 4) : 0;
    const map = t && u8(b, t) ? { step: u8(b, t), sectors: Array.from({ length: be16(b, t + 2) }, (_, k) => be32(b, t + 4 + k * 4) % 0x80000000) } : null;
    return { cells, programs: Array.from({ length: u8(b, p + 2) }, (_, k) => u8(b, prog + k)), map };
  });
  const ad = be32(b, 0xe4) * SECTOR;
  const vobus = ad && ad + 4 <= b.length ? Array.from({ length: Math.max(0, Math.floor((Math.min(be32(b, ad) + 1, b.length - ad) - 4) / 4)) }, (_, i) => be32(b, ad + 4 + i * 4)) : [];
  return { vobs: be32(b, 0xc4), titles, pgcs, pal: ((be16(b, 0x200) >> 12) & 3) === 1, vobus, sounds: soundsOf(b), subtitles: declaredSubtitles(b) };
}

/** Table des pistes son (= `VtsIfo.audioTracks`). */
function soundsOf(b: Uint8Array): DvdSound[] {
  return Array.from({ length: Math.min(8, be16(b, 0x202)) }, (_, i) => {
    const o = 0x204 + i * 8, kind = u8(b, o) >> 5, codec = ["AC-3", "?", "MPEG", "MPEG", "LPCM", "?", "DTS"][kind] ?? "?";
    return { stream: kind === 0 ? 0x80 + i : null, codec, lang: ((u8(b, o) >> 2) & 3) === 1 ? ascii(b, o + 2, 2).toLowerCase() : "" };
  });
}
/** Table des sous-titres de l'IFO (= `VtsIfo.spuTracks`). */
export function declaredSubtitles(b: Uint8Array): string[] {
  const n = b.length < 0x256 ? 0 : Math.min(32, be16(b, 0x254), Math.floor((b.length - 0x256) / 6));
  return Array.from({ length: n }, (_, i) => {
    const o = 0x256 + i * 6, lang = (u8(b, o) & 3) === 1 ? ascii(b, o + 2, 2) : "";
    return /^[A-Za-z]{2}$/.test(lang) ? lang.toUpperCase() : `Piste ${i + 1}`;
  });
}
/** Son d'origine : la piste japonaise, sinon la première (= `FilmAudio`). */
export const original = (all: DvdSound[]): DvdSound | null => all.find((s) => s.lang === "ja") ?? all[0] ?? null;

function cellsOf(v: Vts, title: number, base: number): Cell[] {
  const out: Cell[] = [];
  let previous = "";
  for (const p of v.titles[title - 1] ?? []) {
    const pgc = v.pgcs[p.pgcn - 1];
    if (!pgc) throw new DiscError(`DVD illisible : programme ${p.pgcn} absent.`);
    const from = pgc.programs[p.pgn - 1]!, to = p.pgn < pgc.programs.length ? pgc.programs[p.pgn]! - 1 : pgc.cells.length;
    for (let c = from; c <= to; c++) {
      const key = `${p.pgcn}/${c}`, raw = pgc.cells[c - 1]!;
      if (key === previous || (raw.type === 1 && raw.mode !== 1)) continue;   // angle 1 seulement
      previous = key;
      const start = pgc.cells.slice(0, c - 1).filter((x) => !(x.type === 1 && x.mode !== 1)).reduce((a, x) => a + x.ms, 0);
      const times: [number, number][] = [];
      pgc.map?.sectors.forEach((s, i) => {
        const at = (i + 1) * pgc.map!.step * 1000 - start;
        if (at >= 0 && at <= raw.ms && s >= raw.first && s <= raw.last) times.push([base + s, v.pal ? at * 90 : (at * 90 * 1001) / 1000]);
      });
      out.push({
        first: base + raw.first, lastVobu: base + raw.lastVobu, last: base + raw.last,
        vobus: v.vobus.filter((s) => s >= raw.first && s <= raw.last).map((s) => base + s), times,
      });
    }
  }
  if (!out.length) throw new DiscError(`DVD illisible : titre ${title} sans cellule.`);
  return out;
}
