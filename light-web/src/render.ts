/** FEAT-070, FEAT-080 — dessin d'une image YUV 4:2:0 en WebGL 2, avec les shaders et l'ordre des passes de LMP Light (`LightVideoView`). */
import vertex from "../../light/src/main/assets/shaders/light_vertex.vert";
import yuv from "../../light/src/main/assets/shaders/yuv_render.frag";
import source from "../../light/src/main/assets/shaders/anime90s_source.frag";
import upscale from "../../light/src/main/assets/shaders/anime90s_upscale2x.frag";
import leger from "../../light/src/main/assets/shaders/light.frag";
import motion from "../../light/src/main/assets/shaders/yuv_motion.frag";
import grain from "../../light/src/main/assets/shaders/grain_temporal.frag";
import screen from "../../light/src/main/assets/shaders/light_screen.frag";
import sharpen from "../../light/src/main/assets/shaders/film_sharpen.frag";
import fsr from "../../plus/src/main/assets/shaders/fsr_easu.frag";
import { FieldChooser, FieldHistory, follows, GrainHistory, LumaGrid, SoftEdges, WholeFrames, type Seen } from "./core/fields.ts";
import { Anime4k, type Pass as Program, type Surface as Target } from "./anime4k.ts";
import { ANIME_90S, BELOW, FILM, GAMUT_NTSC, GAMUT_PAL, IDENTITY, LABELS, LEGER, LEVELS, rungName, screenMatrix, upscaleScissorRect, type Level, type Profile, type Rung } from "./core/image.ts";
import type { Frame } from "./protocol.ts";

// = LightVideoView : BT.601 et BT.709, plage limitée, par colonnes
const BT601 = [1.164, 1.164, 1.164, 0, -0.392, 2.017, 1.596, -0.813, 0];
const BT709 = [1.164, 1.164, 1.164, 0, -0.213, 2.112, 1.793, -0.533, 0];
/** 1er sommet du rectangle : vers l'écran, la 1re ligne de l'image est en haut ; vers une texture, elle est en bas. */
const TO_SCREEN = 0, TO_TEXTURE = 4;

/** Même shader, compilé avec une variante (`#define` juste après `#version`). */
const variant = (text: string, name: string) => text.replace("\n", `\n#define ${name}\n`);
/** Compléments d'un filtre : refusés par le navigateur, l'image se fait sans eux. */
const EXTRAS = {
  comb: ["zones fixes des images entrelacées", variant(yuv, "HISTORY")], motion: ["zones fixes des images entrelacées", motion], grain: ["réduction du grain", grain],
  next: ["trames de l'image suivante", variant(variant(yuv, "NEXT"), "HISTORY")], motionNext: ["trames de l'image suivante", variant(motion, "NEXT")], grainNext: ["grain d'après l'image suivante", variant(grain, "NEXT")],
  wide: ["grain des images entrelacées", variant(source, "WIDE")], vertical: ["piqué vertical", variant(source, "VERTICAL")],
} as const;
type Extra = keyof typeof EXTRAS;

/** Filtres qui partent de l'image nettoyée d'`Anime 90s`. */
const rich = (p: Profile) => p === "anime90s" || p === "anime4k";
/** Filtres débruités d'après l'image d'avant. */
const grainy = (p: Profile) => rich(p) || p === "film";

export class Renderer {
  private gl: WebGL2RenderingContext;
  private canvas: HTMLCanvasElement;
  /** Plans Y, U, V de l'image à l'écran, de celle d'avant, et de la suivante. */
  private planes: WebGLTexture[]; private before: WebGLTexture[]; private after: WebGLTexture[];
  private direct: Program;
  private anime: { source: Program; upscale: Program } | null = null;
  private light: Program | null = null;
  /** FEAT-108 : netteté et agrandissement de `Film / série` ; au cran allégé, la netteté seule. */
  private film: { sharpen: Program; upscale: Program | null } | null = null;
  /** FEAT-098 : moteur d'Anime4K, créé au premier usage ; niveau montré (`Film / série` aussi) ; niveau en préparation, le filtre d'avant restant à l'écran. */
  private engine: Anime4k | null = null; private level: Level = "complet"; private next: Level | null = null;
  private extras = new Map<Extra, Program | null>();
  /** Carte de mouvement, et les deux dernières images débruitées. */
  /** Cartes de mouvement : sans, puis avec l'image suivante (deux canaux suffisent à la première, lue à chaque point). */
  private motions: (Target | null)[] = [null, null]; private map: Target | null = null; private grains: Target[] = []; private grainShown = 0; private grainAlone = false;
  private chooser = new FieldChooser(); private whole = new WholeFrames(); private soft = new SoftEdges(); private history = new FieldHistory(); private grain = new GrainHistory(); private lumaGrid = new LumaGrid(); private aheadGrid = new LumaGrid();
  /** FEAT-100 : quantificateur de chaque macrobloc de l'image à l'écran. */
  private quant: WebGLTexture; private quants: Uint8Array | null = null; private quantSent = false;
  /** Image dont les plans sont dans [after] ; elle complète celle à l'écran (FEAT-099), et aussi ses trames. */
  private ahead: Frame | null = null; private nextUsable = false; private nextFields = false; private keptFirst = true;
  /** L'image d'avant dit quelles zones de celle-ci sont fixes. */
  private comparable = false;
  /** Part de l'image montrée d'origine, à gauche (« Avant / Après ») ; null : aucune. */
  private split: number | null = null;
  private original = false; private smpte = true;
  /** Dessin d'une image entrelacée complétée par la suivante, mesuré par [prepare] (ms) ; 0 : pas mesuré. */
  nextMs = 0;
  /** FEAT-099 : l'appareil dessine ce chemin en une demi-image PAL au plus. Sinon la page s'en passe : mieux vaut le rendu d'avant que des images perdues. */
  get affordsNext() { return this.nextMs <= 20; }
  /** Images désentrelacées, entières malgré leur marque, trame basse, sans image d'avant, tissées, avec image suivante : pour le journal. */
  counts = { fields: 0, whole: 0, bottom: 0, alone: 0, sharp: 0, weave: 0, next: 0 };
  private screen: Program | null = null;
  private targets: Target[] = [];
  private width = 0;
  private height = 0;
  private bt709 = false;
  private field: 0 | 1 | 2 | 3 | 4 = 0;
  private wanted: Profile = "puriste";
  /** Filtre [refused] refusé par le navigateur : la page passe à [now]. */
  onRefused: (reason: string, now: Profile, refused: Profile) => void = () => {};
  /** Niveau d'Anime4K ou de Film / série refusé : [now] le remplace. */
  onLevel: (reason: string, now: Rung) => void = () => {};
  /** Anime4K vient d'arriver à l'écran. */
  onReady: (level: Level) => void = () => {};
  /** Complément refusé : le filtre continue sans lui. */
  onReduced: (what: string) => void = () => {};

  constructor(canvas: HTMLCanvasElement) {
    const gl = canvas.getContext("webgl2", { alpha: false, antialias: false, depth: false, stencil: false });
    if (!gl) throw new Error("WebGL 2 indisponible dans ce navigateur");
    this.gl = gl; this.canvas = canvas;
    this.direct = this.build(yuv);
    // x, y, s, t : deux rectangles, vers l'écran puis vers une texture
    gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 0, 1, 1, -1, 1, 1, -1, 1, 0, 0, 1, 1, 1, 0,
      -1, -1, 0, 0, 1, -1, 1, 0, -1, 1, 0, 1, 1, 1, 1, 1]), gl.STATIC_DRAW);
    for (const i of [0, 1]) { gl.enableVertexAttribArray(i); gl.vertexAttribPointer(i, 2, gl.FLOAT, false, 16, i * 8); }
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
    this.quant = gl.createTexture()!; this.bind(0, this.quant); gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, 1, 1, 0, gl.RED, gl.UNSIGNED_BYTE, null); this.smooth();
    [this.planes, this.before, this.after] = [0, 1, 2].map(() => [0, 1, 2].map(() => gl.createTexture()!)) as [WebGLTexture[], WebGLTexture[], WebGLTexture[]];
  }

  /** Filtre demandé ; [preparing] : pas encore à l'écran. */
  get profile(): Profile { return this.next ? "anime4k" : this.wanted; }
  get preparing(): boolean { return this.next !== null; }

  /** Change de profil et redessine l'image affichée. `Anime4K` pas encore compilé : [advance] l'amène, image par image. */
  setProfile(p: Profile, level: Level = "complet") {
    this.next = null; this.engine?.abandon();
    if (p === "anime4k") {
      if (!this.anime4k().compiled(level)) { this.next = level; return; }
      this.level = level; if (this.width) this.trim();
    } else { this.engine?.release(); if (p === "film") this.level = level; }
    this.wanted = p;
    if (p === "puriste") { this.release(); this.split = null; }
    if (!grainy(p)) this.releaseGrain();
    this.redraw();
  }
  private anime4k() {
    return (this.engine ??= new Anime4k({ gl: this.gl, compile: (text) => this.compile(text), drop: (all) => this.drop(all), bind: (unit, texture) => this.bind(unit, texture),
      target: (width, height, format) => this.target(width, height, format), pass: (p, to, set) => this.pass(p, to, IDENTITY, set) }));
  }
  private trim() { try { this.engine!.hold(this.level, this.width, this.height, true); } catch { /* refusé de nouveau, et dit, par redraw */ } }
  /** FEAT-098 S3 — un pas de la préparation d'`Anime4K` : au plus un programme par appel ; [wait] : tout, page figée. */
  advance(wait = false) {
    if (!this.next || !this.width) return;
    const level = this.next, gl = this.gl;
    try {
      this.anime ??= { source: this.build(source), upscale: this.build(upscale) }; this.ensureTargets(3);
      const [, clean, twice] = this.targets as [Target, Target, Target];
      if (wait) this.anime4k().prepareNow(level, clean, twice); else if (!this.anime4k().prepare(level, clean, twice)) return;
    } catch (e) { if (!gl.isContextLost()) { this.refuse(level, e); if (wait) this.advance(true); } return; }
    this.next = null; this.wanted = "anime4k"; this.level = level;
    this.trim(); this.engine!.forget(level);
    this.redraw(); this.onReady(level);
  }
  /** Niveau refusé (S7) : le suivant se prépare derrière `Anime 90s`, ou `Anime 90s` reste. */
  private refuse(level: Level, e: unknown) {
    const reason = `${rungName({ profile: "anime4k", level })} : ${(e as Error).message}`, lower = LEVELS[LEVELS.indexOf(level) + 1] ?? null;
    this.engine?.abandon(); this.engine?.release();
    if (this.wanted === "anime4k" || !lower) this.wanted = "anime90s";
    this.next = lower;
    if (lower) this.onLevel(reason, { profile: "anime4k", level: lower }); else { this.redraw(); this.onRefused(reason, "anime90s", "anime4k"); }
  }
  /** « Avant / Après », « Maintenir : Original », proportions. */
  setSplit(at: number | null) { this.split = this.profile === "puriste" ? null : at; this.redraw(); }
  setOriginal(on: boolean) { this.original = on; this.redraw(); }
  setSmpte(on: boolean) { this.smpte = on; this.redraw(); }

  /** Mesures du décodeur, dès leur arrivée : la trame se choisit avec 9 images d'avance. */
  seen(all: Seen[]) { for (const s of all) { this.whole.decoded(s.pts, s.votes); this.chooser.decoded(s.pts, s.votes); this.soft.decoded(s.edges); } }
  /** Saut : l'image suivante n'emprunte rien. */
  seek() { this.chooser.reset(); this.whole.reset(); this.history.reset(); this.grain.seek(); }
  /** Autre titre : tout est à mesurer de nouveau. */
  forget() { this.seek(); this.whole.forget(); this.soft.forget(); }

  /** Dessine une image noire par toutes les passes : la 1re compilation fige l'image ≈ 1 s sur iPhone, autant que ce soit avant la lecture. */
  prepare() {
    const profile = this.profile, level = this.next ?? this.level, y = 720 * 480, buffer = new ArrayBuffer(y * 1.5);
    new Uint8Array(buffer).fill(16, 0, y).fill(128, y);
    this.next = null; const refused = new Set<Profile>();
    const tell = this.onRefused, say = this.onLevel; let filmLevel: Level = level;
    this.onRefused = (reason, now, from) => { refused.add(from); tell(reason, now, from); };
    this.onLevel = (reason, now) => { if (now.profile === "film") filmLevel = now.level; say(reason, now); };
    const tried = new Set<string>(), reduced = this.onReduced;
    this.onReduced = (what) => { if (!tried.has(what)) reduced(what); tried.add(what); };
    let pts = 0;
    const black = (field: 0 | 1): Frame => ({ buffer, width: 720, height: 480, pts: (pts += 3_000), duration: 0, bt709: false, field });
    for (const p of ["puriste", "leger", "film", "anime90s"] as const) {
      this.level = "complet";
      for (const [field, next] of [[0, false], [0, true], [1, true], [1, true], [1, true], [1, false]] as const) {
        if (refused.has(p)) break;
        this.wanted = p; const now = black(field); this.draw(now, next ? { ...now, pts: pts + 3_000 } : null);   // sans suivante aussi : avant un changement de plan
      }
    }
    this.extra("vertical");
    this.wanted = "puriste"; this.nextMs = Infinity;
    for (let i = 0; i < 3; i++) {                                                            // la plus courte de trois ; la lecture d'un point attend le GPU
      const now = black(1), from = performance.now(); this.draw(now, { ...now, pts: pts + 3_000 });
      this.gl.readPixels(0, 0, 1, 1, this.gl.RGBA, this.gl.UNSIGNED_BYTE, new Uint8Array(4)); this.nextMs = Math.min(this.nextMs, performance.now() - from);
    }
    this.onReduced = reduced; this.forget(); this.soft.strength = 0; this.counts = { fields: 0, whole: 0, bottom: 0, alone: 0, sharp: 0, weave: 0, next: 0 };
    this.onRefused = tell; this.onLevel = say;
    let kept = profile; while (refused.has(rich(kept) ? "anime90s" : kept)) kept = BELOW[kept]!;
    this.setProfile(kept, kept === "film" ? filmLevel : level); this.advance(true);
    this.gl.flush();
  }

  /** Complément [name], ou null s'il est refusé (dit une fois). */
  private extra(name: Extra): Program | null {
    let p = this.extras.get(name);
    if (p === undefined) {
      try { p = this.build(EXTRAS[name][1]); } catch (e) { p = null; this.reduce(name, e); }
      this.extras.set(name, p);
    }
    return p;
  }
  private reduce(name: Extra, e: unknown) { this.extras.set(name, null); if (!this.gl.isContextLost()) this.onReduced(`${EXTRAS[name][0]} : ${(e as Error).message}`); }

  private build(fragment: string): Program { return this.compile(fragment).finish(); }
  /** Lance la compilation ; `finish` l'attend. */
  private compile(fragment: string) {
    const gl = this.gl, program = gl.createProgram()!, shaders: WebGLShader[] = [];
    for (const [type, text] of [[gl.VERTEX_SHADER, vertex], [gl.FRAGMENT_SHADER, fragment]] as const) {
      const s = gl.createShader(type)!;
      gl.shaderSource(s, text); gl.compileShader(s);
      gl.attachShader(program, s); shaders.push(s);
    }
    gl.linkProgram(program);
    const finish = (): Program => {
      const linked = gl.getProgramParameter(program, gl.LINK_STATUS), wrong = linked ? undefined : shaders.find((s) => !gl.getShaderParameter(s, gl.COMPILE_STATUS));
      const said = linked ? "" : wrong ? gl.getShaderInfoLog(wrong) : gl.getProgramInfoLog(program);
      for (const s of shaders) gl.deleteShader(s);
      if (!linked) { gl.deleteProgram(program); throw new Error(`filtre d'image : ${said}`); }
      const known = new Map<string, WebGLUniformLocation | null>();
      return { program, at: (name) => { let l = known.get(name); if (l === undefined) known.set(name, l = gl.getUniformLocation(program, name)); return l; } };
    };
    return { program, finish };
  }

  private bind(unit: number, texture: WebGLTexture) { this.gl.activeTexture(this.gl.TEXTURE0 + unit); this.gl.bindTexture(this.gl.TEXTURE_2D, texture); }
  private smooth() {
    const gl = this.gl;
    for (const p of [gl.TEXTURE_MIN_FILTER, gl.TEXTURE_MAG_FILTER]) gl.texParameteri(gl.TEXTURE_2D, p, gl.LINEAR);
    for (const p of [gl.TEXTURE_WRAP_S, gl.TEXTURE_WRAP_T]) gl.texParameteri(gl.TEXTURE_2D, p, gl.CLAMP_TO_EDGE);
  }

  private drop(all: Target[]) { for (const t of all) { this.gl.deleteFramebuffer(t.buffer); this.gl.deleteTexture(t.texture); } }
  private release() { this.drop(this.targets); this.targets = []; }
  private releaseGrain() { this.drop(this.grains); this.grains = []; this.grain.forget(); }
  /** Texture où dessiner ; [levels] > 1 : avec ses moyennes. */
  private target(width: number, height: number, format: number, levels = 1): Target {
    const gl = this.gl, t = { texture: gl.createTexture()!, buffer: gl.createFramebuffer()!, width, height };
    this.bind(0, t.texture);
    gl.texStorage2D(gl.TEXTURE_2D, levels, format, width, height);
    this.smooth();
    if (levels > 1) gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_NEAREST);
    gl.bindFramebuffer(gl.FRAMEBUFFER, t.buffer);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t.texture, 0);
    if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) { this.drop([t]); throw new Error("mémoire d'image refusée"); }
    return t;
  }

  /** Les [n] premières de : image convertie (10 bits si supporté), image filtrée (10 bits si supporté), image 2× (RGBA8), autre image 2× (`Film / série` seul). */
  private ensureTargets(n: number) {
    for (const k of [1, 1, 2, 2].slice(this.targets.length, n)) {
      if (k === 1) {
        try { this.targets.push(this.target(this.width, this.height, this.gl.RGB10_A2)); continue; } catch { /* repli RGBA8 */ }
      }
      this.targets.push(this.target(k * this.width, k * this.height, this.gl.RGBA8));
    }
  }

  /** Plans de [f] dans les textures [to], et sa grille. */
  private upload(f: Frame, to: WebGLTexture[], grid: LumaGrid) {
    const gl = this.gl, c = (f.width + 1) >> 1, ch = (f.height + 1) >> 1, y = f.width * f.height, data = new Uint8Array(f.buffer);
    ([[f.width, f.height, 0], [c, ch, y], [c, ch, y + c * ch]] as const).forEach(([w, h, o], i) => { this.bind(i, to[i]!); gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, w, h, gl.RED, gl.UNSIGNED_BYTE, data, o); });
    grid.sample(f.width, f.height, data.subarray(0, y));
  }

  /** Pendant l'image fixe du départ : envoie la suivante dès son arrivée. Sinon la 1re image jouée en enverrait deux. L'image montrée ne change pas. */
  expect(after: Frame) {
    if (this.ahead || after.width !== this.width || after.height !== this.height) return;
    this.ahead = after; this.upload(after, this.after, this.aheadGrid);
  }

  /** [after] : l'image suivante si elle est déjà décodée ; elle doit rester intacte jusqu'à son tour. */
  draw(f: Frame, after: Frame | null = null) {
    const gl = this.gl;
    if (f.width !== this.width || f.height !== this.height) {
      this.release(); this.releaseGrain(); this.drop(this.motions.filter((x) => x !== null)); this.motions = [null, null]; this.ahead = null;
      const c = (f.width + 1) >> 1, ch = (f.height + 1) >> 1;
      for (const set of [this.planes, this.before, this.after]) set.forEach((p, i) => { this.bind(i, p); gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, i ? c : f.width, i ? ch : f.height, 0, gl.RED, gl.UNSIGNED_BYTE, null); this.smooth(); });
    }
    if (this.ahead === f) {
      [this.before, this.planes, this.after] = [this.planes, this.after, this.before]; [this.lumaGrid, this.aheadGrid] = [this.aheadGrid, this.lumaGrid];
    } else { [this.planes, this.before] = [this.before, this.planes]; this.upload(f, this.planes, this.lumaGrid); }
    this.width = f.width; this.height = f.height; this.bt709 = f.bt709;
    const c = (f.width + 1) >> 1, ch = (f.height + 1) >> 1;                                  // FEAT-100 : à la suite des plans ; envoyé par `Anime 90s` seul
    this.quants = f.quant ? new Uint8Array(f.buffer).slice(f.width * f.height + 2 * c * ch) : null; this.quantSent = false;
    this.ahead = after && after.width === f.width && after.height === f.height ? after : null;
    if (this.ahead) this.upload(this.ahead, this.after, this.aheadGrid);
    this.nextUsable = !!this.ahead && !this.ahead.field === !f.field && follows(f.pts, this.lumaGrid, this.ahead.pts, this.aheadGrid);
    if (this.nextUsable) this.counts.next++;
    // = `DeinterlaceRule` (FEAT-095) : TFF/BFF symétrique, weave par image sans peigne (3/4), trame demandée même pour une image entière
    const alternate = f.field !== 0 && this.chooser.keepBottom(f.pts), entire = f.field !== 0 && this.whole.whole(f.pts);
    const keepTop = f.field === 1 ? !alternate : alternate, fields = f.field !== 0 && !entire;
    if (fields) this.comparable = this.history.followsGrid(f.pts, this.lumaGrid); else { this.history.reset(); this.comparable = false; }
    // FEAT-099 S4 : l'image suivante connue, une image entière isolée est décidée zone par zone ; une suite d'images entières le reste
    this.nextFields = fields && this.comparable && this.nextUsable && !!this.extra("motionNext") && !!this.extra("next");
    const weave = fields && (this.nextFields ? this.chooser.sameRun(f.pts) : this.chooser.sameDrawing(f.pts));
    if (weave) this.nextFields = false;
    this.keptFirst = !alternate;
    this.field = !fields ? 0 : weave ? (keepTop ? 3 : 4) : (keepTop ? 1 : 2);
    this.soft.image(!this.field); this.grain.frameGrid(f.pts, !this.field, this.lumaGrid);
    if (this.field) { this.counts.fields++; if (alternate) this.counts.bottom++; if (weave) this.counts.weave++; if (!this.comparable) this.counts.alone++; } else if (entire) this.counts.whole++;
    if (this.soft.strength > 0) this.counts.sharp++;
    this.redraw();
  }

  /** Redessine la dernière image (écran tourné, réglage changé). */
  redraw() {
    if (!this.width) return;
    if (this.wanted !== "film" || this.level !== "complet") this.drop(this.targets.splice(3));
    while (this.wanted !== "puriste") {
      try {
        if (this.wanted === "film") { if (!this.readyFilm()) return; break; }
        if (rich(this.wanted)) this.anime ??= { source: this.build(source), upscale: this.build(upscale) }; else this.light ??= this.build(leger);
        this.ensureTargets(rich(this.wanted) ? 3 : 2); if (this.wanted === "anime4k") this.anime4k().hold(this.level, this.width, this.height);
        break;
      }
      catch (e) {
        if (this.gl.isContextLost()) return;                                            // la page le dit déjà
        if (this.wanted === "anime4k") { this.refuse(this.level, e); if (this.next) continue; return; }
        const refused = this.wanted; this.wanted = BELOW[refused]!; this.release(); this.releaseGrain();
        if (this.wanted === "puriste") this.split = null;
        this.onRefused(`${LABELS[refused]} : ${(e as Error).message}`, this.wanted, refused);
      }
    }
    const matrix = screenMatrix(this.wanted, this.width, this.smpte);
    if (this.wanted === "puriste" || this.original) { this.drawOriginal(matrix); return; }
    this.drawRgb();
    const out = rich(this.wanted) ? this.drawAnime90s(this.anime!) : this.wanted === "film" ? this.drawFilm(this.film!) : this.drawLight(this.light!);
    if (this.split === null) { this.toScreen(out, matrix); return; }
    const gl = this.gl, x = Math.floor(this.canvas.width * this.split);
    gl.enable(gl.SCISSOR_TEST);
    gl.scissor(0, 0, x, this.canvas.height);
    if (this.field) this.toScreen(this.targets[0]!, matrix); else this.drawYuv(null, matrix);
    gl.scissor(x, 0, this.canvas.width - x, this.canvas.height); this.toScreen(out, matrix);
    gl.disable(gl.SCISSOR_TEST);
  }
  /** Image d'origine : directe, ou reconstruite à la définition du DVD puis agrandie si elle est entrelacée. */
  private drawOriginal(matrix: number[]) {
    if (!this.field) { this.drawYuv(null, matrix); return; }
    this.ensureTargets(1); this.drawRgb(); this.toScreen(this.targets[0]!, matrix);
  }
  /** Image en couleurs à la définition du DVD ; entrelacée, ses zones fixes gardent leurs deux trames (sauf weave 3/4). */
  private drawRgb() {
    const needMotion = this.field === 1 || this.field === 2;
    const next = needMotion && this.nextFields, comb = needMotion && this.comparable && this.extra(next ? "next" : "comb"), moving = comb && this.extra(next ? "motionNext" : "motion"), gl = this.gl;
    if (comb && moving) try {
      const map = (this.motions[next ? 1 : 0] ??= this.target((this.width + 7) >> 3, (this.height + 7) >> 3, next ? gl.RGBA8 : gl.RG8, 3));
      this.map = map; this.pass(moving, map, IDENTITY, (gl, at) => {
        this.bind(0, this.planes[0]!); gl.uniform1i(at("uTexY"), 0); this.bind(1, this.before[0]!); gl.uniform1i(at("uPrevY"), 1); gl.uniform2f(at("uSourceSize"), this.width, this.height);
        if (next) { this.bind(2, this.after[0]!); gl.uniform1i(at("uNextY"), 2); gl.uniform1i(at("uDeinterlace"), this.field); }
      });
      this.bind(0, map.texture); gl.generateMipmap(gl.TEXTURE_2D);
      this.drawYuv(this.targets[0]!, IDENTITY, comb);
      return;
    } catch (e) { this.nextFields = false; this.reduce("comb", e); }
    this.drawYuv(this.targets[0]!, IDENTITY);
  }

  private toScreen(from: Target, matrix: number[]) {
    this.pass(this.screen ??= this.build(screen), null, matrix, (gl, at) => { this.bind(0, from.texture); gl.uniform1i(at("uTexture"), 0); });
  }

  private pass(p: Program, to: Target | null, matrix: number[], set: (gl: WebGL2RenderingContext, at: Program["at"]) => void) {
    const gl = this.gl;
    gl.bindFramebuffer(gl.FRAMEBUFFER, to?.buffer ?? null);
    if (to) gl.invalidateFramebuffer(gl.FRAMEBUFFER, [gl.COLOR_ATTACHMENT0]);                 // entièrement redessinée : rien à relire
    gl.viewport(0, 0, to?.width ?? this.canvas.width, to?.height ?? this.canvas.height);
    gl.useProgram(p.program);
    gl.uniformMatrix4fv(p.at("uTexMatrix"), false, matrix);
    set(gl, p.at);
    gl.drawArrays(gl.TRIANGLE_STRIP, to ? TO_TEXTURE : TO_SCREEN, 4);
  }

  private drawYuv(to: Target | null, matrix: number[], comb: Program | null = null) {
    this.pass(comb ?? this.direct, to, matrix, (gl, at) => {
      ["uTexY", "uTexU", "uTexV"].forEach((name, i) => { this.bind(i, this.planes[i]!); gl.uniform1i(at(name), i); });
      if (comb) { ["uPrevY", "uPrevU", "uPrevV"].forEach((name, i) => { this.bind(3 + i, this.before[i]!); gl.uniform1i(at(name), 3 + i); }); this.bind(6, this.map!.texture); gl.uniform1i(at("uMotion"), 6); }
      if (comb && this.nextFields) { ["uNextY", "uNextU", "uNextV"].forEach((name, i) => { this.bind(7 + i, this.after[i]!); gl.uniform1i(at(name), 7 + i); }); gl.uniform1i(at("uKeptFirst"), this.keptFirst ? 1 : 0); }
      gl.uniformMatrix3fv(at("uColorMatrix"), false, this.bt709 ? BT709 : BT601);
      gl.uniform2f(at("uSourceSize"), this.width, this.height);
      gl.uniform1i(at("uDeinterlace"), this.field);
    });
  }

  private gamut() { return this.height === 576 || this.height === 288 ? GAMUT_PAL : GAMUT_NTSC; }
  private color(gl: WebGL2RenderingContext, at: Program["at"], c: { BLACK_LIFT: number; GAMMA: number; SATURATION: number }) {
    gl.uniform1i(at("uUseColor"), 1); gl.uniform3f(at("uColorGain"), 1, 1, 1);
    gl.uniform1f(at("uBlackLift"), c.BLACK_LIFT); gl.uniform1f(at("uGamma"), c.GAMMA); gl.uniform1f(at("uSaturation"), c.SATURATION);
    gl.uniform1i(at("uUseGamut"), 1); gl.uniformMatrix3fv(at("uGamutMatrix"), false, this.gamut());
  }
  private drawLight(p: Program): Target {
    const [rgb, out] = this.targets as [Target, Target];
    this.pass(p, out, IDENTITY, (gl, at) => {
      this.bind(0, rgb.texture); gl.uniform1i(at("uTexture"), 0); gl.uniform2f(at("uTexelStep"), 1 / this.width, 1 / this.height);
      gl.uniform1f(at("uSharpen"), LEGER.SHARPEN); gl.uniform1f(at("uDitherStrength"), LEGER.DITHER); this.color(gl, at, LEGER);
    });
    return out;
  }
  /** Programmes et textures de `Film / série` ; FSR refusé : cran allégé (S6). Faux : contexte perdu. Une exception refuse le filtre. */
  private readyFilm(): boolean {
    this.film ??= { sharpen: this.build(sharpen), upscale: null };
    this.ensureTargets(2);
    if (this.level === "complet") try { this.light ??= this.build(leger); this.film.upscale ??= this.build(fsr); this.ensureTargets(4); } catch (e) {
      if (this.gl.isContextLost()) return false;
      this.level = "allege"; this.onLevel(`${LABELS.film} : ${(e as Error).message}`, { profile: "film", level: "allege" });
    }
    return true;
  }
  /** FEAT-108 — `Film / série` : grain, netteté et couleurs à la définition du DVD ; au complet, FSR puis netteté bornée en 2×. */
  private drawFilm(p: NonNullable<Renderer["film"]>): Target {
    const [rgb, clean, twice, out] = this.targets as [Target, Target, Target, Target], w = this.width, h = this.height, full = this.level === "complet", from = this.drawGrain(rgb, FILM.GRAIN_STRENGTH);
    this.pass(p.sharpen, clean, IDENTITY, (gl, at) => {
      this.bind(0, from.texture); gl.uniform1i(at("uTexture"), 0); gl.uniform2f(at("uTexelStep"), 1 / w, 1 / h);
      gl.uniform1f(at("uAmount"), full ? FILM.SHARPEN : FILM.SHARPEN_ALONE); gl.uniform1f(at("uRadius"), FILM.SHARPEN_RADIUS); gl.uniform1f(at("uOver"), FILM.SHARPEN_OVER);
      gl.uniform1i(at("uUseGamut"), 1); gl.uniformMatrix3fv(at("uGamutMatrix"), false, this.gamut());
    });
    if (!full) return clean;
    // la première zone déborde de ce que la seconde lit autour
    this.passVisible(p.upscale!, twice, 6, "film", (gl, at) => { this.bind(0, clean.texture); gl.uniform1i(at("uInputTex"), 0); gl.uniform2f(at("uSourceSize"), w, h); });
    this.passVisible(this.light!, out, 4, "film", (gl, at) => {
      this.bind(0, twice.texture); gl.uniform1i(at("uTexture"), 0); gl.uniform2f(at("uTexelStep"), 0.5 / w, 0.5 / h);
      gl.uniform1f(at("uSharpen"), FILM.FINISH_SHARPEN); gl.uniform1f(at("uDitherStrength"), LEGER.DITHER); gl.uniform1i(at("uUseColor"), 0); gl.uniform1i(at("uUseGamut"), 0);
    });
    return out;
  }
  /** Passe 2× limitée à ce que l'écran montre, plus [margin] points. */
  private passVisible(p: Program, to: Target, margin: number, profile: Profile, set: Parameters<Renderer["pass"]>[3]) {
    const gl = this.gl;
    gl.enable(gl.SCISSOR_TEST); gl.scissor(...upscaleScissorRect(this.width, this.height, this.smpte, margin, profile));
    this.pass(p, to, IDENTITY, set);
    gl.disable(gl.SCISSOR_TEST);
  }
  /** Image débruitée d'après celle d'avant, ou [rgb] si le débruitage ne s'applique pas ; [strength] : part de l'image d'avant dans une zone fixe. */
  private drawGrain(rgb: Target, strength: number): Target {
    const p = this.extra("grain");
    if (p && !this.grains.length) try { for (const _ of [0, 1]) this.grains.push(this.target(this.width, this.height, this.gl.RGB10_A2)); } catch (e) { this.releaseGrain(); this.reduce("grain", e); }
    const step = this.grain.step(!!p && this.grains.length === 2);
    if (step === "off") return rgb;
    if (step === "reuse") return this.grainAlone ? rgb : this.grains[this.grainShown]!;
    // sans image d'avant ni suivante, rien n'est débruité : l'image reste telle quelle, sa copie sert à la suivante
    const next = this.nextUsable ? this.extra("grainNext") : null;
    this.grainAlone = step === "start" && !next;
    const old = this.grains[this.grainShown]!, out = this.grains[(this.grainShown = 1 - this.grainShown)]!;
    this.pass(next ?? p!, out, IDENTITY, (gl, at) => {
      this.bind(1, old.texture); gl.uniform1i(at("uHistory"), 1); this.bind(0, rgb.texture); gl.uniform1i(at("uTexture"), 0);
      gl.uniform2f(at("uTexelStep"), 1 / this.width, 1 / this.height);
      gl.uniform1f(at("uStrength"), step === "start" ? 0 : strength);
      if (!next) return;
      ["uNextY", "uNextU", "uNextV"].forEach((name, i) => { this.bind(2 + i, this.after[i]!); gl.uniform1i(at(name), 2 + i); });
      gl.uniformMatrix3fv(at("uColorMatrix"), false, this.bt709 ? BT709 : BT601); gl.uniform2f(at("uNextRow"), 1, 0);          // même sens de lignes que les plans
      gl.uniform1f(at("uChromaShift"), this.field ? 0 : 0.5); gl.uniform1f(at("uAhead"), ANIME_90S.GRAIN_AHEAD);
    });
    return this.grainAlone ? rgb : out;
  }
  private drawAnime90s(p: NonNullable<Renderer["anime"]>): Target {
    const [rgb, clean, twice] = this.targets as [Target, Target, Target], w = this.width, h = this.height, from = this.drawGrain(rgb, this.field ? ANIME_90S.GRAIN_STRENGTH_INTERLACED : ANIME_90S.GRAIN_STRENGTH);
    if (this.quants && !this.quantSent) {
      this.bind(0, this.quant); this.gl.texImage2D(this.gl.TEXTURE_2D, 0, this.gl.R8, (w + 15) >> 4, (h + 15) >> 4, 0, this.gl.RED, this.gl.UNSIGNED_BYTE, this.quants); this.quantSent = true;
    }
    const sharp = !this.field && this.soft.strength > 0 ? this.extra("vertical") : null, wide = this.field ? this.extra("wide") : null;
    this.pass(wide ?? sharp ?? p.source, clean, IDENTITY, (gl, at) => {
      this.bind(0, from.texture); gl.uniform1i(at("uTexture"), 0);
      gl.uniform2f(at("uSourceSize"), w, h); gl.uniform2f(at("uTexelStep"), 1 / w, 1 / h);
      gl.uniform1f(at("uDeblockStrength"), ANIME_90S.DEBLOCK_STRENGTH);
      gl.uniform1f(at("uDebandStrength"), ANIME_90S.DEBAND_STRENGTH);
      gl.uniform1f(at("uChromaSharpen"), ANIME_90S.CHROMA_SHARPEN);
      if (sharp) gl.uniform1f(at("uVertical"), this.soft.strength * ANIME_90S.VERTICAL_SHARPEN);
      gl.uniform1i(at("uBt709"), this.bt709 ? 1 : 0);
      this.bind(1, this.quant); gl.uniform1i(at("uQuant"), 1); gl.uniform1i(at("uHasQuant"), this.quants ? 1 : 0); gl.uniform2f(at("uQuantRow"), 1, 0);
      this.color(gl, at, ANIME_90S);
    });
    if (this.wanted === "anime4k") return this.anime4k().draw(this.level, clean, twice);
    this.passVisible(p.upscale, twice, 4, "anime90s", (gl, at) => { this.bind(0, clean.texture); gl.uniform1i(at("uTexture"), 0); gl.uniform2f(at("uSourceSize"), w, h); });
    return twice;
  }

  /** Plus grande image au rapport [aspect] dans la zone donnée (points CSS). */
  fit(width: number, height: number, aspect: number) {
    const w = Math.min(width, height * aspect), h = w / aspect, k = devicePixelRatio || 1;
    this.canvas.style.width = `${w}px`; this.canvas.style.height = `${h}px`;
    this.canvas.width = Math.round(w * k); this.canvas.height = Math.round(h * k);
    this.redraw();
  }
}
