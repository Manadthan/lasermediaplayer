/** FEAT-082 — rangement choisi à la main, sous les mêmes clés que Light : = `SeriesStore` et `BoxStore` de light-core. */
export type Kept = Record<string, string>;
export const NAMINGS = { AUTO: "Automatique", DISC: "Disque 1, 2, 3", VOLUME: "Volume 1, 2, 3", FILE: "Nom du fichier" } as const;
export type Naming = keyof typeof NAMINGS;
export type BoxKind = "box_disc|" | "box_cd|";
interface SeriesLike { key: string; name: string; discs: { file: { id: string }; auto: string | null; volume: number | null }[] }
const NAME = "series_name|", DISC = "series_disc|", NAMING = "series_naming|";

export class Choices {
  readonly kept: Kept; private keyOf: (name: string) => string;
  constructor(kept: Kept, keyOf: (name: string) => string) { this.kept = kept; this.keyOf = keyOf; }
  private get(key: string): string | null { return Object.hasOwn(this.kept, key) ? this.kept[key]! : null; }
  nameOf(auto: string) { return this.get(NAME + auto)?.trim() ? this.get(NAME + auto) : null; }
  seriesOf(id: string) { return this.get(DISC + id)?.trim() ? this.get(DISC + id) : null; }
  namingOf(key: string): Naming { const n = this.get(NAMING + key); return n !== null && Object.hasOwn(NAMINGS, n) ? (n as Naming) : "AUTO"; }
  /** Range un disque dans la série [name] ; null : rangement automatique. */
  move(id: string, name: string | null) { const n = name?.trim(); if (n) this.kept[DISC + id] = n; else delete this.kept[DISC + id]; }
  private named(key: string) { return Object.keys(this.kept).filter((k) => (k.startsWith(NAME) || k.startsWith(DISC)) && this.keyOf(this.kept[k]!) === key); }
  /** Renomme la série et rend sa nouvelle clé ; un nom déjà pris réunit les deux. */
  rename(s: SeriesLike, name: string, naming: Naming): string {
    const n = name.trim() || s.name, key = this.keyOf(n);
    if (n !== s.name) {
      for (const k of this.named(s.key)) this.kept[k] = n;
      for (const d of s.discs) {
        // le nom suit le groupe automatique, sauf s'il a déjà été envoyé ailleurs ; un volume DBZ est reconnu par son disque
        if (d.auto !== null) { const now = this.keyOf(this.nameOf(d.auto) ?? d.auto); if (now === s.key || now === key) this.kept[NAME + d.auto] = n; }
        if (d.volume === null) this.kept[DISC + d.file.id] = n;
      }
    }
    delete this.kept[NAMING + s.key];
    if (naming === "AUTO") delete this.kept[NAMING + key]; else this.kept[NAMING + key] = naming;
    return key;
  }
  reset(s: SeriesLike) { for (const k of this.named(s.key)) delete this.kept[k]; for (const d of s.discs) delete this.kept[DISC + d.file.id]; delete this.kept[NAMING + s.key]; }

  /** Place choisie : « apart » (jamais en coffret), un numéro dans un coffret, ou null (automatique). */
  box(kind: BoxKind, id: string): "apart" | { key: string; number: number } | null {
    const s = this.get(kind + id); if (s === null) return null;
    if (s === "-") return "apart";
    const m = /^([+-]?\d+)(?:;([\s\S]+))$/.exec(s); return m ? { key: m[2]!, number: Number(m[1]) } : null;
  }
  separate(kind: BoxKind, ids: string[]) { for (const id of ids) this.kept[kind + id] = "-"; }
  clear(kind: BoxKind, ids: string[]) { for (const id of ids) delete this.kept[kind + id]; }
  join(kind: BoxKind, id: string, key: string, number: number) { this.kept[kind + id] = `${number};${key}`; }
  /** Nouveau coffret de deux disques seuls. */
  pair(kind: BoxKind, id: string, number: number, other: string, otherNumber: number) { this.join(kind, other, `m:${other}`, otherNumber); this.join(kind, id, `m:${other}`, number); }
}
/** Numéro proposé : [known] s'il est libre, sinon le suivant. */
export const suggest = (known: number | null, taken: number[]) => (known !== null && !taken.includes(known) ? known : Math.max(0, ...taken) + 1);

/** Coffret et numéro de chaque élément : le choix de l'utilisateur d'abord, jamais deux fois le même numéro, jamais un coffret d'un seul disque. */
export function seats<T>(items: T[], choice: (x: T) => ReturnType<Choices["box"]>, auto: (x: T) => { key: string; number: number } | null, valid: (all: T[]) => boolean): Map<T, { key: string; number: number }> {
  const sets = new Map<string, { x: T; number: number; manual: boolean }[]>(), out = new Map<T, { key: string; number: number }>();
  for (const x of items) { const c = choice(x), at = c === "apart" ? null : c ?? auto(x); if (at) sets.set(at.key, [...(sets.get(at.key) ?? []), { x, number: at.number, manual: c !== null }]); }
  for (const [key, all] of sets) {
    const single = (l: typeof all) => l.filter((a) => l.filter((b) => b.number === a.number).length === 1), hand = single(all.filter((a) => a.manual)), alone = single(all.filter((a) => !a.manual)).filter((a) => !hand.some((h) => h.number === a.number));
    const members = [...hand, ...(alone.length && valid(alone.map((a) => a.x)) ? alone : [])];
    if (members.length > 1) for (const m of members) out.set(m.x, { key, number: m.number });
  }
  return out;
}
