/** FEAT-070 — dessin d'une image YUV 4:2:0 en WebGL 2, avec les shaders de LMP Light : profils Puriste et Anime 90s. */
import vertex from "../../light/src/main/assets/shaders/light_vertex.vert";
import yuv from "../../light/src/main/assets/shaders/yuv_render.frag";
import source from "../../light/src/main/assets/shaders/anime90s_source.frag";
import upscale from "../../light/src/main/assets/shaders/anime90s_upscale2x.frag";
import screen from "../../light/src/main/assets/shaders/light_screen.frag";
import { ANIME_90S, GAMUT_NTSC, GAMUT_PAL, IDENTITY, screenMatrix, type Profile } from "./core/image.ts";
import type { Field } from "./core/decoder.ts";
import type { Frame } from "./protocol.ts";

// = LightVideoView : BT.601 et BT.709, plage limitée, par colonnes
const BT601 = [1.164, 1.164, 1.164, 0, -0.392, 2.017, 1.596, -0.813, 0];
const BT709 = [1.164, 1.164, 1.164, 0, -0.213, 2.112, 1.793, -0.533, 0];
/** 1er sommet du rectangle : vers l'écran, la 1re ligne de l'image est en haut ; vers une texture, elle est en bas. */
const TO_SCREEN = 0, TO_TEXTURE = 4;

interface Program { program: WebGLProgram; at: (name: string) => WebGLUniformLocation | null }
interface Target { texture: WebGLTexture; buffer: WebGLFramebuffer; width: number; height: number }

export class Renderer {
  private gl: WebGL2RenderingContext;
  private canvas: HTMLCanvasElement;
  private planes: WebGLTexture[];
  private direct: Program;
  private anime: { source: Program; upscale: Program } | null = null;
  private screen: Program | null = null;
  private targets: Target[] = [];
  private width = 0;
  private height = 0;
  private bt709 = false;
  private field: Field = 0;
  private wanted: Profile = "puriste";
  /** Anime 90s refusé par le navigateur : la page reste en Puriste. */
  onRefused: (reason: string) => void = () => {};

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
    this.planes = [0, 1, 2].map(() => gl.createTexture()!);
  }

  get profile(): Profile { return this.wanted; }

  /** Change de profil et redessine l'image affichée. */
  setProfile(p: Profile) {
    this.wanted = p;
    if (p === "puriste") this.release();
    this.redraw();
  }

  /** Dessine une image noire par toutes les passes : la 1re compilation fige l'image ≈ 1 s sur iPhone, autant que ce soit avant la lecture. */
  prepare() {
    const profile = this.wanted, y = 720 * 480, buffer = new ArrayBuffer(y * 1.5);
    new Uint8Array(buffer).fill(16, 0, y).fill(128, y);
    let refused = false;
    const tell = this.onRefused;
    this.onRefused = (reason) => { refused = true; tell(reason); };
    for (const [p, field] of [["puriste", 0], ["puriste", 1], ["anime90s", 0], ["anime90s", 1]] as const) { this.wanted = p; this.draw({ buffer, width: 720, height: 480, pts: 0, duration: 0, bt709: false, field }); }
    this.onRefused = tell;
    this.setProfile(refused ? "puriste" : profile);
    this.gl.flush();
  }

  private build(fragment: string): Program {
    const gl = this.gl, program = gl.createProgram()!;
    for (const [type, text] of [[gl.VERTEX_SHADER, vertex], [gl.FRAGMENT_SHADER, fragment]] as const) {
      const s = gl.createShader(type)!;
      gl.shaderSource(s, text); gl.compileShader(s);
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(`filtre d'image : ${gl.getShaderInfoLog(s)}`);
      gl.attachShader(program, s); gl.deleteShader(s);
    }
    gl.linkProgram(program);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error(`filtre d'image : ${gl.getProgramInfoLog(program)}`);
    const known = new Map<string, WebGLUniformLocation | null>();
    return { program, at: (name) => { let l = known.get(name); if (l === undefined) known.set(name, l = gl.getUniformLocation(program, name)); return l; } };
  }

  private bind(unit: number, texture: WebGLTexture) { this.gl.activeTexture(this.gl.TEXTURE0 + unit); this.gl.bindTexture(this.gl.TEXTURE_2D, texture); }
  private smooth() {
    const gl = this.gl;
    for (const p of [gl.TEXTURE_MIN_FILTER, gl.TEXTURE_MAG_FILTER]) gl.texParameteri(gl.TEXTURE_2D, p, gl.LINEAR);
    for (const p of [gl.TEXTURE_WRAP_S, gl.TEXTURE_WRAP_T]) gl.texParameteri(gl.TEXTURE_2D, p, gl.CLAMP_TO_EDGE);
  }

  private release() {
    for (const t of this.targets) { this.gl.deleteFramebuffer(t.buffer); this.gl.deleteTexture(t.texture); }
    this.targets = [];
  }

  /** Les [n] premières de : image convertie, image filtrée (définition du DVD), image 2×. */
  private ensureTargets(n: number) {
    const gl = this.gl;
    for (const k of [1, 1, 2].slice(this.targets.length, n)) {
      const t = { texture: gl.createTexture()!, buffer: gl.createFramebuffer()!, width: k * this.width, height: k * this.height };
      this.targets.push(t);
      this.bind(0, t.texture);
      gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA8, t.width, t.height, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
      this.smooth();
      gl.bindFramebuffer(gl.FRAMEBUFFER, t.buffer);
      gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t.texture, 0);
      if (gl.checkFramebufferStatus(gl.FRAMEBUFFER) !== gl.FRAMEBUFFER_COMPLETE) throw new Error("mémoire d'image refusée");
    }
  }

  draw(f: Frame) {
    const gl = this.gl, c = (f.width + 1) >> 1, ch = (f.height + 1) >> 1, y = f.width * f.height, data = new Uint8Array(f.buffer);
    const fresh = f.width !== this.width || f.height !== this.height;
    if (fresh) this.release();
    ([[f.width, f.height, 0], [c, ch, y], [c, ch, y + c * ch]] as const).forEach(([w, h, o], i) => {
      this.bind(i, this.planes[i]!);
      if (fresh) { gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, w, h, 0, gl.RED, gl.UNSIGNED_BYTE, null); this.smooth(); }
      gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, w, h, gl.RED, gl.UNSIGNED_BYTE, data, o);
    });
    this.width = f.width; this.height = f.height; this.bt709 = f.bt709; this.field = f.field;
    this.redraw();
  }

  /** Redessine la dernière image (écran tourné, profil changé). */
  redraw() {
    if (!this.width) return;
    if (this.wanted === "anime90s") {
      try {
        this.anime ??= { source: this.build(source), upscale: this.build(upscale) };
        this.ensureTargets(3);
        this.drawAnime90s(this.anime);
        return;
      } catch (e) {
        if (this.gl.isContextLost()) return;                                            // la page le dit déjà
        this.wanted = "puriste"; this.release();
        this.onRefused((e as Error).message);
      }
    }
    const matrix = screenMatrix("puriste", this.width);
    if (!this.field) { this.drawYuv(null, matrix); return; }
    // image entrelacée : reconstruite à la définition du DVD, puis agrandie (= `LightVideoView`)
    this.ensureTargets(1);
    this.drawYuv(this.targets[0]!, IDENTITY);
    this.toScreen(this.targets[0]!, matrix);
  }

  private toScreen(from: Target, matrix: number[]) {
    this.pass(this.screen ??= this.build(screen), null, matrix, (gl, at) => { this.bind(0, from.texture); gl.uniform1i(at("uTexture"), 0); });
  }

  private pass(p: Program, to: Target | null, matrix: number[], set: (gl: WebGL2RenderingContext, at: Program["at"]) => void) {
    const gl = this.gl;
    gl.bindFramebuffer(gl.FRAMEBUFFER, to?.buffer ?? null);
    gl.viewport(0, 0, to?.width ?? this.canvas.width, to?.height ?? this.canvas.height);
    gl.useProgram(p.program);
    gl.uniformMatrix4fv(p.at("uTexMatrix"), false, matrix);
    set(gl, p.at);
    gl.drawArrays(gl.TRIANGLE_STRIP, to ? TO_TEXTURE : TO_SCREEN, 4);
  }

  private drawYuv(to: Target | null, matrix: number[]) {
    this.pass(this.direct, to, matrix, (gl, at) => {
      ["uTexY", "uTexU", "uTexV"].forEach((name, i) => { this.bind(i, this.planes[i]!); gl.uniform1i(at(name), i); });
      gl.uniformMatrix3fv(at("uColorMatrix"), false, this.bt709 ? BT709 : BT601);
      gl.uniform2f(at("uSourceSize"), this.width, this.height);
      gl.uniform1i(at("uDeinterlace"), this.field);
    });
  }

  /** = `LightVideoView`, sans la réduction du grain (hors périmètre de l'essai). */
  private drawAnime90s(p: NonNullable<Renderer["anime"]>) {
    const [rgb, clean, twice] = this.targets as [Target, Target, Target], w = this.width, h = this.height;
    this.drawYuv(rgb, IDENTITY);
    this.pass(p.source, clean, IDENTITY, (gl, at) => {
      this.bind(0, rgb.texture); gl.uniform1i(at("uTexture"), 0);
      gl.uniform2f(at("uSourceSize"), w, h); gl.uniform2f(at("uTexelStep"), 1 / w, 1 / h);
      gl.uniform1f(at("uDeblockStrength"), ANIME_90S.DEBLOCK_STRENGTH);
      gl.uniform1f(at("uDebandStrength"), ANIME_90S.DEBAND_STRENGTH);
      gl.uniform1f(at("uChromaSharpen"), ANIME_90S.CHROMA_SHARPEN);
      gl.uniform1i(at("uUseColor"), 1); gl.uniform3f(at("uColorGain"), 1, 1, 1);
      gl.uniform1f(at("uBlackLift"), ANIME_90S.BLACK_LIFT);
      gl.uniform1f(at("uGamma"), ANIME_90S.GAMMA);
      gl.uniform1f(at("uSaturation"), ANIME_90S.SATURATION);
      gl.uniform1i(at("uUseGamut"), 1);
      gl.uniformMatrix3fv(at("uGamutMatrix"), false, h === 576 || h === 288 ? GAMUT_PAL : GAMUT_NTSC);
    });
    this.pass(p.upscale, twice, IDENTITY, (gl, at) => {
      this.bind(0, clean.texture); gl.uniform1i(at("uTexture"), 0); gl.uniform2f(at("uSourceSize"), w, h);
    });
    this.toScreen(twice, screenMatrix("anime90s", w));
  }

  /** Plus grande image au rapport [aspect] dans la zone donnée (points CSS). */
  fit(width: number, height: number, aspect: number) {
    const w = Math.min(width, height * aspect), h = w / aspect, k = devicePixelRatio || 1;
    this.canvas.style.width = `${w}px`; this.canvas.style.height = `${h}px`;
    this.canvas.width = Math.round(w * k); this.canvas.height = Math.round(h * k);
    this.redraw();
  }
}
