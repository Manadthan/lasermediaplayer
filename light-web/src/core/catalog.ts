/**
 * FEAT-071 S4 — catalogues de Drive et de Plus fusionnés, puis FLAC d'un épisode (VF, JP TV) avec ses paliers : mêmes règles et même
 * priorité que Light (`CatalogMerger`, `DvdCatalog`, `EpisodeTracks`, `FlacTimeMap`) ; égalité vérifiée par test/catalog.test.ts.
 */
import { PLAY_ALL } from "./disc.ts";
import { flacOf, type FlacId, type IsoFile } from "./drive.ts";
import { md5 } from "./md5.ts";
import type { Steps } from "./timemap.ts";

interface Track { id: string; audio_file: string; offset_ms?: number; rate_factor?: number; segment_offsets?: { from_video_ms: number; offset_ms: number }[] }
interface Mapping { episode: number; dvd_title: number; external_audio_tracks?: Track[] }
interface Entry { disc_id?: string | null; volume_id?: string | null; volume_number?: number | null; layout?: string | null; episodes?: Mapping[] }
export interface Source { name: string; text: string; embedded?: boolean }
export interface Catalog { discs: Entry[]; loaded: number; errors: string[] }
export interface DiscKey { id: string; label: string; volume: number | null }
/** FLAC trouvé ; [catalog] : paliers réglés, sinon décalage nul ; [rate] ≠ 1 : la page ne sait pas la lire. */
export interface Voice { file: IsoFile; steps: Steps; catalog: boolean; rate: number; film?: boolean }

const PONY = "pony_canyon", layoutOf = (x?: string | null) => { const l = x?.trim().toLowerCase(); return l === PONY || l === "generic" ? l : null; };
const same = (a: string | null | undefined, b: string) => !!a && !!b.trim() && a.toLowerCase() === b.toLowerCase();

export function isCatalog(name: string) { const n = name.toLowerCase(); return n.endsWith(".catalog.json") || n === "pony_canyon_catalog.json"; }

/** Une faute de forme écarte tout le fichier, comme dans Light. */
function check(c: { schema_version?: number; layout?: string | null; discs?: Entry[] }) {
  for (const d of c.discs ?? []) for (const e of d.episodes ?? []) {
    if (!Number.isInteger(e.episode) || !Number.isInteger(e.dvd_title)) throw new Error("épisode sans numéro ou sans titre");
    for (const t of e.external_audio_tracks ?? []) {
      if ([t.id, t.audio_file, (t as { label?: unknown }).label, (t as { lang?: unknown }).lang].some((x) => typeof x !== "string")) throw new Error("piste incomplète");
      for (const s of t.segment_offsets ?? []) if (!Number.isInteger(s.from_video_ms) || !Number.isInteger(s.offset_ms)) throw new Error("palier incomplet");
    }
  }
  return c;
}

/** [sources] de la plus prioritaire à la moins prioritaire. */
export function merge(sources: Source[]): Catalog {
  const out: Catalog = { discs: [], loaded: 0, errors: [] }, ids = new Set<string>(), labels = new Set<string>();
  sources.forEach((s, i) => {
    try {
      const c = check(JSON.parse(s.text));
      if ((c.schema_version ?? 1) !== 1) throw new Error(`version ${c.schema_version} non prise en charge`);
      out.loaded++;
      const usual = layoutOf(c.layout) ?? (s.embedded || s.name.toLowerCase() === "pony_canyon_catalog.json" ? PONY : "generic");
      for (const d of c.discs ?? []) {
        const id = d.disc_id?.trim().toLowerCase(), label = d.volume_id?.trim().toLowerCase();
        if ((id && ids.has(id)) || (label && labels.has(label))) continue;
        if (id) ids.add(id);
        if (label) labels.add(label);
        out.discs.push({ ...d, layout: layoutOf(d.layout) ?? usual });
      }
    } catch (e) { out.errors.push(`catalogue ${i + 1} ignoré : ${e instanceof SyntaxError ? "JSON invalide" : (e as Error).message}`); }
  });
  return out;
}

const discOf = (c: Catalog, key: DiscKey) => c.discs.find((x) => same(x.disc_id, key.id)) ?? c.discs.find((x) => same(x.volume_id, key.label));
function mapping(c: Catalog, key: DiscKey, episode: number): Mapping | null {
  const d = discOf(c, key) ??
    c.discs.find((x) => key.volume !== null && x.volume_number === key.volume && x.layout === PONY);
  const all = (d?.episodes ?? []).filter((e) => e.episode === episode);
  return all.find((e) => e.dvd_title !== PLAY_ALL) ?? all[0] ?? null;
}

/** Paliers de la piste ; à instant égal, le premier écrit compte, comme dans Light. */
function stepsOf(t: Track): Steps {
  const known = new Map<number, number>();
  for (const s of t.segment_offsets ?? []) if (!known.has(s.from_video_ms)) known.set(s.from_video_ms, s.offset_ms);
  const all = [...known].sort((a, b) => a[0] - b[0]);
  return [[0, all.filter(([from]) => from <= 0).at(-1)?.[1] ?? t.offset_ms ?? 0], ...all.filter(([from]) => from > 0)];
}

function fileOf(t: Track, flacs: IsoFile[]) {
  // le catalogue de Plus, public, est embarqué avec l'empreinte des noms de fichiers (offsets.mjs)
  const want = t.audio_file.split("/").at(-1)!.toLowerCase();
  return flacs.find((f) => (want.startsWith("md5:") ? `md5:${md5([new TextEncoder().encode(f.name.toLowerCase())])}` : f.name.toLowerCase()) === want);
}

/** FEAT-075 — piste [id] d'un film : seulement celle que le catalogue du disque donne pour ce titre (= `FilmTracks.forTitle`). [missing] : son FLAC manque. */
export function filmOf(c: Catalog, key: DiscKey, title: number, flacs: IsoFile[], id: FlacId, missing: () => void = () => {}): Voice | null {
  const d = discOf(c, key), all = d && d.layout !== PONY ? d.episodes?.find((e) => e.dvd_title === title)?.external_audio_tracks ?? [] : [];
  for (const t of all) {
    if (t.id !== id) continue;
    const file = fileOf(t, flacs);
    if (file) return { file, steps: stepsOf(t), catalog: true, rate: t.rate_factor ?? 1, film: true };
    missing();
  }
  return null;
}

/** FEAT-077 — épisode de la Dragon Box US : autre montage, donc seulement une piste calée par le catalogue de ce disque (= `catalogOnly`). */
export function usVoice(c: Catalog, key: DiscKey, episode: number, flacs: IsoFile[], id: FlacId): Voice | null {
  const only = { ...c, discs: c.discs.filter((d) => same(d.disc_id, key.id)) }, v = only.discs.length ? voiceOf(only, { ...key, label: "", volume: null }, episode, flacs, id) : null;
  return v?.catalog ? v : null;
}

/** Piste [id] de l'épisode : celle du catalogue si son fichier est sur Drive, sinon un FLAC reconnu à son nom. */
export function voiceOf(c: Catalog, key: DiscKey, episode: number, flacs: IsoFile[], id: FlacId = "fr_vf", gt = false): Voice | null {
  const byName = flacs.find((f) => { const x = flacOf(f.name); return x?.episode === episode && x.id === id && x.gt === gt; }) ?? null;
  for (const t of mapping(c, key, episode)?.external_audio_tracks ?? []) {
    if (t.id !== id) continue;
    const file = fileOf(t, flacs);
    if (file) return { file, steps: stepsOf(t), catalog: true, rate: t.rate_factor ?? 1 };
  }
  return byName && { file: byName, steps: [[0, 0]], catalog: false, rate: 1 };
}
