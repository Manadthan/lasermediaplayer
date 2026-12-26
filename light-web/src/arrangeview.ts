/** FEAT-082 — nommer et ranger à la main : séries, disques, coffrets de DVD et de CD. */
import { NAMINGS, suggest, type BoxKind, type Choices, type Kept, type Naming } from "./core/choices.ts";
import { arrange, entries, OTHER, type Entry, type Series, type ShelfDisc } from "./core/library.ts";
import { albumOf, shelf, type Cd, type CdEntry } from "./core/cd.ts";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
/** Avec quoi regrouper : un coffret ([key]) ou un disque seul ; [numbers] : déjà pris, ou connus. */
interface Target { label: string; key: string | null; ids: string[]; numbers: number[] }
export interface Host {
  element(tag: string, name: string, text?: string, ...inside: Node[]): HTMLElement;
  /** Copie des choix à modifier ; les garder ; la page montrée ou quittée ([series] : où revenir). */
  choices(kept?: Kept): Choices; save(c: Choices, what: string): void; shown(open: boolean, series?: string | null): void;
  /** L'accueil avec d'autres choix. */
  preview(kept: Kept): Series[];
}

export class ArrangeView {
  opened = false; private host: Host;
  constructor(host: Host) { this.host = host; }

  private page(title: string, ...inside: Node[]) {
    this.opened = true; $("arrange").replaceChildren(this.host.element("h2", "", title), ...inside, this.button("Annuler", () => this.close())); this.host.shown(true); scrollTo(0, 0);
  }
  close(series?: string | null) { this.opened = false; $("arrange").replaceChildren(); this.host.shown(false, series); }
  private button(text: string, act: () => void, main = false) { const b = this.host.element("button", main ? "primary" : "", text); b.onclick = act; return b; }
  private title(text: string) { return this.host.element("h3", "", text); }
  private field(label: string, value: string, number = false) {
    const i = document.createElement("input"); i.type = "text"; i.value = value; i.autocomplete = "off"; i.setAttribute("aria-label", label); if (number) i.inputMode = "numeric"; return i;
  }
  private keep(what: string, change: (c: Choices) => string | null | void) { const c = this.host.choices(), to = change(c); this.host.save(c, what); this.close(to ?? undefined); }

  series(s: Series) {
    let naming: Naming = s.naming; const name = this.field("Nom de la série", s.name), options = this.host.element("div", "options");
    const paint = () => options.replaceChildren(...(Object.keys(NAMINGS) as Naming[]).map((n) => {
      const c = this.host.choices({ ...this.host.choices().kept }), key = c.rename(s, s.name, n), labels = this.host.preview(c.kept).find((x) => x.key === key)?.discs.map((d) => d.label) ?? [];
      const b = this.button(`${NAMINGS[n]} : ${labels.slice(0, 3).join(" · ")}${labels.length > 3 ? "…" : ""}`, () => { naming = n; paint(); }); b.classList.toggle("on", n === naming); b.ariaPressed = String(n === naming); return b;
    }));
    paint();
    this.page("Renommer ou ranger", this.title("Nom de la série"), name, this.title("Nom des disques"), options,
      this.button("Enregistrer", () => this.keep("série renommée", (c) => c.rename(s, name.value, naming)), true),
      this.button("Revenir au rangement automatique", () => this.keep("rangement automatique rétabli", (c) => { c.reset(s); c.clear("box_disc|", s.discs.map((d) => d.file.id)); return null; })));
  }

  disc(all: Series[], s: Series, d: ShelfDisc) {
    const id = d.file.id, move = (to: string | null) => this.keep(to === null ? "disque remis au rangement automatique" : "disque déplacé", (c) => c.move(id, to)), fresh = this.field("Nom de la nouvelle série", "");
    const target = (e: Entry): Target[] => (e.discs.some((x) => x.file.id === id) ? [] : [e.box ? { label: `${e.box.name} (${e.discs.length} disques)`, key: e.box.key, ids: e.discs.map((x) => x.file.id), numbers: e.discs.map((x) => x.box!.number) }
      : { label: e.discs[0]!.label, key: null, ids: [e.discs[0]!.file.id], numbers: [e.discs[0]!.slot.number].filter((n) => n !== null) }]);
    const like = s.discs.filter((x) => x.slot.group === d.slot.group && x.slot.part === d.slot.part).map((x) => x.file.id), others = all.filter((x) => x.key !== s.key && x.name !== OTHER);
    this.page(`Ranger « ${d.label} »`, this.host.element("p", "", `Série actuelle : ${s.name}`), ...this.grouping("box_disc|", id, d.label, d.box?.number ?? d.slot.number, d.box !== null, entries(s).flatMap(target), like),
      ...(others.length ? [this.title("Déplacer vers une autre série"), ...others.map((x) => this.button(x.name, () => move(x.name)))] : []),
      this.title("Nouvelle série"), fresh, this.button("Créer et déplacer", () => { if (fresh.value.trim()) move(fresh.value); else fresh.focus(); }, true),
      ...(s.name !== OTHER ? [this.button(`Mettre dans « ${OTHER} »`, () => move(OTHER))] : []), ...(this.host.choices().seriesOf(id) !== null ? [this.button("Rangement automatique", () => move(null))] : []));
  }

  /** Coffret entier : le séparer. */
  box(kind: BoxKind, name: string, ids: string[]) {
    this.page(`Coffret « ${name} »`, this.host.element("p", "", `${ids.length} disques affichés en une seule case. Pour les réunir plus tard : « Ranger » sur la page d'un des disques.`),
      this.button("Séparer les disques", () => this.keep("coffret séparé", (c) => c.separate(kind, ids)), true));
  }
  cd(all: Cd[], cd: Cd) {
    const target = (e: CdEntry): Target[] => (e.discs ? [{ label: `${e.title} (${e.discs.length} disques)`, key: e.key, ids: e.discs.map((x) => x.cd.id), numbers: e.discs.map((x) => x.number) }]
      : e.cd.id === cd.id ? [] : [{ label: [e.artist, e.title].filter(Boolean).join(" - "), key: null, ids: [e.cd.id], numbers: e.cd.number === null ? [] : [e.cd.number] }]);
    const like = all.filter((x) => x.artist === cd.artist && albumOf(x.title) === albumOf(cd.title)).map((x) => x.id), groups = this.grouping("box_cd|", cd.id, cd.title, cd.number, false, shelf(all, this.host.choices().kept).flatMap(target), like);
    this.page(`Ranger « ${cd.title} »`, ...(groups.length ? groups : [this.host.element("p", "", "Aucun autre CD avec lequel le regrouper.")]));
  }

  private grouping(kind: BoxKind, id: string, name: string, known: number | null, inside: boolean, targets: Target[], like: string[]): Node[] {
    const now = this.host.choices(), chosen = like.some((x) => now.box(kind, x) !== null), out: Node[] = [];
    if (inside) out.push(this.button("Sortir du coffret", () => this.keep("disque sorti du coffret", (c) => c.separate(kind, [id]))));
    if (chosen) out.push(this.button("Regroupement automatique", () => this.keep("regroupement automatique rétabli", (c) => c.clear(kind, [...like, id]))));
    out.push(...targets.map((t) => this.button(`Regrouper avec « ${t.label} »`, () => this.numbers(kind, id, name, known, t))));
    return out.length ? [this.title("Coffret"), ...out] : [];
  }
  private numbers(kind: BoxKind, id: string, name: string, known: number | null, t: Target) {
    const first = t.key === null ? t.numbers[0] ?? (known === 1 ? 2 : 1) : null, other = first === null ? null : this.field(`Numéro de ${t.label}`, String(first), true), mine = this.field(`Numéro de ${name}`, String(suggest(known, first === null ? t.numbers : [first])), true);
    const problem = this.host.element("p", "problem"), read = (i: HTMLInputElement) => { const v = i.value.trim(), n = /^\d+$/.test(v) ? Number(v) : 0; return n >= 1 && n <= 99 ? n : null; }; problem.setAttribute("role", "status");
    this.page(`Regrouper avec « ${t.label} »`, ...(other ? [this.title(`Numéro de « ${t.label} »`), other] : []), this.title(`Numéro de « ${name} »`), mine, problem, this.button("Regrouper", () => {
      const n = read(mine), o = other && read(other), taken = other ? [o] : t.numbers;
      if (n === null || (other && o === null)) { problem.textContent = "Un numéro de 1 à 99 est nécessaire."; return; }
      if (taken.includes(n)) { problem.textContent = `Le numéro ${n} est déjà pris dans ce coffret.`; return; }
      this.keep("disque regroupé", (c) => { if (t.key === null) c.pair(kind, id, n, t.ids[0]!, o!); else c.join(kind, id, t.key, n); });
    }, true));
  }
}
