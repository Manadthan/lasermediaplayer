/** FEAT-088 — écran du menu d'un DVD : image, dessin des boutons, barre « Épisodes » / « Menu racine », messages. */
import type { SpuImage } from "./core/spu.ts";
import type { MenuButton } from "./core/menu.ts";
import type { SoundBlock } from "./core/decoder.ts";
import type { FromWorker, ToWorker } from "./protocol.ts";

type Shown = Extract<FromWorker, { type: "menu-image" }>;
export interface Host {
  $(id: string): HTMLElement; send(m: ToWorker, transfer?: Transferable[]): void; log(line: string): void;
  /** Colonnes noires des côtés, de trop dans la largeur (proportions SMPTE). */ side(): number;
  /** Menu quitté pour la liste. */ left(): void;
  /** Musique (FEAT-089) : sortie prête pour un menu ; heure (epoch, ms) où s'entend l'échantillon 0 ; à jouer, ou null : oublier ce qui attend. */
  tune(): void; zero(): number | null; play(block: SoundBlock | null): void;
  read<T>(key: string): T | null; write(key: string, value: unknown): void;
}

export class MenuView {
  opened = false;
  private host: Host; private run = 0; private asked = 0; private ready = false;
  private buttons: MenuButton[] = []; private size = { width: 720, height: 480, aspect: 4 / 3 };
  constructor(host: Host) {
    this.host = host;
    host.$("menu-list").onclick = () => { this.close(); host.left(); };
    host.$("menu-root").onclick = () => { host.log("menu : racine"); if (this.failed) this.open(this.run + 1); else host.send({ type: "menu-act", run: this.run, act: "root" }); };
    host.$("menu").onclick = (e) => { if (!(e.target as HTMLElement).closest("button")) this.touch(e.clientX, e.clientY); };
    host.$("menu-sound").onclick = () => { this.muted = !this.muted; host.write("menu-muted", this.muted); host.log(`menu : son ${this.muted ? "coupé" : "allumé"}`); if (this.muted) host.play(null); this.label(); };
    addEventListener("resize", () => this.fit());
  }
  private muted = false; private beat: ReturnType<typeof setInterval> | undefined;
  private label() { this.host.$("menu-sound").textContent = `Son : ${this.muted ? "coupé" : "allumé"}`; }
  private failed = false; private last: SpuImage | null = null;
  private canvas(id: string) { return this.host.$(id) as HTMLCanvasElement; }

  open(run: number) {
    this.run = run; this.opened = true; this.ready = this.failed = false; this.asked = performance.now(); this.buttons = []; this.last = null;
    for (const id of ["menu-image", "menu-drawing"]) this.canvas(id).hidden = true;
    this.host.$("menu").hidden = false; this.say("Ouverture du menu…");
    this.host.send({ type: "menu", run });
    this.muted = this.host.read<boolean>("menu-muted") === true; this.label(); this.host.$("menu-sound").hidden = true;
    this.host.tune(); clearInterval(this.beat); this.beat = setInterval(() => this.tell(), 250); this.tell();
  }
  private tell() { this.host.send({ type: "menu-act", run: this.run, act: "heard", zero: this.host.zero() }); }
  /** Rend la mémoire des deux dessins : iOS la compte. */
  close() {
    if (!this.opened) return;
    this.opened = false; this.host.send({ type: "stop" }); this.host.$("menu").hidden = true; clearInterval(this.beat); this.host.play(null);
    for (const id of ["menu-image", "menu-drawing"]) { const c = this.canvas(id); c.width = c.height = 0; }
  }
  pause(on: boolean) { if (this.opened) this.host.send({ type: "menu-act", run: this.run, act: "pause", on }); }
  /** Panne : [again] pour réessayer ; la liste reste à un toucher. */
  fail(text: string, again: boolean) {
    this.failed = true; this.buttons = []; this.say(text);
    const b = document.createElement("button"); b.className = "primary"; b.textContent = again ? "Réessayer" : "Épisodes"; b.onclick = () => (again ? this.open(this.run + 1) : this.host.$("menu-list").click());
    this.host.$("menu-message").append(b);
  }
  get number() { return this.run; }

  private say(text: string | null) { const m = this.host.$("menu-message"); m.hidden = text === null; m.replaceChildren(); if (text) { const p = document.createElement("p"); p.textContent = text; m.append(p); } }

  image(m: Shown) {
    const c = this.canvas("menu-image");
    if (c.width !== m.width || c.height !== m.height) { c.width = m.width; c.height = m.height; }
    c.getContext("2d")!.putImageData(new ImageData(new Uint8ClampedArray(m.buffer), m.width, m.height), 0, 0);
    this.host.send({ type: "menu-back", buffer: m.buffer }, [m.buffer]);
    const s = this.size; if (c.hidden || s.width !== m.width || s.height !== m.height || s.aspect !== m.aspect) { this.size = { width: m.width, height: m.height, aspect: m.aspect }; c.hidden = false; this.drawing(this.last); this.fit(); }
    if (!this.ready) { this.ready = true; this.say(null); this.host.log(`menu : 1re image en ${Math.round(performance.now() - this.asked)} ms`); }
  }
  drawing(image: SpuImage | null) {
    const c = this.canvas("menu-drawing"); this.last = image; c.hidden = image === null; if (!image) return;
    c.width = 720; c.height = this.size.height;                                          // efface aussi
    c.getContext("2d")!.putImageData(new ImageData(image.pixels as Uint8ClampedArray<ArrayBuffer>, image.width, image.height), image.x, image.y);
    this.fit();
  }
  /** Le bouton du son n'apparaît que sur un menu qui en a. */
  sound(block: SoundBlock | null) {
    if (block && this.host.$("menu-sound").hidden) { this.host.$("menu-sound").hidden = false; this.host.log(`menu : musique${this.muted ? ", coupée" : ""}`); }
    if (!block || !this.muted) this.host.play(block);
  }
  receive(all: MenuButton[]) { this.buttons = all; }

  /** L'image entière, la plus grande possible ; ses colonnes noires dépassent du 4:3 ou du 16:9, comme sur un téléviseur. */
  fit() {
    if (!this.opened) return;
    const { aspect } = this.size, side = this.host.side(), full = (aspect * 720) / (720 - 2 * side), h = Math.min(innerHeight, innerWidth / full), w = h * full;
    for (const id of ["menu-image", "menu-drawing"]) Object.assign(this.canvas(id).style, { left: `${(innerWidth - w) / 2}px`, top: `${(innerHeight - h) / 2}px`, width: `${w}px`, height: `${h}px` });
  }
  /** Bouton sous le doigt : les petits s'étendent de quelques points, le plus proche gagne. */
  private touch(cx: number, cy: number) {
    const r = this.canvas("menu-image").getBoundingClientRect(), { width, height } = this.size;
    if (!r.width || this.failed) return;
    const x = ((cx - r.left) * width) / r.width, y = ((cy - r.top) * height) / r.height, away = (b: MenuButton) => Math.hypot(Math.max(b.x1 - x, 0, x - b.x2), Math.max(b.y1 - y, 0, y - b.y2));
    const b = [...this.buttons].sort((p, q) => away(p) - away(q))[0];
    if (!b || away(b) > NEAR) return;
    this.host.log(`menu : bouton ${b.id} sur ${this.buttons.length}`);
    this.host.send({ type: "menu-act", run: this.run, act: "press", button: b.id });
  }
}
/** Écart toléré autour d'un bouton, en points de l'image du DVD. */
const NEAR = 10;
