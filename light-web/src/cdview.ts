/** FEAT-081 — les CD dans la page : rangée de l'accueil, page d'un album, barre de lecture, boutons de l'écran verrouillé. */
import { CD_IMAGES, keep, playedAt, pointOf, shelf, type Cd, type CdEntry, type CdImage } from "./core/cd.ts";
import type { Kept } from "./core/choices.ts";
import type { IsoFile } from "./core/drive.ts";
import { CdPlayer } from "./cdplayer.ts";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const time = (ms: number) => { const s = Math.max(0, Math.floor(ms / 1000)); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`; };
export interface Tools {
  element(tag: string, name: string, text?: string, ...inside: Node[]): HTMLElement;
  picture(f: IsoFile, side: number): HTMLImageElement;
  enlarge(f: IsoFile): void;
  read<T>(key: string): T | null; write(key: string, v: unknown): void; log(line: string): void;
  /** Rangement choisi ; ranger un CD ou un coffret (FEAT-082). */ kept(): Kept; arrange(all: Cd[], e: CdEntry): void;
  /** L'accès Google marche encore ; se reconnecter ; un album s'ouvre ou se ferme. */
  connected(): boolean; signIn(): void; shown(open: boolean): void;
}
const SMALL = 480;

export class CdView {
  private all: Cd[] = []; private entry: CdEntry | null = null; private tools: Tools; private seeking = false; private savedAt = 0; private last = "";
  readonly player: CdPlayer;
  constructor(player: CdPlayer, tools: Tools) {
    this.player = player; this.tools = tools; this.all = tools.read<Cd[]>("cds") ?? [];
    player.onChange = () => this.refresh();
    player.onEnd = (cd) => { const { [cd.id]: _, ...rest } = this.points(); tools.write("cd-resume", rest); this.album(); };
    $("arrange-cd").onclick = () => { if (this.entry) this.tools.arrange(this.all, this.entry); };
    $("cd-back").onclick = () => this.open(null);
    $("cd-toggle").onclick = () => { if (player.error && !tools.connected()) tools.signIn(); else player.toggle(); };
    $("cd-previous").onclick = () => player.previous(); $("cd-next").onclick = () => player.next(); $("cd-stop").onclick = () => this.stop();
    $("cd-now").onclick = () => { const e = this.entries().find((x) => x.cd.id === player.cd?.id || x.discs?.some((d) => d.cd.id === player.cd?.id)); if (e) this.open(e); };
    $("cd-seek").oninput = () => { this.seeking = true; };
    $("cd-seek").onchange = () => { this.seeking = false; player.seek((Number($<HTMLInputElement>("cd-seek").value) / 1000) * this.length()); };
    addEventListener("pagehide", () => this.save());
  }
  get opened() { return this.entry !== null; }
  private points() { return this.tools.read<Record<string, string>>("cd-resume") ?? {}; }
  private length() { return this.player.cd?.tracks[this.player.current]?.ms ?? 0; }

  entries() { return shelf(this.all, this.tools.kept()); }
  /** Vrai si la liste a changé. */
  receive(cds: Cd[]): boolean {
    if (JSON.stringify(cds) === JSON.stringify(this.all)) return false;
    this.all = cds; try { this.tools.write("cds", cds); } catch { /* trop grande pour être gardée */ }
    return true;
  }
  /** Après un rangement : l'album est peut-être ailleurs. */
  leave() { this.entry = null; }
  clear() { this.stop(); this.all = []; this.entry = null; this.tools.write("cds", null); }
  stop() { this.save(); this.player.stop(); }

  /** Pochette ; [pile] : un coffret est dessiné en pile. */
  face(e: CdEntry, pile = true) {
    const out = this.tools.element("span", e.discs && pile ? "cover square pile" : "cover square", "", this.tools.element("span", "name", pile ? e.title : "")), image = (e.discs?.map((d) => d.cd) ?? [e.cd]).flatMap((d) => d.images.front)[0];
    if (image) out.append(this.tools.picture(image, SMALL));
    return out;
  }
  private detail(e: CdEntry) { return [e.artist, e.discs && `${e.discs.length} disques`, !e.discs && !e.cd.readable && "Indisponible"].filter(Boolean).join(" · "); }
  /** Pour le lecteur d'écran, pareil dans toutes les vues. */
  said(e: CdEntry) { return `CD ${e.title}, ${this.detail(e)}`; }
  /** Case ; [home] : dans la grille (FEAT-110), qui a ses propres textes et compte ses disques. */
  card(e: CdEntry, home?: { title: string; subtitle: string; count: number }) {
    const { element } = this.tools, face = this.face(e);
    if (home && home.count > 1) face.append(element("b", "badge", String(home.count)));
    const b = element("button", "card", "", face, element("span", "label", home?.title ?? e.title), element("span", "detail", home?.subtitle ?? this.detail(e)));
    b.setAttribute("aria-label", this.said(e)); b.onclick = () => this.open(e);
    return b;
  }
  /** Rangée « CD audio » de l'accueil. */
  row(): Node[] {
    const { element } = this.tools, all = this.entries();
    return all.length ? [element("div", "head", "", element("h2", "", "CD audio"), element("span", "count", String(all.length))), element("div", "row", "", ...all.map((e) => this.card(e)))] : [];
  }
  started(cd: Cd) { return pointOf(this.points(), cd) !== null; }
  playedAt(cd: Cd) { return playedAt(this.points(), cd); }
  open(e: CdEntry | null) { this.entry = e; this.tools.shown(e !== null); this.album(); scrollTo(0, 0); }

  private album() {
    const e = this.entry, { element, picture } = this.tools;
    if (!e) return;
    $("arrange-cd").textContent = e.discs ? "Séparer les disques" : "Ranger ce CD";
    $("cd-title").textContent = e.title; $("cd-artist").textContent = [e.artist, e.year].filter(Boolean).join(" · ");
    const cds = e.discs ?? [{ number: 0, cd: e.cd }];
    $("cd-images").replaceChildren(...cds.flatMap(({ cd }, i) => (Object.keys(CD_IMAGES) as CdImage[]).flatMap((k) => {
      const f = cd.images[k][0]; if (!f || (i > 0 && k !== "disc")) return [];
      const b = element("button", "", "", picture(f, SMALL)); b.setAttribute("aria-label", `${CD_IMAGES[k][0]} en grand`); b.onclick = () => this.tools.enlarge(f); return [b];
    })));
    $("cd-tracks").replaceChildren(...cds.flatMap(({ number, cd }) => {
      const out: Node[] = [], point = pointOf(this.points(), cd);
      if (e.discs) out.push(element("h3", "", [`Disque ${number}`, cd.discTitle].filter(Boolean).join(" · ")));
      if (!cd.readable) out.push(element("p", "", "Ce CD est indisponible : son fichier album.json est illisible."));
      if (point && this.player.cd?.id !== cd.id) { const b = element("button", "primary", `Reprendre la piste ${cd.tracks[point.track]!.number} à ${time(point.ms)}`); b.onclick = () => this.start(cd, point.track, point.ms); out.push(element("li", "", "", b)); }
      cd.tracks.forEach((t, i) => {
        const b = element("button", "cd-track", "", element("span", "", String(t.number)), element("span", "", t.artist ? `${t.title} — ${t.artist}` : t.title), element("span", "", t.file ? time(t.ms) : "absente")) as HTMLButtonElement;
        b.disabled = !t.file; b.dataset.key = `${cd.id} ${i}`; b.onclick = () => this.start(cd, i); out.push(element("li", "", "", b));
      });
      return out;
    }));
    this.last = ""; this.refresh();
  }
  private start(cd: Cd, track: number, ms = 0) {
    if (!this.tools.connected() && !this.player.holds(cd, track)) { this.tools.signIn(); return; }
    this.save(); this.commands(); this.player.play(cd, track, ms); this.album();
  }
  private save() { const p = this.player; if (p.cd && p.current >= 0) this.tools.write("cd-resume", keep(this.points(), p.cd, p.current, p.ms)); this.savedAt = Date.now(); }

  private refresh() {
    const p = this.player, cd = p.cd, t = cd?.tracks[p.current];
    $("music").hidden = !cd; document.body.classList.toggle("with-music", cd !== null);
    const now = `${cd?.id} ${p.current} ${p.playing} ${p.error}`;
    if (now !== this.last) {
      this.last = now;
      for (const b of document.querySelectorAll<HTMLElement>("#cd-tracks button[data-key]")) b.classList.toggle("on", cd !== null && b.dataset.key === `${cd.id} ${p.current}`);
      if (cd && t) { $("cd-now").textContent = p.error ? `Musique arrêtée : ${p.error}` : `${t.title} · ${cd.title}`; $("cd-toggle").textContent = p.error ? (this.tools.connected() ? "Réessayer" : "Se reconnecter") : p.playing ? "Pause" : "Lecture"; this.system(cd, t.title, t.artist); this.save(); }
    }
    if (!cd || !t) return;
    $("cd-time").textContent = `${time(p.ms)} / ${time(t.ms)}`;
    if (!this.seeking) $<HTMLInputElement>("cd-seek").value = String(t.ms ? (1000 * p.ms) / t.ms : 0);
    if (Date.now() - this.savedAt > 5_000) { this.save(); this.place(); }
  }

  // Écran verrouillé
  private system(cd: Cd, title: string, artist: string | null) {
    const m = navigator.mediaSession as MediaSession | undefined; if (!m) return;
    const put = (artwork: MediaImage[]) => { try { m.metadata = new MediaMetadata({ title, artist: artist ?? cd.artist ?? "", album: cd.title, artwork }); } catch { /* titres absents de l'écran verrouillé */ } };
    m.playbackState = this.player.playing ? "playing" : "paused"; this.place();
    const f = cd.images.front[0], img = f && this.tools.picture(f, SMALL), here = this.last;
    if (img?.src) put([{ src: img.src }]); else { put([]); img?.addEventListener("load", () => { if (here === this.last) put([{ src: img.src }]); }, { once: true }); img?.dispatchEvent(new Event("near")); }
  }
  private place() { const ms = this.length(); try { if (ms) navigator.mediaSession?.setPositionState({ duration: ms / 1000, position: Math.min(this.player.ms, ms) / 1000, playbackRate: 1 }); } catch { /* facultatif */ } }
  private commands() {
    const m = navigator.mediaSession as MediaSession | undefined, p = this.player; if (!m) return;
    const on = (a: MediaSessionAction, f: ((d: MediaSessionActionDetails) => void) | null) => { try { m.setActionHandler(a, f); } catch { /* commande inconnue ici */ } };
    on("play", () => p.resume()); on("pause", () => p.pause()); on("previoustrack", () => p.previous()); on("nexttrack", () => p.next()); on("seekbackward", null); on("seekforward", null);
    on("seekto", (d) => { if (d.seekTime !== undefined) p.seek(d.seekTime * 1000); });
  }
}
