/** FEAT-086 — ce que l'accueil montre des épisodes gardés sur l'appareil, et leurs commandes. */
import { keyOf, type PackInfo } from "./core/packs.ts";
import type { IsoFile } from "./core/drive.ts";
import type { Playable, ToWorker } from "./protocol.ts";

export interface Host {
  element(tag: string, name: string, text?: string, ...inside: Node[]): HTMLElement; send(m: ToWorker): void; log(line: string): void; notice(text: string | null): void;
  label(e: Playable): string; connected(): boolean;
  /** Un épisode de plus ou de moins, un état changé : les listes sont à refaire. */ changed(): void; /** Nouvel essai après une coupure. */ retry(): void;
}
const go = (n: number) => `${(n / 1e9).toFixed(1).replace(".", ",")} Go`, percent = (p: PackInfo) => `${Math.floor((100 * p.got) / p.total)} %`;

export class OfflineView {
  private host: Host; private packs: PackInfo[] = []; private free: number | null = null; private shape = "[]"; private unfolded = false;
  /** Drive ne répond plus, alors que l'appareil se croit en ligne. */
  lost = false;
  constructor(host: Host) { this.host = host; }

  /** Pas de Drive : seuls les épisodes gardés se lisent. */
  get away() { return this.any && (!this.host.connected() || !navigator.onLine || this.lost); }
  private get any() { return this.packs.some((p) => p.state === "done"); }
  get active() { return this.packs.some((p) => p.state === "active"); }
  /** ISO qui ont un épisode entier ici. */
  files(): IsoFile[] { return [...new Map(this.packs.filter((p) => p.state === "done").map((p) => [p.file.id, p.file])).values()]; }
  has(id: string) { return this.packs.some((p) => p.state === "done" && p.file.id === id); }
  private find(f: IsoFile, e: Playable) { return this.packs.find((p) => p.key === keyOf(f, e) && p.file.size === f.size); }
  /** Lisible sans rien demander à Drive, toutes ses pistes comprises. */
  held(f: IsoFile | null, e: Playable) { const p = f && this.find(f, e); return p?.state === "done" && Object.values(e.flacs).every((x) => Object.values(p.episode.flacs).some((y) => y.file.id === x.file.id)); }

  receive(packs: PackInfo[], free: number | null) {
    this.packs = packs; this.free = free; const shape = JSON.stringify(packs.map((p) => [p.key, p.state, p.error]));
    this.show(); if (shape !== this.shape) { this.shape = shape; this.host.changed(); }
  }
  /** Ce que la ligne d'un épisode en dit, et ce que son menu propose. */
  row(f: IsoFile, e: Playable, disc: PackInfo["disc"]): { state: string | null; acts: [string, () => void][] } {
    const p = this.find(f, e);
    if (!p) return { state: null, acts: this.away ? [] : [["Télécharger", () => this.keep(f, e, disc)]] };
    return { state: p.state === "done" ? "Hors ligne" : p.state === "partial" ? `Téléchargé à ${percent(p)}` : "Téléchargement", acts: this.acts(p).map(([t, act]) => [t === "Arrêter" ? "Arrêter le téléchargement" : t === "Reprendre" ? "Reprendre le téléchargement" : t === "Supprimer" ? "Supprimer de l'appareil" : t, act]) };
  }
  private keep(file: IsoFile, episode: Playable, disc: PackInfo["disc"]) {
    this.host.notice("Préparation du téléchargement… Garde la page ouverte jusqu'à la fin."); scrollTo(0, 0);
    navigator.storage?.persist?.().then((ok) => this.host.log(`mémoire durable : ${ok ? "accordée" : "non garantie"}`), () => {});
    this.host.send({ type: "keep", file, disc, episode });
  }
  private acts(p: PackInfo): [string, () => void][] {
    const act = (a: "resume" | "stop" | "remove") => () => { this.host.notice(null); this.host.send({ type: "pack", act: a, key: p.key }); };
    return [...(p.state === "active" || p.state === "waiting" ? [["Arrêter", act("stop")]] : p.state === "partial" ? [["Reprendre", act("resume")]] : []) as [string, () => void][], ["Supprimer", act("remove")]];
  }

  show() {
    const { element } = this.host, box = document.getElementById("offline")!; box.hidden = !this.packs.length; if (box.hidden) { box.replaceChildren(); return; }
    const name = (p: PackInfo) => `${this.host.label(p.episode)} · ${p.disc.name}`, button = (text: string, on: () => void, about = "") => { const b = element("button", "", text); b.onclick = on; if (about) b.setAttribute("aria-label", `${text} : ${about}`); return b; };
    const state = (p: PackInfo) => (p.state === "done" ? go(p.total) : `${percent(p)} · ${go(p.got)} sur ${go(p.total)}${p.state === "waiting" ? " · en attente" : p.state === "partial" ? ` · arrêté${p.error ? ` : ${p.error}` : ""}` : ""}`);
    const line = (p: PackInfo) => { const bar = element("progress", "") as HTMLProgressElement; bar.max = p.total; bar.value = p.got; return element("div", "pack", "", element("span", "", `${name(p)} · ${state(p)}`), ...(p.state === "done" ? [] : [bar]), ...this.acts(p).map(([t, act]) => button(t, act, name(p)))); };
    const done = this.packs.filter((p) => p.state === "done"), more = element("details", "") as HTMLDetailsElement, taken = this.packs.reduce((a, p) => a + p.got, 0); more.open = this.unfolded; more.ontoggle = () => { this.unfolded = more.open; };
    more.append(element("summary", "", `Sur l'appareil : ${done.length} épisode${done.length > 1 ? "s" : ""}, ${go(taken)}${this.free === null ? "" : ` · libre : ${go(this.free)}`}`), ...done.map(line));
    box.replaceChildren(...(this.away ? [element("p", "", "Hors ligne : voici les épisodes gardés sur cet appareil."), ...(this.host.connected() ? [button("Réessayer avec Drive", () => this.host.retry())] : [])] : []), ...this.packs.filter((p) => p.state !== "done").map(line), more);
  }
}
