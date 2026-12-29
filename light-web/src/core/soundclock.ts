/**
 * FEAT-070 — quel instant du FLAC s'entend maintenant ? Le fil audio dit quel échantillon il a produit à quelle image
 * de son ; le navigateur dit quelle image de son sort du haut-parleur. Logique pure, temps en ms, positions en échantillons.
 */
export interface Anchor { frame: number; sample: number; playing: boolean; speed?: number }
/** Relevé du navigateur : `currentTime`, `getOutputTimestamp()`, `outputLatency` (s ; performanceTime en ms). */
export interface Output { currentTime: number; contextTime: number; performanceTime: number; latency: number }

const SNAP_MS = 40, SLEW = 0.05;

export class SoundClock {
  /** Réglage à l'oreille (ms) : > 0, le son sort plus tard que ne le dit le navigateur (Bluetooth). */
  trim = 0;
  /** Retard du haut-parleur retenu (ms). */
  lag = 0;
  private rate: number;
  private anchor: Anchor;
  /** Repère d'avant un changement de vitesse, valable tant que le nouveau n'est pas arrivé au haut-parleur. */
  private former: Anchor | null = null;
  private smooth: number | null = null;
  private smoothed = 1;
  private missing: number | null = null;

  constructor(rate: number, sample: number) { this.rate = rate; this.anchor = { frame: 0, sample, playing: false }; }

  set(a: Anchor) { this.former = a.playing && this.anchor.playing && (a.speed ?? 1) !== (this.anchor.speed ?? 1) ? this.anchor : null; this.anchor = a; if (!a.playing) this.smooth = null; }
  get playing() { return this.anchor.playing; }

  /** Échantillon entendu à [now], sans lissage. */
  raw(now: number, o: Output): number {
    if (!this.anchor.playing) return this.anchor.sample;
    // relevé écarté s'il est resté à zéro (iPad, Safari 17 : l'heure n'avançait plus) ou à plus d'une seconde de currentTime
    const told = o.contextTime + (now - o.performanceTime) / 1000;
    const stamped = o.performanceTime > 0 && o.contextTime > 0 && Math.abs(now - o.performanceTime) < 1000 && Math.abs(o.currentTime - told) < 1;
    let heard = stamped ? told : o.currentTime - o.latency;
    if (stamped) {
      // relevé qui oublie le retard du haut-parleur : ajouter ce qui manque, lissé (currentTime avance par blocs)
      const lack = o.latency - (o.currentTime - heard);
      this.missing = this.missing === null ? lack : this.missing + (lack - this.missing) * SLEW;
      heard -= Math.max(0, this.missing);
    }
    this.lag = (o.currentTime - heard) * 1000 + this.trim;
    const frame = (heard - this.trim / 1000) * this.rate;
    if (this.former && frame >= this.anchor.frame) this.former = null;
    const a = this.former ?? this.anchor;
    return Math.max(a.sample, a.sample + (frame - a.frame) * (a.speed ?? 1));
  }

  /** Même chose, sans les à-coups du relevé : c'est l'heure que suit l'image. */
  position(now: number, o: Output): number {
    const raw = this.raw(now, o), a = this.former ?? this.anchor, speed = a.speed ?? 1, rate = this.rate * speed;
    if (!a.playing || raw <= a.sample) { this.smooth = null; return raw; }
    if (speed !== this.smoothed) { this.smooth = null; this.smoothed = speed; }
    const offset = raw - (now * rate) / 1000, gap = this.smooth === null ? Infinity : offset - this.smooth;
    this.smooth = Math.abs(gap) > (SNAP_MS * this.rate) / 1000 ? offset : this.smooth! + gap * SLEW;
    return Math.max(a.sample, this.smooth + (now * rate) / 1000);
  }
}
