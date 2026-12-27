/** FEAT-088 — menu d'un DVD : libdvdnav en WebAssembly (menu/build.sh) et sa boucle. Portage de `DvdMenuSession`, `BlockCachedReader` et `MenuHandoff` de Light. */
import create from "../../build/menu.js";
import { DiscError, type ByteSource } from "./bytes.ts";
import type { Decoded, Decoder, SoundBlock } from "./decoder.ts";
import { AC3_FRAME, type Ac3Frame } from "./ac3.ts";
import { Demuxer, type Picture } from "./demux.ts";
import { MenuClock } from "./menuclock.ts";
import { navPtm } from "./timeline.ts";
import { decodeSpu, highlight, SpuAssembler, type SpuImage } from "./spu.ts";

interface Wasm {
  HEAPU8: Uint8Array; HEAP32: Int32Array; UTF8ToString(p: number): string;
  ccall(name: string, result: "number", types: "number"[], args: number[], how: { async: true }): Promise<number>;
  _menu_block(): number; _menu_meta(): number; _menu_clut(): number; _menu_rects(): number; _menu_error(): number; _menu_buttons(): number; _menu_looped(): number; _menu_still_skip(): void; _menu_close(): void;
}
/** Bouton en points de l'image du DVD ; [id] à partir de 1. */
export interface MenuButton { id: number; x1: number; y1: number; x2: number; y2: number }
/** Événements de libdvdnav (dvdnav_events.h). */
export const EVENT = { block: 0, still: 2, vts: 5, cell: 6, nav: 7, stop: 8, highlight: 9, clut: 10, hop: 12 } as const;
export interface MenuState { size: number; still: number; inTitle: boolean; title: number; chapter: number; button: number; palette: boolean }

const BLOCK = 256 * 1024, KEPT = 112, WORKERS = 4;
/** Blocs de l'ISO gardés en mémoire (28 Mo au plus), avec de l'avance quand la lecture est continue. */
export class MenuReader {
  bytes = 0;
  /** Panne de lecture : libdvdnav n'en garde pas la cause. */
  failure: unknown = null;
  private source: ByteSource; private signal: AbortSignal;
  private kept = new Map<number, Uint8Array>();
  private coming = new Map<number, Promise<Uint8Array>>();
  private last = -2; private run = 0;
  constructor(source: ByteSource, signal: AbortSignal) { this.source = source; this.signal = signal; }

  /** Copie ce qui est déjà là ; -2 : rien encore ; -1 : panne, inutile de laisser libdvdread essayer ailleurs. */
  have(at: number, to: Uint8Array): number {
    if (this.failure) return -1;
    if (at >= this.source.size) return 0;
    let n = 0;
    while (n < to.length && at + n < this.source.size) {
      const i = Math.floor((at + n) / BLOCK), b = this.kept.get(i);
      if (!b) return n || -2;
      this.follow(i);
      const from = at + n - i * BLOCK, part = b.subarray(from, from + to.length - n);
      to.set(part, n); n += part.length;
    }
    return n;
  }
  /** Attend le bloc de [at] ; faux : panne, ou menu quitté. */
  async wait(at: number): Promise<boolean> {
    const i = Math.floor(at / BLOCK);
    try { const p = this.load(i); this.follow(i); await p; return true; } catch (e) { this.failure ??= e; return false; }
  }

  private follow(i: number) {
    if (i === this.last) return;
    this.run = i === this.last + 1 ? this.run + 1 : 0; this.last = i;
    const b = this.kept.get(i); if (b) { this.kept.delete(i); this.kept.set(i, b); }                 // le plus récent en dernier
    for (let k = 1; this.run && k <= (this.run > 1 ? 8 : 4) && this.coming.size < WORKERS && (i + k) * BLOCK < this.source.size; k++) this.load(i + k).catch(() => {});
  }
  private load(i: number): Promise<Uint8Array> {
    const here = this.kept.get(i); if (here) return Promise.resolve(here);
    let p = this.coming.get(i);
    if (!p) {
      p = (async () => {
        this.signal.throwIfAborted();
        const b = await this.source.read(i * BLOCK, Math.min(BLOCK, this.source.size - i * BLOCK));
        this.bytes += b.length; this.kept.set(i, b);
        if (this.kept.size > KEPT) this.kept.delete(this.kept.keys().next().value!);
        return b;
      })().finally(() => this.coming.delete(i));
      this.coming.set(i, p);
    }
    return p;
  }
  get held() { return this.kept.size * BLOCK; }
}

/** libdvdnav ; un seul menu à la fois. */
export class Navigator {
  private w: Wasm; private reader: { it: MenuReader | null };
  private constructor(w: Wasm, reader: { it: MenuReader | null }) { this.w = w; this.reader = reader; }

  static async load(wasmBinary: ArrayBuffer): Promise<Navigator> {
    const reader: { it: MenuReader | null } = { it: null };
    const have = (at: number, to: number, n: number) => (reader.it ? reader.it.have(at, w.HEAPU8.subarray(to, to + n)) : -1);
    const w: Wasm = (await (create as (o: object) => Promise<unknown>)({ wasmBinary, have,
      wait: async (at: number, to: number, n: number) => (reader.it && (await reader.it.wait(at)) ? have(at, to, n) : -1) })) as Wasm;
    return new Navigator(w, reader);
  }

  private call(name: string, ...args: number[]): Promise<number> { return this.w.ccall(name, "number", args.map(() => "number" as const), args, { async: true }); }
  async open(reader: MenuReader): Promise<boolean> { this.reader.it = reader; return (await this.call("menu_open")) === 1; }
  close() { this.w._menu_close(); this.reader.it = null; }
  next(): Promise<number> { return this.call("menu_next"); }
  async root(): Promise<boolean> { return (await this.call("menu_root")) === 1; }
  async activate(button: number): Promise<boolean> { return (await this.call("menu_activate", button)) === 1; }
  async touch(x: number, y: number): Promise<boolean> { return (await this.call("menu_touch", x, y)) === 1; }
  skipStill() { this.w._menu_still_skip(); }

  private ints(at: number, n: number): number[] { return [...this.w.HEAP32.subarray(at >> 2, (at >> 2) + n)]; }
  get state(): MenuState { const [size, still, inTitle, title, chapter, button, palette] = this.ints(this.w._menu_meta(), 7) as [number, number, number, number, number, number, number]; return { size, still, inTitle: inTitle !== 0, title, chapter, button, palette: palette !== 0 }; }
  /** Secteur du dernier événement ; valable jusqu'au suivant. */
  get sector(): Uint8Array { const p = this.w._menu_block(); return this.w.HEAPU8.subarray(p, p + 2048); }
  get palette(): number[] { return this.ints(this.w._menu_clut(), 16); }
  get buttons(): MenuButton[] { const n = this.w._menu_buttons(), v = this.ints(this.w._menu_rects(), n * 5); return Array.from({ length: n }, (_, i) => ({ id: v[i * 5]!, x1: v[i * 5 + 1]!, y1: v[i * 5 + 2]!, x2: v[i * 5 + 3]!, y2: v[i * 5 + 4]! })); }
  get looped(): boolean { return this.w._menu_looped() !== 0; }
  get error(): string { return this.w.UTF8ToString(this.w._menu_error()); }
  get memory(): number { return this.w.HEAPU8.length; }
}

/**
 * Quand un titre lu par le menu part dans le lecteur (= `MenuHandoff`, FEAT-062). Des boutons à l'écran ne prouvent pas que le menu est là : certains disques en posent
 * d'invisibles avant les annonces. Fait foi : un bouton touché, ou des boutons vus après l'appel du menu racine.
 */
export class Handoff {
  shown = false; jumped = false; private chosen = false;
  onChosen() { this.chosen = true; }
  onTitle(wanted: boolean): "player" | "root" | "stay" {
    if (!this.chosen && !this.jumped) this.shown = false;
    if (this.chosen || this.shown) return wanted ? "player" : "stay";
    if (!this.jumped) { this.jumped = true; return "root"; }
    return "stay";
  }
}

export interface MenuScreen {
  /** Image à montrer ; [aspect] : largeur / hauteur. Rend la main quand la page peut en recevoir une autre. */
  image(d: Decoded, aspect: number): Promise<void>;
  /** Dessin par-dessus l'image, bouton courant en surbrillance. */
  drawing(image: SpuImage | null): void;
  buttons(all: MenuButton[], current: number): void;
  /** Ce titre est-il dans la liste du disque ? */
  wanted(title: number, chapter: number): boolean;
  /** Titre que la liste n'a pas (bonus) : lu ici même, comme dans Light ; le disque ramène au menu. */
  bonus(title: number): void;
  /** Musique, à la place que lui donne `heard` ; null : oublier celle qui attend. */
  sound(block: SoundBlock | null): void;
  log(line: string): void;
}
/** Événements de suite sans image : le disque tourne en rond. */
const LOST = 500;
/** Son lu d'avance sur l'image (90 kHz) ; à défaut de son, images d'avance. */
const LEAD = 45_000, BLIND = 90_000;
/** Lecture d'avance au plus, et avant la fin d'une cellule pour enchaîner, le temps que la 1re trame arrive à la sortie (ms) ; écart de place toléré entre deux trames (échantillons). */
const AHEAD = 1_500, SEAM = 250, GRACE = 80, SLACK = 1_920;
export const BROKEN = "Menu indisponible : ce disque n'en a pas d'utilisable.";

export class MenuSession {
  private nav: Navigator; private reader: MenuReader; private dec: Decoder; private screen: MenuScreen; private signal: AbortSignal; private paced: boolean;
  private action: (() => Promise<void>) | null = null; private wake: (() => void) | null = null; private halted = false;
  private handoff = new Handoff();
  private all: MenuButton[] = []; private current = 1; private told = "";
  private pictures: Picture[] = []; private packets: Uint8Array[] = [];
  private spu: Uint8Array | null = null;
  private clock = new MenuClock();
  private frames: Ac3Frame[] = []; private soundEnd = -Infinity; private pictureEnd = -Infinity;
  /** Heure (ms) où s'entend l'échantillon 0 ; null : pas de sortie. */
  private zero: number | null = null; private next = NaN; private bad = 0; private mute = false;
  /** Bouton touché ou retour au menu : ce qui attend de l'ancienne cellule ne sert plus. */
  private fresh = false;
  /** Nouvelle cellule annoncée ; fin du dernier VOBU lu : la suivante continue-t-elle ? */
  private turn = false; private until = NaN;
  /** Dernières images d'une cellule, à montrer pendant que la suivante se lit. */
  private late = new Set<ReturnType<typeof setTimeout>>();
  private video = [0, 0]; private owed = false; private bonus = 0;
  private demux: Demuxer;

  /** [paced] : faux dans les essais, qui n'attendent pas l'heure de chaque image. */
  constructor(nav: Navigator, reader: MenuReader, dec: Decoder, screen: MenuScreen, signal: AbortSignal, paced = true) {
    this.nav = nav; this.reader = reader; this.dec = dec; this.screen = screen; this.signal = signal; this.paced = paced;
    if (!paced) this.zero = 0;
    this.demux = new Demuxer({ cellAt: () => 0, cells: [{ offset: 0 }] }, (p) => { this.pictures.push(p); this.pictureEnd = p.pts + p.duration; }, { stream: 0x80, emit: (f) => { this.frames.push(f); this.soundEnd = f.pts + AC3_FRAME; } }, new SpuAssembler((p) => { if (p.stream === 0x20) this.packets.push(p.data); }));
    signal.addEventListener("abort", () => this.wake?.(), { once: true });
  }

  /** Doigt posé en ([x], [y]), en points de l'image du DVD ; hors d'un bouton : rien. Ne jamais « sauter l'image fixe » ensuite : libdvdnav l'a déjà quittée. */
  touch(x: number, y: number) { this.post(async () => { if (await this.nav.touch(x, y)) this.chose(); }); }
  activate(button: number) { this.post(async () => { if (await this.nav.activate(button)) this.chose(); }); }
  root() { this.post(async () => { this.handoff.jumped = true; await this.back(); }); }
  /** Page cachée. */
  pause(on: boolean) { this.halted = on; this.quiet(); this.wake?.(); }
  /** L'échantillon 0 de la musique s'entend à [zero] (ms, `performance.now` d'ici) ; null : pas de sortie. */
  heard(zero: number | null) { this.zero = zero; }
  private chose() { this.handoff.onChosen(); this.fresh = true; this.current = this.nav.state.button; }
  private post(a: () => Promise<void>) { this.action = a; this.wake?.(); }
  private back(): Promise<boolean> { this.fresh = true; return this.nav.root(); }
  /** Oublie ce qui attend : images et musique. */
  private quiet() { for (const t of this.late) clearTimeout(t); this.late.clear(); this.pictures = []; this.frames = []; this.soundEnd = this.pictureEnd = -Infinity; this.next = NaN; this.clock.reset(); this.screen.sound(null); }

  /** Jusqu'au titre choisi : son numéro et son chapitre. Une panne ou un arrêt est une erreur. */
  async run(): Promise<{ title: number; chapter: number }> {
    const { nav } = this;
    try {
      this.demux.resync(); this.dec.flush(); this.dec.resetAc3();
      if (!(await nav.open(this.reader))) this.fail();
      for (let empty = 0; ;) {
        this.signal.throwIfAborted();
        while (this.halted) { await this.rest(Infinity); this.signal.throwIfAborted(); }
        const act = this.action; this.action = null; if (act) await act();
        const e = await nav.next(), s = nav.state;
        if (e < 0 || e === EVENT.stop || nav.looped || this.reader.failure) this.fail();
        if (e === EVENT.block) empty = 0; else if (e !== EVENT.nav && ++empty > LOST) this.fail();
        if (s.inTitle && s.title > 0) {
          const to = this.handoff.onTitle(this.screen.wanted(s.title, s.chapter));
          if (to === "player") return { title: s.title, chapter: s.chapter };
          if (to === "root") { await this.back(); continue; }
          if (this.handoff.shown && this.bonus !== s.title) this.screen.bonus(this.bonus = s.title);
        } else this.bonus = 0;
        switch (e) {
          case EVENT.block: this.fresh = false; this.feed(); await this.advance(); await this.hold(); break;
          case EVENT.clut: this.draw(); break;
          case EVENT.nav: {
            const [from, to] = navPtm(nav.sector) ?? [NaN, NaN];
            this.settle();
            if (this.turn) { if (!(Math.abs(from - this.until) < 9_000)) await this.cut(); this.turn = false; this.spu = null; this.look(); this.draw(); }
            this.until = to; this.feed();
          } // falls through
          case EVENT.highlight:
            this.current = Math.max(1, s.button);
            if (this.look()) this.draw();
            else if (!this.handoff.jumped && !this.handoff.shown && (await this.back())) this.handoff.jumped = true;
            break;
          case EVENT.still:
            await this.cut(() => { this.look(); this.draw(); });
            if (!this.handoff.shown && !this.handoff.jumped) { this.handoff.jumped = true; nav.skipStill(); await this.back(); break; }
            if (await this.rest(s.still >= 0xff || s.still <= 0 ? Infinity : this.paced ? s.still * 1000 : 0)) nav.skipStill();
            break;
          case EVENT.cell: case EVENT.vts: case EVENT.hop: this.turn = true; if (this.fresh) { await this.cut(); this.until = NaN; this.spu = null; this.look(); this.draw(); } break;
        }
      }
    } finally { this.dec.flush(); nav.close(); this.quiet(); }
  }

  private fail(): never {
    this.signal.throwIfAborted();
    if (this.reader.failure) throw this.reader.failure;
    throw new DiscError(BROKEN);
  }
  private feed() { this.demux.feed(0, this.nav.sector, 0); const p = this.packets.pop(); if (p) { this.packets = []; this.spu = p; this.draw(); } }
  private look(): boolean {
    const all = this.nav.buttons, now = JSON.stringify([all, this.current]);
    this.all = all; if (all.length) this.handoff.shown = true;
    if (now !== this.told) { this.told = now; this.screen.buttons(all, this.current); }
    return all.length > 0;
  }
  private drawn = "";
  /** Refait le dessin seulement si le paquet, la palette ou le bouton a changé. */
  private draw() {
    const palette = this.nav.palette, b = this.all.find((x) => x.id === this.current), key = this.spu && (this.all.length || !this.bonus) ? JSON.stringify([palette, b]) : "";
    if (key === this.drawn && this.spu === this.of) return;
    this.drawn = key; this.of = this.spu;
    const image = key && this.spu ? decodeSpu(this.spu, palette) : null;
    this.screen.drawing(image && highlight(image, b, palette));
  }
  private of: Uint8Array | null = null;

  private ending = false;
  /** Une image, puis de la musique seule : cette image est complète dès que le flux passe à autre chose. */
  private settle() {
    const [before, done] = this.video, now = this.demux.video;
    if (now === before && now !== done) { this.demux.settle(); this.video = [now, now]; } else this.video = [now, done!];
  }
  /** Assez lu pour montrer [p] sans que son son arrive en retard. */
  private enough(p: Picture | undefined) {
    const from = p?.pts ?? this.frames[0]?.pts ?? Infinity;
    return this.soundEnd >= from + LEAD || this.pictureEnd >= from + (this.soundEnd > 0 ? 3 : 1) * BLIND;
  }
  /** Montre et joue ce qui peut l'être ; [all] : la cellule est finie. */
  private async advance(all = false) {
    while (!this.action && !this.signal.aborted) {
      const p = this.pictures[0], first = Math.min(p?.pts ?? Infinity, this.frames[0]?.pts ?? Infinity);
      if (this.clock.open) { if (first === Infinity || !(all || this.enough(p))) return; this.clock.start(first, performance.now() + (this.frames.length ? GRACE : 0)); }
      this.speak();
      if (all) for (const x of this.pictures) this.clock.covers(x.pts + x.duration);
      if (p && (all || this.enough(p))) {
        this.pictures.shift(); this.clock.covers(p.pts + p.duration); this.owed = true;
        const d = this.dec.decode(p.data, p.pts); if (d) await this.emit(d);
      } else {
        // la dernière image attendait la suivante, qui ne vient pas
        if (this.owed && !p && (all || this.soundEnd > this.pictureEnd + LEAD)) { this.owed = false; for (let d = this.dec.drain(); d; d = this.dec.drain()) await this.emit(d); this.dec.flush(); }
        return;
      }
    }
  }
  /** Trames lues → échantillons à leur heure, bout à bout tant que les repères le permettent. */
  private speak() {
    for (const f of this.frames.splice(0)) {
      this.clock.covers(f.pts + AC3_FRAME);
      if (this.zero === null || this.mute) { this.next = NaN; continue; }
      const got = this.dec.ac3(f.data), at = Math.round((this.clock.due(f.pts) - this.zero) * 48);
      if (got?.rate !== 48_000) { if (++this.bad === 20) { this.mute = true; this.screen.log("son du menu illisible : menu muet"); } continue; }
      const sample = Math.abs(at - this.next) <= SLACK ? this.next : at;
      this.next = sample + got.channels[0]!.length; this.bad = 0;
      this.screen.sound({ sample, channels: got.channels });
    }
  }
  /** Ne lit pas plus loin que nécessaire : sans cela, un menu d'une image et 76 s de musique (Dragon Box US) tournerait sans cesse. */
  private async hold() {
    const read = Math.max(this.soundEnd, this.pictureEnd), wait = this.clock.open || read === -Infinity ? 0 : this.clock.due(read) - AHEAD - performance.now();
    if (this.paced && wait > 20) await this.rest(wait);
  }
  /** Fin d'une cellule : tout ce qui reste, [then], puis à l'heure de la suivante tout repart à neuf. */
  private async cut(then?: () => void) {
    if (this.fresh) { this.fresh = false; this.quiet(); then?.(); }
    else {
      this.demux.flush(); this.ending = true; await this.advance(true); this.ending = false; then?.();
      const wait = this.clock.end - SEAM - performance.now();
      if (this.paced && wait > 1) await this.rest(wait);
    }
    this.dec.flush(); this.owed = false; this.demux.resync(); this.packets = []; this.pictures = []; this.frames = []; this.soundEnd = this.pictureEnd = -Infinity; this.clock.seam();
  }
  private async emit(d: Decoded) {
    this.signal.throwIfAborted();
    if (this.action) return;                                          // bouton touché : ne pas finir l'avance d'abord
    const now = performance.now(), wait = this.clock.due(d.pts) - now;
    // saut du temps ou retard du réseau : repartir de maintenant
    if (this.paced && (wait > 3000 || wait < -150)) { if (wait > 0) { this.screen.sound(null); this.next = NaN; } this.clock.anchor(d.pts, now); }
    else if (this.paced && this.ending && wait > 1 && now + wait > this.clock.end - SEAM) {
      const copy = { ...d, data: d.data.slice() }, aspect = this.demux.sequence?.aspect ?? 4 / 3, t = setTimeout(() => { this.late.delete(t); if (!this.signal.aborted) this.screen.image(copy, aspect).catch(() => {}); }, wait);
      this.late.add(t); return;
    }
    else if (this.paced && wait > 1 && !(await this.rest(wait)) && this.action) return;
    await this.screen.image(d, this.demux.sequence?.aspect ?? 4 / 3);          // copie tout de suite : la zone du décodeur ne dure pas
  }
  /** Attend [ms] ; faux : réveillé avant (bouton, pause, menu quitté). */
  private rest(ms: number): Promise<boolean> {
    if (this.action || this.signal.aborted) return Promise.resolve(false);
    return new Promise((done) => {
      const timer = ms === Infinity ? undefined : setTimeout(() => { this.wake = null; done(true); }, ms);
      this.wake = () => { clearTimeout(timer); this.wake = null; done(false); };
    });
  }
}
