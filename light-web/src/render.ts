/** FEAT-070 — dessin d'une image YUV 4:2:0 en WebGL 2, avec les shaders de LMP Light (profil Puriste). */
import fragment from "../../light/src/main/assets/shaders/yuv_render.frag";
import vertex from "../../light/src/main/assets/shaders/light_vertex.vert";
import type { Frame } from "./protocol.ts";

// = LightVideoView : BT.601 et BT.709, plage limitée, par colonnes
const BT601 = [1.164, 1.164, 1.164, 0, -0.392, 2.017, 1.596, -0.813, 0];
const BT709 = [1.164, 1.164, 1.164, 0, -0.213, 2.112, 1.793, -0.533, 0];
/** SMPTE : 6 colonnes rognées de chaque côté d'une image de 720 (`LightSmpteCrop`). */
const SIDE = 6;

export class Renderer {
  private gl: WebGL2RenderingContext;
  private canvas: HTMLCanvasElement;
  private textures: WebGLTexture[];
  private at: (name: string) => WebGLUniformLocation | null;
  private size = "";
  private drawn = false;

  constructor(canvas: HTMLCanvasElement) {
    const gl = canvas.getContext("webgl2", { alpha: false, antialias: false, depth: false, stencil: false });
    if (!gl) throw new Error("WebGL 2 indisponible dans ce navigateur");
    this.gl = gl; this.canvas = canvas;
    const program = gl.createProgram()!;
    for (const [type, source] of [[gl.VERTEX_SHADER, vertex], [gl.FRAGMENT_SHADER, fragment]] as const) {
      const s = gl.createShader(type)!;
      gl.shaderSource(s, source); gl.compileShader(s);
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(`filtre d'image : ${gl.getShaderInfoLog(s)}`);
      gl.attachShader(program, s);
    }
    gl.linkProgram(program);
    if (!gl.getProgramParameter(program, gl.LINK_STATUS)) throw new Error(`filtre d'image : ${gl.getProgramInfoLog(program)}`);
    gl.useProgram(program);
    this.at = (name) => gl.getUniformLocation(program, name);
    // x, y, s, t : la 1re ligne de l'image est en haut
    gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 0, 1, 1, -1, 1, 1, -1, 1, 0, 0, 1, 1, 1, 0]), gl.STATIC_DRAW);
    for (const i of [0, 1]) { gl.enableVertexAttribArray(i); gl.vertexAttribPointer(i, 2, gl.FLOAT, false, 16, i * 8); }
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
    this.textures = ["uTexY", "uTexU", "uTexV"].map((name, i) => {
      gl.uniform1i(this.at(name), i);
      return gl.createTexture()!;
    });
    gl.uniform1i(this.at("uDeinterlace"), 0);
  }

  draw(f: Frame) {
    const gl = this.gl, c = (f.width + 1) >> 1, ch = (f.height + 1) >> 1, y = f.width * f.height, data = new Uint8Array(f.buffer);
    const planes = [[f.width, f.height, 0], [c, ch, y], [c, ch, y + c * ch]] as const;
    const size = `${f.width}x${f.height}/${f.bt709}`, fresh = size !== this.size;
    planes.forEach(([w, h, o], i) => {
      gl.activeTexture(gl.TEXTURE0 + i);
      gl.bindTexture(gl.TEXTURE_2D, this.textures[i]!);
      if (fresh) {
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.R8, w, h, 0, gl.RED, gl.UNSIGNED_BYTE, null);
        for (const p of [gl.TEXTURE_MIN_FILTER, gl.TEXTURE_MAG_FILTER]) gl.texParameteri(gl.TEXTURE_2D, p, gl.LINEAR);
        for (const p of [gl.TEXTURE_WRAP_S, gl.TEXTURE_WRAP_T]) gl.texParameteri(gl.TEXTURE_2D, p, gl.CLAMP_TO_EDGE);
      }
      gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, w, h, gl.RED, gl.UNSIGNED_BYTE, data, o);
    });
    if (fresh) {
      this.size = size;
      const side = f.width === 720 ? SIDE / 720 : 0;
      gl.uniformMatrix4fv(this.at("uTexMatrix"), false, [1 - 2 * side, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, side, 0, 0, 1]);
      gl.uniformMatrix3fv(this.at("uColorMatrix"), false, f.bt709 ? BT709 : BT601);
      gl.uniform2f(this.at("uSourceSize"), f.width, f.height);
    }
    this.drawn = true;
    this.redraw();
  }

  /** Redessine la dernière image (écran tourné). */
  redraw() {
    const gl = this.gl;
    gl.viewport(0, 0, this.canvas.width, this.canvas.height);
    if (this.drawn) gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  }

  /** Plus grande image au rapport [aspect] dans la zone donnée (points CSS). */
  fit(width: number, height: number, aspect: number) {
    const w = Math.min(width, height * aspect), h = w / aspect, k = devicePixelRatio || 1;
    this.canvas.style.width = `${w}px`; this.canvas.style.height = `${h}px`;
    this.canvas.width = Math.round(w * k); this.canvas.height = Math.round(h * k);
    this.redraw();
  }
}
