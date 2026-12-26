/** FEAT-085 — « Partager l'avancement » : quand synchroniser, et ce que l'accueil en dit. */
import { WriteDenied, type Write } from "./core/auth.ts";
import { DriveError, type Drive } from "./core/drive.ts";
import { BadFile, EMPTY, FILE, sync, type Doc, type Local } from "./core/sync.ts";

export interface Host {
  element(tag: string, name: string, text?: string, ...inside: Node[]): HTMLElement;
  read<T>(key: string): T | null; write(key: string, v: unknown): void; log(line: string): void;
  /** Dossier des DVD, où créer le fichier ; null : pas connecté, ou pas choisi. */
  folder(): string | null;
  /** Ce que Google a permis d'écrire à cette connexion. */
  granted(): Write | null; signIn(): void; playing(): boolean;
  local(): Record<string, Local>; apply(doc: Doc): void;
}
/** Entre deux synchronisations spontanées ; après un « Vu », le temps d'en marquer d'autres ; où la recherche de Drive peut ignorer un fichier tout neuf. */
const EVERY = 60_000, SETTLE = 1_500, FRESH = 120_000;

export class SyncView {
  private host: Host; private drive: Drive; private last = -Infinity; private running = false; private again = false; private timer: ReturnType<typeof setTimeout> | undefined; private denied = false;
  private created: { id: string; at: number } | null = null;
  constructor(host: Host, drive: Drive) { this.host = host; this.drive = drive; }

  /** Écriture demandée à Google à la connexion ; null : partage éteint. */
  get wanted(): Write | null { return this.host.read<Write>("sync"); }
  show() {
    const { element } = this.host, button = (text: string, act: () => void, main = false) => { const b = element("button", main ? "primary" : "", text); b.onclick = act; return b; }, on = this.wanted;
    const allow = (w: Write) => () => { this.host.write("sync", w); this.denied = false; this.host.log(`avancement : partage demandé (${w === "all" ? "accès complet" : "fichiers de la page"})`); if (this.allowed()) { this.show(); this.now(); } else this.host.signIn(); };
    const state = element("p", "", on ? (this.allowed() ? this.host.read<string>("sync-state") ?? "Pas encore synchronisé." : "Google n'a pas encore autorisé la page à écrire ce fichier.")
      : `Retrouve tes « Vu » et tes reprises d'un appareil à l'autre, et dans LMP Light. La page n'écrit qu'un fichier sur ton Drive : ${FILE}.`); state.id = "sync-state"; state.setAttribute("role", "status");
    document.getElementById("sharing")!.replaceChildren(element("h2", "", "Avancement partagé"), state, ...(!on ? [button("Partager l'avancement", allow("own"))] : [
      ...(!this.allowed() ? [button("Autoriser chez Google", allow(on), true)] : [button("Synchroniser maintenant", () => this.now())]),
      ...(this.denied && on === "own" ? [element("p", "", "Ce fichier a été créé par une autre application. Avec l'accès complet, Google laisserait la page modifier tout ton Drive ; elle n'écrira que ce fichier."), button("Autoriser l'accès complet", allow("all"))] : []),
      button("Ne plus partager", () => { this.host.write("sync", null); this.host.log("avancement : partage arrêté"); this.show(); }),
    ]));
  }
  private allowed() { const g = this.host.granted(); return g === "all" || (g === "own" && this.wanted === "own"); }

  /** Accueil montré : au plus une fois par minute. */
  home() { if (Date.now() - this.last >= EVERY) this.now(); }
  /** « Vu », reprise effacée. */
  soon() { clearTimeout(this.timer); this.timer = setTimeout(() => this.now(), SETTLE); }
  now() {
    clearTimeout(this.timer);
    if (!this.wanted || !this.allowed() || !this.host.folder() || this.host.playing()) return;
    if (this.running) { this.again = true; return; }
    this.last = Date.now(); void this.run();
  }

  private async run() {
    const { host, drive } = this, folder = host.folder()!; this.running = true;
    const at = new Date().toLocaleTimeString("fr-FR", { hour: "2-digit", minute: "2-digit" }), tell = (text: string) => { host.log(`avancement : ${text}`); this.keep("sync-state", text); };
    let id = host.read<string>("sync-device"); if (!id) { id = crypto.randomUUID(); this.keep("sync-device", id); }
    try {
      const done = await sync({
        find: async () => {
          const ids = await drive.named(FILE); if (this.created && Date.now() - this.created.at < FRESH && !ids.includes(this.created.id)) ids.push(this.created.id);
          return Promise.all(ids.map(async (x) => ({ id: x, text: await drive.text(x) })));
        },
        write: async (x, text) => { if (x !== null) await drive.replace(x, text); else this.created = { id: await drive.create(folder, FILE, text), at: Date.now() }; },
      }, {
        id, name: /iPhone/.test(navigator.userAgent) ? "iPhone (page web)" : /iPad|Macintosh/.test(navigator.userAgent) && navigator.maxTouchPoints > 1 ? "iPad (page web)" : "Page web",
        now: () => Date.now(), base: () => host.read<Doc>("sync-base") ?? EMPTY, local: () => (host.playing() ? null : host.local()),
        apply: (doc) => { host.apply(doc); this.keep("sync-base", doc); },
      });
      this.denied = false;
      if (done !== "later") tell(done === "sent" ? `Synchronisé à ${at}.` : `À jour à ${at}.`);
    } catch (e) {
      this.denied = e instanceof WriteDenied;
      tell(this.denied ? `Reçu à ${at}, mais Google refuse l'envoi.` : e instanceof BadFile ? `Rien changé à ${at} : ${e.message}.` : e instanceof DriveError && e.kind === "auth" ? "Connexion Google expirée : à la prochaine connexion."
        : e instanceof DriveError ? `Pas synchronisé à ${at} (${e.message}) : nouvel essai plus tard.` : `Pas synchronisé à ${at} : ${(e as Error).message}.`);
    }
    this.running = false; this.show();
    if (this.again) { this.again = false; this.now(); }
  }
  private keep(key: string, v: unknown) { try { this.host.write(key, v); } catch { this.host.log(`ERREUR avancement : ${key} non gardé, mémoire de la page pleine`); } }
}
