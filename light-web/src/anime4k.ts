/** FEAT-098 — Anime4K : Restore (nettoie à la définition du DVD) puis CNN ×2 (double la définition), en trois niveaux. */
import { CNN_M, CNN_VL, RESTORE_M, RESTORE_VL } from "./anime4kshaders.ts";
import type { Level } from "./core/image.ts";

export interface Pass { program: WebGLProgram; at: (name: string) => WebGLUniformLocation | null }
export interface Surface { texture: WebGLTexture; buffer: WebGLFramebuffer; width: number; height: number }
/** Ce que le moteur emprunte au dessin de la page. */
export interface Host {
  gl: WebGL2RenderingContext;
  /** Lance la compilation, sans attendre ; [finish] attend et rend le programme, ou lève l'erreur. */
  compile(fragment: string): { program: WebGLProgram; finish: () => Pass };
  target(width: number, height: number, format: number): Surface;
  drop(all: Surface[]): void;
  bind(unit: number, texture: WebGLTexture): void;
  pass(p: Pass, to: Surface, set: (gl: WebGL2RenderingContext, at: Pass["at"]) => void): void;
}

interface Net { passes: string[]; /** Texture écrite par chaque passe, sauf la dernière. */ names: string[] }
/** Noms des textures : [depth] couches de [width] textures, puis [last] textures de sortie. */
const net = (passes: string[], width: number, depth: number, last: number): Net => ({
  passes, names: [...Array.from({ length: depth * width }, (_, k) => `conv2d${k < width ? "" : `_${Math.floor(k / width)}`}_tf${k % width || ""}`), ...Array.from({ length: last }, (_, k) => `conv2d_last_tf${k || ""}`)],
});
const NETS: Record<Level, Net[]> = {
  complet: [net(RESTORE_VL, 2, 8, 0), net(CNN_VL, 2, 7, 3)],
  moyen: [net(RESTORE_M, 1, 7, 0), net(CNN_M, 1, 7, 1)],
  allege: [net(RESTORE_M, 1, 7, 0)],
};
const layersOf = (l: Level) => Math.max(...NETS[l].map((n) => n.names.length));

export class Anime4k {
  private host: Host;
  private programs = new Map<string, Pass>();
  private pending: { text: string; program: WebGLProgram; finish: () => Pass } | null = null;
  private layers: Surface[] = []; private restored: Surface | null = null;
  private readonly parallel: { COMPLETION_STATUS_KHR: number } | null;
  private floats: boolean | null = null;

  constructor(host: Host) { this.host = host; this.parallel = host.gl.getExtension("KHR_parallel_shader_compile"); }

  /** Textures de [level] à cette taille ; [trim] rend celles qu'un autre niveau avait en plus. */
  hold(level: Level, width: number, height: number, trim = false) {
    const { gl } = this.host, n = layersOf(level);
    this.floats ??= !!(gl.getExtension("EXT_color_buffer_float") ?? gl.getExtension("EXT_color_buffer_half_float"));
    if (!this.floats) throw new Error("textures à virgule refusées");
    if (this.restored && (this.restored.width !== width || this.restored.height !== height)) this.release();
    if (trim) this.host.drop(this.layers.splice(n));
    try {
      this.restored ??= this.host.target(width, height, gl.RGBA8);
      while (this.layers.length < n) this.layers.push(this.host.target(width, height, gl.RGBA16F));
    } catch (e) { this.release(); throw e; }
  }

  /**
   * Avance vers [level], prêt quand la réponse est vraie : au plus une compilation lancée par appel, et jamais d'attente quand le
   * navigateur compile à part. Chaque passe dessine une fois de [from] vers [out] : Safari ne finit de compiler qu'au premier dessin.
   */
  prepare(level: Level, from: Surface, out: Surface): boolean {
    this.hold(level, from.width, from.height);
    const { gl } = this.host;
    for (const n of NETS[level]) for (let i = 0; i < n.passes.length; i++) {
      const text = n.passes[i]!;
      if (this.programs.has(text)) continue;
      if (this.pending?.text !== text) { this.abandon(); this.pending = { text, ...this.host.compile(text) }; return false; }
      if (this.parallel && !gl.getProgramParameter(this.pending.program, this.parallel.COMPLETION_STATUS_KHR)) return false;
      this.adopt(n, i, from, out);
    }
    return true;
  }
  /** Prêt en une fois, page figée : tout se compile en même temps. */
  prepareNow(level: Level, from: Surface, out: Surface) {
    this.hold(level, from.width, from.height);
    const started = new Map(NETS[level].flatMap((n) => n.passes).filter((t) => !this.programs.has(t) && this.pending?.text !== t).map((t) => [t, this.host.compile(t)] as const));
    try {
      for (const n of NETS[level]) n.passes.forEach((text, i) => {
        if (this.programs.has(text)) return;
        const mine = started.get(text); if (mine) { this.abandon(); this.pending = { text, ...mine }; started.delete(text); }
        this.adopt(n, i, from, out);
      });
    } finally { for (const { program } of started.values()) this.host.gl.deleteProgram(program); }
  }
  private adopt(n: Net, i: number, from: Surface, out: Surface) {
    const { text, finish } = this.pending!; this.pending = null;
    this.programs.set(text, finish());
    this.run(n, i, from, out);
  }
  /** Oublie la compilation en cours. */
  abandon() { if (this.pending) this.host.gl.deleteProgram(this.pending.program); this.pending = null; }

  private run(n: Net, i: number, main: Surface, out: Surface) {
    this.host.pass(this.programs.get(n.passes[i]!)!, i < n.names.length ? this.layers[i]! : out, (gl, at) => {
      let unit = 0;
      ["MAIN", ...n.names].forEach((name, k) => {
        const l = at(`u_${name}`); if (l === null) return;
        this.host.bind(unit, k ? this.layers[k - 1]!.texture : main.texture); gl.uniform1i(l, unit++);
      });
      gl.uniform2f(at("uSourceSize"), main.width, main.height);
    });
  }

  /** Dessine [from] par [level] ; [twice] : image 2×. Rend l'image à montrer. */
  draw(level: Level, from: Surface, twice: Surface): Surface {
    this.hold(level, from.width, from.height);
    let main = from;
    NETS[level].forEach((n, k) => { const out = k ? twice : this.restored!; for (let i = 0; i < n.passes.length; i++) this.run(n, i, main, out); main = out; });
    return main;
  }
  /** Niveau prêt sans rien compiler. */
  compiled(level: Level) { return NETS[level].every((n) => n.passes.every((p) => this.programs.has(p))); }

  /** Rend les textures ; les programmes restent, pour revenir au filtre sans attendre. */
  release() { this.host.drop(this.layers); this.layers = []; if (this.restored) this.host.drop([this.restored]); this.restored = null; }
  /** Rend les programmes que [level] n'utilise pas. */
  forget(level: Level) {
    const used = new Set(NETS[level].flatMap((n) => n.passes));
    for (const [text, p] of this.programs) if (!used.has(text)) { this.host.gl.deleteProgram(p.program); this.programs.delete(text); }
  }
}
