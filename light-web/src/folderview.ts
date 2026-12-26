/** FEAT-084 — choisir sur Drive le dossier des DVD et celui des CD : la page ne lit que ces deux-là. */
import { DriveError, type Drive, type Folder } from "./core/drive.ts";
import type { Root, Roots } from "./protocol.ts";

type Kind = keyof Roots;
const KINDS: Record<Kind, [title: string, what: string, name: string]> = { dvd: ["DVD", "le dossier des DVD", "DVD"], cd: ["CD audio", "le dossier des CD", "CD"] };
const TOP: Folder = { id: "root", name: "Mon Drive" };
export interface Host {
  element(tag: string, name: string, text?: string, ...inside: Node[]): HTMLElement;
  roots(): Roots | null; save(roots: Roots): void; shown(): void; expired(): void; log(line: string): void;
}

export class FolderView {
  opened = false; private host: Host; private drive: Drive; private dvd: Root | null = null; private cd: Root | null = null; private turn = 0;
  private near: Partial<Record<Kind, Root[]>> = {};
  constructor(host: Host, drive: Drive) { this.host = host; this.drive = drive; }

  open() { const r = this.host.roots(); this.dvd = r?.dvd ?? null; this.cd = r?.cd ?? null; this.near = {}; this.opened = true; this.choices(); this.host.shown(); scrollTo(0, 0); void this.suggest(); }
  close() { this.opened = false; this.turn++; this.page(); this.host.shown(); }

  private page(...inside: Node[]) { document.getElementById("folders")!.replaceChildren(...inside); }
  private button(text: string, act: () => void, main = false) { const b = this.host.element("button", main ? "primary" : "", text); b.onclick = act; return b; }
  private text(text: string) { return this.host.element("p", "", text); }
  private trouble(e: unknown) {
    if (e instanceof DriveError && e.kind === "auth") { this.close(); this.host.expired(); return null; }
    this.host.log(`ERREUR dossiers de Drive : ${(e as Error).message}`); return `Dossiers illisibles (${(e as Error).message}).`;
  }

  /** Dossiers déjà nommés « DVD » et « CD », proposés d'un geste. */
  private async suggest() {
    const turn = ++this.turn;
    try {
      const found = await Promise.all((["dvd", "cd"] as const).map((k) => this.drive.foldersNamed(KINDS[k][2])));
      const as = (all: (Folder & { parent: string })[]) => all.map((f): Root => ({ id: f.id, name: f.name, path: f.parent ? `${f.parent} › ${f.name}` : f.name }));
      this.near = { dvd: as(found[0]!), cd: as(found[1]!) }; if (turn === this.turn) this.choices();
    } catch (e) { if (turn === this.turn) this.trouble(e); }                            // restent à choisir en ouvrant les dossiers
  }

  private choices() {
    const section = (k: Kind): Node[] => {
      const now = this[k], [title, what] = KINDS[k], rest = (this.near[k] ?? []).filter((r) => r.id !== now?.id);
      return [this.host.element("h3", "", title), this.text(now ? now.path : k === "dvd" ? "À choisir." : "Aucun."),
        ...rest.map((r) => this.button(`Prendre « ${r.path} »`, () => this.take(k, r), !now && k === "dvd")),
        this.button(now ? `Changer ${what}` : `Chercher ${what}`, () => void this.browse(k, [TOP])), ...(now && k === "cd" ? [this.button("Ne plus montrer de CD", () => this.take("cd", null))] : [])];
    };
    const done = this.button("Terminé", () => { if (!this.dvd) return; this.opened = false; this.turn++; this.page(); this.host.save({ dvd: this.dvd, cd: this.cd }); }, this.dvd !== null) as HTMLButtonElement; done.disabled = !this.dvd;
    this.page(this.host.element("h2", "", "Dossiers des DVD et des CD"), this.text("La page ne lit que ces dossiers de ton Drive, avec leurs sous-dossiers. Les FLAC, les sous-titres et les jaquettes doivent être dans le dossier des DVD."),
      ...section("dvd"), ...section("cd"), done, ...(this.host.roots() ? [this.button("Annuler", () => this.close())] : []));
  }
  private take(k: Kind, r: Root | null) { this[k] = r; this.choices(); scrollTo(0, 0); }

  /** Contenu du dernier dossier de [path]. */
  private async browse(k: Kind, path: Folder[]): Promise<void> {
    const turn = ++this.turn, here = path.at(-1)!, names = path.map((f) => f.name).join(" › "), up = path.length > 1 ? [this.button(`‹ ${path.at(-2)!.name}`, () => void this.browse(k, path.slice(0, -1)))] : [];
    // tout Mon Drive n'est jamais proposé : c'est justement ce qu'on évite
    const head = [this.host.element("h2", "", `Choisir ${KINDS[k][1]}`), this.text(names), ...(path.length > 1 ? [this.button(`Prendre « ${here.name} »`, () => { this.turn++; this.take(k, { ...here, path: path.slice(1).map((f) => f.name).join(" › ") }); }, true)] : []), ...up];
    const cancel = this.button("Annuler", () => { this.turn++; this.choices(); });
    this.page(...head, this.text("Lecture…"), cancel); scrollTo(0, 0);
    try {
      const inside = await this.drive.subfolders(here.id);
      if (turn === this.turn) this.page(...head, ...(inside.length ? inside.map((f) => this.button(`${f.name} ›`, () => void this.browse(k, [...path, f]))) : [this.text("Aucun sous-dossier.")]), cancel);
    } catch (e) {
      if (turn !== this.turn) return;
      const why = this.trouble(e); if (why) this.page(...head, this.text(why), this.button("Réessayer", () => void this.browse(k, path)), cancel);
    }
  }
}
