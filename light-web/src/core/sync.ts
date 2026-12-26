/** FEAT-085 — avancement partagé : fichier `lmpplus-progress.json` de Light et de Plus, mêmes règles (`ProgressMerge`, `LightProgressRules`). */

export const FILE = "lmpplus-progress.json";
const VERSION = 1, DVD = "DVD_VIDEO|", MIN_MS = 10_000;
export interface Resume { title: number; timeMs: number; lengthMs: number; mode: string; options: string[] }
interface Bookmark { episode: number; dvdTitle: number; timeMs: number }
interface Stamped<T> { value: T | null; at: number; device: string }
interface Mark { watched: boolean; at: number; device: string }
interface DiscDoc { resume: Record<string, Stamped<Resume>>; bookmark: Stamped<Bookmark> | null; watched: Record<string, Mark> }
export interface Doc { version: 1; devices: Record<string, string>; discs: Record<string, DiscDoc> }
/** Ce que la page garde d'un disque (= `DiscPoints`) ; la clé des disques est leur identifiant, sans préfixe. */
export interface Local { points: Record<string, { ms: number; track: string }>; seen: number[] }

export const EMPTY: Doc = { version: VERSION, devices: {}, discs: {} };
const synced = (key: string) => /^DVD_VIDEO\|[0-9a-f]+$/i.test(key);
const episodeOf = (slot: string) => { const m = /^ep(\d+)$/.exec(slot); return m ? Number(m[1]) : null; };
/** Objet aux clés triées ; [f] rend undefined pour laisser de côté. */
const build = <T>(keys: Iterable<string>, f: (key: string) => T | undefined): Record<string, T> =>
  Object.fromEntries([...new Set(keys)].sort().flatMap((k) => { const v = f(k); return v === undefined ? [] : [[k, v]]; }));
const each = (a: object, b: object) => [...Object.keys(a), ...Object.keys(b)];

// ---------------------------------------------------------------- Lecture

export class BadFile extends Error {}
function need(ok: boolean): asserts ok { if (!ok) throw new BadFile("fichier d'avancement illisible"); }
const isMap = (x: unknown): x is Record<string, unknown> => typeof x === "object" && x !== null && !Array.isArray(x);
const whole = (x: unknown): x is number => Number.isSafeInteger(x);
function stamped<T>(x: unknown, value: (v: Record<string, unknown>) => T): Stamped<T> {
  need(isMap(x) && whole(x.at) && typeof x.device === "string");
  need(x.value === undefined || x.value === null || isMap(x.value));
  return { value: x.value ? value(x.value) : null, at: x.at, device: x.device };
}
const resumeIn = (v: Record<string, unknown>): Resume => {
  const options = v.options ?? []; need(whole(v.title) && whole(v.timeMs) && whole(v.lengthMs) && typeof v.mode === "string" && Array.isArray(options) && options.every((o) => typeof o === "string"));
  return { title: v.title, timeMs: v.timeMs, lengthMs: v.lengthMs, mode: v.mode, options: options as string[] };
};
const bookmarkIn = (v: Record<string, unknown>): Bookmark => { need(whole(v.episode) && whole(v.dvdTitle) && whole(v.timeMs)); return { episode: v.episode, dvdTitle: v.dvdTitle, timeMs: v.timeMs }; };
const mapIn = <T>(x: unknown, f: (v: unknown) => T): Record<string, T> => { if (x === undefined) return {}; need(isMap(x)); return build(Object.keys(x), (k) => f(x[k])); };

/** Fichier lu, vérifié champ par champ ; [BadFile] s'il est abîmé ou d'une version inconnue : il ne sera pas réécrit. */
export function decode(text: string): Doc {
  let root: unknown; try { root = JSON.parse(text); } catch { throw new BadFile("fichier d'avancement illisible"); }
  need(isMap(root)); if (root.version !== VERSION) throw new BadFile(whole(root.version) ? `fichier d'avancement écrit par une version plus récente (${root.version})` : "fichier d'avancement illisible");
  return {
    version: VERSION, devices: mapIn(root.devices, (v) => { need(typeof v === "string"); return v; }),
    discs: mapIn(root.discs, (d) => { need(isMap(d)); return {
      resume: mapIn(d.resume, (v) => stamped(v, resumeIn)), bookmark: d.bookmark ? stamped(d.bookmark, bookmarkIn) : null,
      watched: mapIn(d.watched, (v) => { need(isMap(v) && typeof v.watched === "boolean" && whole(v.at) && typeof v.device === "string"); return { watched: v.watched, at: v.at, device: v.device }; }),
    }; }),
  };
}
/** Même progression ; les noms d'appareils comptent aussi, pour qu'un nouveau s'inscrive. */
export const same = (a: Doc, b: Doc) => { const text = (d: Doc) => JSON.stringify([build(Object.keys(d.devices), (k) => d.devices[k]), build(Object.keys(d.discs), (k) => { const x = d.discs[k]!; return [build(Object.keys(x.resume), (s) => x.resume[s]), x.bookmark, build(Object.keys(x.watched), (e) => x.watched[e])]; })]); return text(a) === text(b); };

// ---------------------------------------------------------------- Fusion (= `ProgressMerge`)

/** Comme l'écrit Kotlin : ne départage que deux valeurs de même date et de même appareil. */
const shown = (v: Resume | Bookmark | null) => (v === null ? "null" : "mode" in v ? `ResumeData(title=${v.title}, timeMs=${v.timeMs}, lengthMs=${v.lengthMs}, mode=${v.mode}, options=[${v.options.join(", ")}])` : `BookmarkData(episode=${v.episode}, dvdTitle=${v.dvdTitle}, timeMs=${v.timeMs})`);
function newer<T extends { at: number; device: string }>(x: T | null | undefined, y: T | null | undefined, tie: (x: T, y: T) => boolean): T | null {
  if (!x || !y) return x ?? y ?? null;
  return (x.at !== y.at ? x.at > y.at : x.device !== y.device ? x.device > y.device : tie(x, y)) ? x : y;
}
const byText = (x: Stamped<Resume | Bookmark>, y: Stamped<Resume | Bookmark>) => shown(x.value) >= shown(y.value);
const NONE: DiscDoc = { resume: {}, bookmark: null, watched: {} };
export function merge(a: Doc, b: Doc): Doc {
  return { version: VERSION, devices: build(each(a.devices, b.devices), (k) => a.devices[k] ?? b.devices[k]!), discs: build(each(a.discs, b.discs).filter(synced), (k) => {
    const x = a.discs[k] ?? NONE, y = b.discs[k] ?? NONE;
    return { resume: build(each(x.resume, y.resume), (s) => newer(x.resume[s], y.resume[s], byText)!), bookmark: newer(x.bookmark, y.bookmark, byText), watched: build(each(x.watched, y.watched), (e) => newer(x.watched[e], y.watched[e], (m) => m.watched)!) };
  }) };
}

// ---------------------------------------------------------------- La page dans le fichier (= `LightProgressRules`)

/** [local] daté : l'inchangé depuis [base] garde sa date, le reste prend [now] ; les points de Plus sont rendus tels quels. */
export function stamp(base: Doc, local: Record<string, Local>, now: number, device: string, name: string): Doc {
  const mine = Object.fromEntries(Object.entries(local).map(([id, l]) => [DVD + id, l]));
  return { version: VERSION, devices: build([...Object.keys(base.devices), device], (k) => (k === device ? name : base.devices[k]!)), discs: build(each(base.discs, mine).filter(synced), (k) => {
    const old = base.discs[k] ?? NONE, cur = mine[k] ?? { points: {}, seen: [] };
    const resume = build([...Object.keys(old.resume), ...Object.keys(cur.points).map((e) => `ep${e}`)], (slot): Stamped<Resume> => {
      const was = old.resume[slot], ep = episodeOf(slot), want = ep === null ? undefined : cur.points[ep];
      if (was && (ep === null || (want ? was.value?.timeMs === want.ms && was.value.mode === want.track : was.value === null))) return was;
      return { value: want ? { title: ep!, timeMs: want.ms, lengthMs: 0, mode: want.track, options: [] } : null, at: now, device };
    });
    const watched = build([...Object.keys(old.watched), ...cur.seen.map(String)], (e): Mark => { const seen = cur.seen.includes(Number(e)), was = old.watched[e]; return was?.watched === seen ? was : { watched: seen, at: now, device }; });
    return { resume, bookmark: bookmark(resume, old.bookmark, now, device), watched };
  }) };
}
/** Marque-page, seul lu par Plus : la reprise la plus récente. */
function bookmark(resume: DiscDoc["resume"], was: Stamped<Bookmark> | null, now: number, device: string): Stamped<Bookmark> | null {
  let last: { at: number; ep: number; ms: number } | null = null;
  for (const [slot, s] of Object.entries(resume)) { const ep = episodeOf(slot); if (ep !== null && s.value && (!last || s.at > last.at || (s.at === last.at && ep > last.ep))) last = { at: s.at, ep, ms: s.value.timeMs }; }
  const value = last && { episode: last.ep, dvdTitle: 0, timeMs: last.ms };
  if (!was) return value && { value, at: now, device };
  const at = was.value && resume[`ep${was.value.episode}`], cleared = at ? at.value === null && at.at > was.at : false;
  return cleared || (last && last.at > was.at && (was.value?.episode !== last.ep || was.value.timeMs !== last.ms)) ? { value, at: now, device } : was;
}
/** Fusion complétée : marque-page de Plus plus récent → reprise ; « Vu » plus récent d'un autre appareil → plus de reprise. */
export function settle(doc: Doc): Doc {
  return { ...doc, discs: build(Object.keys(doc.discs), (k) => {
    const d = doc.discs[k]!, resume = { ...d.resume }, seen = (ep: number) => { const m = d.watched[ep]; return m?.watched ? m : null; }, b = d.bookmark;
    if (b?.value && b.value.dvdTitle !== 0) {
      const { episode, timeMs } = b.value, slot = `ep${episode}`, was = resume[slot];
      if (b.at > (was?.at ?? -Infinity) && b.at > (seen(episode)?.at ?? -Infinity)) resume[slot] = { value: { title: episode, timeMs, lengthMs: 0, mode: was?.value?.mode ?? "", options: [] }, at: b.at, device: "" };
    }
    for (const [slot, s] of Object.entries(resume)) { const ep = episodeOf(slot), m = ep === null ? null : seen(ep); if (s.value && m && m.at > s.at && m.device !== s.device) resume[slot] = { value: null, at: m.at, device: m.device }; }
    return { ...d, resume: build(Object.keys(resume), (s) => resume[s]) };
  }) };
}
/** Ce que la page garde de [doc]. */
export const localOf = (doc: Doc): Record<string, Local> => Object.fromEntries(Object.entries(doc.discs).filter(([k]) => synced(k)).map(([k, d]) => [k.slice(DVD.length), {
  points: Object.fromEntries(Object.entries(d.resume).flatMap(([s, r]) => { const ep = episodeOf(s); return ep !== null && r.value && r.value.timeMs >= MIN_MS ? [[ep, { ms: r.value.timeMs, track: r.value.mode }]] : []; })),
  seen: Object.entries(d.watched).filter(([e, m]) => m.watched && /^\d+$/.test(e)).map(([e]) => Number(e)).sort((a, b) => a - b),
}]));

// ---------------------------------------------------------------- Une synchronisation

export interface Cloud { find(): Promise<{ id: string; text: string }[]>; /** [id] null : à créer. */ write(id: string | null, text: string): Promise<void> }
export interface Device { id: string; name: string; now(): number; base(): Doc; /** Avancement local, relu au dernier moment ; null : une lecture a commencé, ne rien changer. */ local(): Record<string, Local> | null; apply(doc: Doc): void }
/** Rend faux si une lecture a commencé entre-temps. Une écriture ratée est levée après avoir gardé ce qui est reçu : elle sera refaite. */
export async function sync(cloud: Cloud, me: Device): Promise<"sent" | "same" | "later"> {
  const files = (await cloud.find()).map((f) => ({ ...f, doc: decode(f.text) })), local = me.local();
  if (!local) return "later";
  const doc = settle(files.reduce((d, f) => merge(d, f.doc), stamp(me.base(), local, me.now(), me.id, me.name)));
  me.apply(doc);
  const old = files.filter((f) => !same(f.doc, doc)), text = JSON.stringify(doc);
  if (!files.length) await cloud.write(null, text);
  for (const f of old) await cloud.write(f.id, text);
  return old.length || !files.length ? "sent" : "same";
}
