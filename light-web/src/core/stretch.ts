/**
 * FEAT-079 S5 — vitesse de lecture sans changer la hauteur des voix (WSOLA) : des morceaux de 40 ms du son d'origine, posés tous les 20 ms et fondus l'un dans
 * l'autre, chacun pris là où il prolonge le mieux le précédent. L'heure avance exactement à la vitesse demandée.
 */
const HOP = 960, SEEK = 384, COARSE = 4;
const RISE = Float32Array.from({ length: HOP }, (_, i) => Math.sin((Math.PI * (i + 0.5)) / (2 * HOP)) ** 2);

/** Lit [length] échantillons à partir de [at], silence là où il n'y a rien. */
export type Take = (at: number, length: number) => Float32Array[];

export class Stretch {
  /** Instant du son d'origine (échantillons) du prochain échantillon rendu. */
  position: number;
  private readonly speed: number;
  /** Début du morceau de son que le précédent aurait joué ensuite. */
  private follow: number;
  private first = true;
  private tail: Float32Array[] | null = null;
  private out: Float32Array[] = [];
  private used = HOP;

  constructor(position: number, speed: number) { this.position = this.follow = position; this.speed = speed; }

  /** Dernier échantillon dont [n] échantillons rendus ont besoin. */
  needs(n: number): number { return this.position + n * this.speed + 2 * HOP * Math.max(1, this.speed) + 2 * SEEK; }
  /** Premier échantillon encore utile. */
  get keep(): number { return Math.min(this.position, this.follow) - 2 * HOP; }

  fill(out: Float32Array[], take: Take) {
    const n = out[0]!.length;
    for (let done = 0; done < n;) {
      if (this.used === HOP) this.grain(take, out.length);
      const m = Math.min(n - done, HOP - this.used);
      out.forEach((c, i) => c.set(this.out[i]!.subarray(this.used, this.used + m), done));
      done += m; this.used += m; this.position += m * this.speed;
    }
  }
  /** Retour à la vitesse normale : le fondu de ce qui sonnait encore, à ajouter au son d'origine qui monte. */
  land(): { tail: Float32Array[]; rise: Float32Array } | null { return this.tail && { tail: this.tail, rise: RISE }; }

  private grain(take: Take, channels: number) {
    // le milieu du morceau tombe à son heure exacte
    const start = this.first ? this.follow : this.nearest(Math.round(this.position + HOP * this.speed - HOP), take), g = take(start, 2 * HOP), before = this.tail;
    this.out = Array.from({ length: channels }, (_, c) => {
      const s = g[c] ?? g[0]!, t = before?.[c], o = s.slice(0, HOP);
      if (t) for (let i = 0; i < HOP; i++) o[i] = o[i]! * RISE[i]! + t[i]!;
      return o;
    });
    this.tail = Array.from({ length: channels }, (_, c) => { const s = (g[c] ?? g[0]!).slice(HOP, 2 * HOP); for (let i = 0; i < HOP; i++) s[i] = s[i]! * (1 - RISE[i]!); return s; });
    this.follow = start + HOP; this.used = 0; this.first = false;
  }
  /** Autour de [at], là où le son ressemble le plus à la suite de celui qui vient de jouer. */
  private nearest(at: number, take: Take): number {
    const mono = (from: number, n: number) => { const x = take(from, n), a = x[0]!, b = x[1]; return b ? a.map((v, i) => v + b[i]!) : a; };
    const want = mono(this.follow, HOP), near = mono(at - SEEK - COARSE, HOP + 2 * (SEEK + COARSE));
    const score = (shift: number, step: number) => {                                              // ressemblance, indépendante du volume
      let dot = 0, energy = 1e-9;
      for (let i = 0; i < HOP; i += step) { const y = near[shift + i]!; dot += want[i]! * y; energy += y * y; }
      return dot / Math.sqrt(energy);
    };
    let best = SEEK + COARSE, top = score(best, COARSE);
    for (let s = COARSE; s <= 2 * SEEK + COARSE; s += COARSE) { const v = score(s, COARSE); if (v > top) { top = v; best = s; } }
    const middle = best; top = score(best, 1);
    for (let s = middle - COARSE + 1; s < middle + COARSE; s++) { const v = score(s, 1); if (v > top) { top = v; best = s; } }
    return at - SEEK - COARSE + best;
  }
}
