/** FEAT-080 — quelle trame, quelle image entière, quel grain, quel piqué : = `FieldChooser`, `WholeFrames`, `FieldHistory`, `GrainHistory`, `SoftEdges` de light-core. Instants en 90 kHz. */
/** Comparaison de l'image d'avant avec ses voisines, faite par le décodeur (`lmp_mpeg2.c`). */
export interface Votes { inside: number; across: number; detailed: number; moving: number; movingInside: number; combed: number }
/** Image décodée, affichée ou non ; [votes] : ceux de la PRÉCÉDENTE, null sans comparaison ; [edges] : largeurs de ses contours, si elles ont été mesurées. */
export interface Seen { pts: number; votes: Votes | null; edges: Uint16Array | null }

/** Une image marquée entrelacée mais d'un seul instant se montre entière. */
export class WholeFrames {
  private sure = new Map<number, boolean>();
  private proofs = 0; private on = false; private compared = 0; private doubts: number[] = [];
  private last: number | null = null; private asked: number | null = null; private answer = false;

  decoded(pts: number, v: Votes | null) {
    if (v && this.last !== null) {
      this.compared++;
      if ((v.combed >= 4 && v.combed * 10 >= v.moving) || (v.moving >= 25 && v.movingInside * 2 < v.moving)) {
        this.doubts.push(this.compared);
        while (this.doubts[0]! <= this.compared - 25) this.doubts.shift();
        if (this.proofs < 250 || this.doubts.length >= 5) { this.on = false; this.proofs = 0; }
        this.sure.set(this.last, false);
      } else {
        if (v.moving >= 10 && v.movingInside * 10 >= v.moving * 7 && ++this.proofs >= 25) this.on = true;
        this.sure.set(this.last, true);
      }
      if (this.sure.size > 64) this.sure.delete(this.sure.keys().next().value!);
    }
    this.last = pts;
  }
  get proven() { return this.on; }
  whole(pts: number): boolean {
    if (pts !== this.asked) { this.asked = pts; this.answer = this.on && this.sure.get(pts) === true; }
    return this.answer;
  }
  reset() { this.sure.clear(); this.last = null; }
  forget() { this.reset(); this.on = false; this.proofs = 0; this.doubts = []; this.asked = null; this.answer = false; }
}

const AHEAD = 9, SMOOTH = [0.1, 0.2, 0.4, 0.2, 0.1], HALF = SMOOTH.length >> 1, ACTIVITY = 9;
/** Trame gardée : celle qui suit le dessin quand un film converti en PAL le met à cheval sur deux images. */
export class FieldChooser {
  private entries: { pts: number; balance: number; activity: number; known: boolean; sameDrawing: boolean }[] = [];
  private bottom = false; private last: number | null = null; private lastBottom = false;
  private lastSame: number | null = null; private lastSameVal = false;

  decoded(pts: number, v: Votes | null) {
    const e = this.entries.at(-1);
    if (e && pts <= e.pts) this.reset();
    if (v) {
      const p = this.entries.at(-1), n = Math.max(1, v.detailed);
      if (p) {
        p.balance = (v.across - v.inside) / n; p.activity = (v.across + v.inside) / n; p.known = true;
        p.sameDrawing = v.combed === 0 && v.moving >= 10 && v.movingInside * 10 >= v.moving * 9 && v.inside >= v.across * 3;
      }
    } else this.reset();
    this.entries.push({ pts, balance: 0, activity: 0, known: false, sameDrawing: false });
    if (this.entries.length > 64) this.entries.shift();
  }
  reset() { this.entries = []; this.bottom = false; }
  keepBottom(pts: number): boolean {
    if (pts === this.last) return this.lastBottom;
    const i = this.entries.findIndex((e) => e.pts === pts);
    if (i >= 0) this.decide(i);
    this.last = pts;
    return (this.lastBottom = i >= 0 && this.bottom);
  }
  /** FEAT-095 — vrai : les deux trames de [pts] portent le même dessin en mouvement, sans aucun bloc à peigne. */
  sameDrawing(pts: number): boolean {
    if (pts === this.lastSame) return this.lastSameVal;
    const i = this.entries.findIndex((e) => e.pts === pts);
    this.lastSame = pts;
    return (this.lastSameVal = i >= 0 && this.entries[i]!.known && this.entries[i]!.sameDrawing);
  }
  /** FEAT-099 S4 — [sameDrawing] pour [pts] et une voisine au moins : une image entière isolée se verrait, une suite reste entière (= `FieldChooser.sameRun`). */
  sameRun(pts: number): boolean {
    const i = this.entries.findIndex((e) => e.pts === pts), same = (k: number) => !!this.entries[k]?.known && this.entries[k]!.sameDrawing;
    return i < 0 ? pts === this.lastSame && this.lastSameVal : (same(i - 1) || same(i + 1)) && this.sameDrawing(pts);
  }
  private decide(i: number) {
    const c = i + AHEAD - 1 - HALF, end = c + HALF, at = (k: number) => this.entries[Math.max(0, k)]!;
    if (end >= this.entries.length || !at(end).known) return;
    let balance = 0, activity = 0;
    SMOOTH.forEach((w, k) => { balance += w * at(c + k - HALF).balance; });
    for (let k = 0; k < ACTIVITY; k++) activity += at(end - k).activity / ACTIVITY;
    if (activity > 0.4 && Math.abs(balance) > 0.2) this.bottom = balance > 0;
  }
}

const COLS = 48, ROWS = 36, POINTS = COLS * ROWS, MAX_GAP = 8_100;
/** FEAT-095 — grille 48 × 36 pré-allouée, échantillonnée une seule fois par image et partagée entre FieldHistory et GrainHistory. */
export class LumaGrid {
  readonly values = new Uint8Array(POINTS);
  width = 0; height = 0;
  sample(width: number, height: number, luma: Uint8Array) {
    this.width = width; this.height = height;
    for (let r = 0, i = 0; r < ROWS; r++) {
      const rowOff = Math.floor(((2 * r + 1) * height) / (2 * ROWS)) * width;
      for (let c = 0; c < COLS; c++, i++) this.values[i] = luma[rowOff + Math.floor(((2 * c + 1) * width) / (2 * COLS))]!;
    }
  }
}

/** Changement de plan entre deux grilles ; le contraste est celui de [grid], la plus récente. */
function cut(grid: Uint8Array, prev: Uint8Array): boolean {
  let sum = 0, diff = 0, contrast = 0, fixed = 0;
  for (let i = 0; i < POINTS; i++) { const v = grid[i]!; sum += v; diff += Math.abs(v - prev[i]!); }
  const mean = Math.floor(sum / POINTS);
  for (let i = 0; i < POINTS; i++) contrast += Math.abs(grid[i]! - mean);
  const still = Math.min(6, Math.max(2, Math.floor(Math.floor(contrast / POINTS) / 4)));
  for (let i = 0; i < POINTS; i++) if (Math.abs(grid[i]! - prev[i]!) <= still) fixed++;
  return fixed < (contrast < 8 * POINTS ? 0.5 : 0.3) * POINTS && (diff > 20 * POINTS || diff > 0.5 * contrast + POINTS);
}
/** FEAT-099 — = `NextImage` : l'image [next] complète-t-elle celle de [pts] ? */
export function follows(pts: number, now: LumaGrid, nextPts: number, next: LumaGrid): boolean {
  return nextPts > pts && nextPts - pts <= MAX_GAP && now.width === next.width && now.height === next.height && !cut(next.values, now.values);
}

/** L'image d'avant peut-elle servir ? Pas après un saut, un trou, une autre définition ni un changement de plan. */
export class FieldHistory {
  private grid = new Uint8Array(POINTS); private prev = new Uint8Array(POINTS); private last: number | null = null; private size = "";

  follows(pts: number, width: number, height: number, luma: Uint8Array): boolean {
    const tmp = this.prev; this.prev = this.grid; this.grid = tmp;
    for (let r = 0, i = 0; r < ROWS; r++) {
      const rowOff = Math.floor(((2 * r + 1) * height) / (2 * ROWS)) * width;
      for (let c = 0; c < COLS; c++, i++) this.grid[i] = luma[rowOff + Math.floor(((2 * c + 1) * width) / (2 * COLS))]!;
    }
    return this.evaluate(pts, width, height);
  }
  followsGrid(pts: number, sampled: LumaGrid): boolean {
    const tmp = this.prev; this.prev = this.grid; this.grid = tmp;
    this.grid.set(sampled.values);
    return this.evaluate(pts, sampled.width, sampled.height);
  }
  private evaluate(pts: number, width: number, height: number): boolean {
    const size = `${width}x${height}`, follows = this.last !== null && pts > this.last && pts - this.last <= MAX_GAP && size === this.size;
    const other = cut(this.grid, this.prev);
    this.last = pts; this.size = size;
    return follows && !other;
  }
  reset() { this.last = null; }
}

export type GrainStep = "off" | "start" | "blend" | "reuse";
/** L'image d'avant, déjà débruitée, peut-elle servir à débruiter celle-ci ? */
export class GrainHistory {
  private follow = new FieldHistory(); private picture = 0; private follows = false; private progressive = true; private stored = -1;
  frame(pts: number, progressive: boolean, width: number, height: number, luma: Uint8Array) {
    this.picture++;
    if (progressive !== this.progressive) this.follow.reset();
    this.progressive = progressive;
    this.follows = this.follow.follows(pts, width, height, luma);
  }
  frameGrid(pts: number, progressive: boolean, sampled: LumaGrid) {
    this.picture++;
    if (progressive !== this.progressive) this.follow.reset();
    this.progressive = progressive;
    this.follows = this.follow.followsGrid(pts, sampled);
  }
  step(active: boolean): GrainStep {
    if (!active) return "off";
    if (this.stored === this.picture) return "reuse";
    const blend = this.follows && this.stored === this.picture - 1;
    this.stored = this.picture;
    return blend ? "blend" : "start";
  }
  forget() { this.stored = -1; }
  seek() { this.follow.reset(); this.follows = false; }
}

const BUCKETS = 60;
/** Disque mou dans le sens vertical seulement (Kai) : de combien accentuer, de 0 à 1. */
export class SoftEdges {
  strength = 0;
  private window: Uint16Array[] = []; private sum = new Int32Array(2 * BUCKETS); private soft = false;

  decoded(edges: Uint16Array | null) {
    if (!edges) return;
    this.window.push(edges); edges.forEach((v, i) => { this.sum[i]! += v; });
    if (this.window.length > 75) this.window.shift()!.forEach((v, i) => { this.sum[i]! -= v; });
    const v = this.median(0), h = this.median(BUCKETS);
    if (v !== null && h !== null) this.soft = this.soft ? v - h > 0.5 && v > 2.4 : v - h > 0.7 && v > 2.8;
  }
  private median(from: number): number | null {
    const all = this.sum.subarray(from, from + BUCKETS), n = all.reduce((a, b) => a + b, 0);
    if (n < 400) return null;
    let before = 0;
    for (let i = 0; i < BUCKETS; i++) { const c = all[i]!; if (2 * (before + c) >= n) return (i + (n / 2 - before) / c) / 10; before += c; }
    return null;
  }
  /** Nouvelle image à l'écran ; [eligible] : montrée sans désentrelacement. */
  image(eligible: boolean) { this.strength = !eligible ? 0 : this.soft ? Math.min(1, this.strength + Math.fround(1 / 20)) : Math.max(0, this.strength - Math.fround(1 / 20)); }
  forget() { this.window = []; this.sum.fill(0); this.soft = false; }
}

/** S7 — trop d'images perdues en 25 s de lecture : descendre d'un cran. Une mise en mémoire ou une pause recommence le compte. */
export class Governor {
  private since: number | null = null; private lost = 0; private shown = 0;
  /** [lost], [shown] : comptes de la lecture en cours ; rend le pourcentage perdu s'il est trop grand. */
  tick(now: number, playing: boolean, lost: number, shown: number): number | null {
    if (!playing || this.since === null) { this.since = playing ? now : null; this.lost = lost; this.shown = shown; return null; }
    if (now - this.since < 25_000) return null;
    const n = shown - this.shown, l = lost - this.lost, part = (100 * l) / Math.max(1, n + l);
    this.since = now; this.lost = lost; this.shown = shown;
    return n + l >= 60 && part > 2 ? part : null;
  }
  reset() { this.since = null; }
}
