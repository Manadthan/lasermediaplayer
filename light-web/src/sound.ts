/** FEAT-070 — sortie du son : AudioContext, fil audio et heure entendue. À ouvrir pendant un toucher (règle d'iOS). */
import { SoundClock } from "./core/soundclock.ts";
import type { SoundBlock } from "./core/decoder.ts";
import type { FromSound, ToSound } from "./protocol.ts";

const RATE = 48_000, UNIT = 90_000 / RATE;

export class Sound {
  onStarved: () => void = () => {};
  /** iOS a repris la sortie : appel, écouteurs débranchés… */
  onInterrupted: () => void = () => {};
  onError: (message: string) => void = () => {};
  /** Dernier échantillon reçu ; tout le FLAC est là. */
  end = 0;
  complete = false;
  private log: (line: string) => void;
  private ctx: AudioContext | null = null;
  private node: AudioWorkletNode | null = null;
  private pending: ToSound[] = [];
  private clock = new SoundClock(RATE, 0);
  private run = 0;
  private trim = 0;
  /** Vitesse de lecture : 1 = normale. */
  speed = 1;

  constructor(log: (line: string) => void) { this.log = log; }

  /** À appeler dans le geste : crée la sortie, ou la réveille. */
  unlock() {
    if (!this.ctx) {
      const session = (navigator as { audioSession?: { type: string } }).audioSession;
      if (session) try { session.type = "playback"; } catch { /* le bouton silence coupera le son */ }
      const ctx = (this.ctx = new AudioContext({ sampleRate: RATE, latencyHint: "playback" }));
      ctx.onstatechange = () => { this.log(`son : ${ctx.state}`); if ((ctx.state as string) === "interrupted") this.onInterrupted(); };
      ctx.audioWorklet.addModule(`audio.js?v=${VERSION}`).then(() => {
        const n = new AudioWorkletNode(ctx, "lmp-sound", { numberOfInputs: 0, outputChannelCount: [2] });
        n.port.onmessage = (e: MessageEvent<FromSound>) => {
          if (e.data.run !== this.run) return;
          this.clock.set(e.data);
          if (e.data.starved) this.onStarved();
        };
        n.onprocessorerror = () => this.onError("Le son s'est arrêté : ferme la page puis rouvre-la.");
        n.connect(ctx.destination);
        this.node = n;
        for (const m of this.pending.splice(0)) this.send(m);
        this.log(`son : sortie à ${ctx.sampleRate} Hz, session ${session?.type ?? "non réglable"}`);
      }).catch((e) => this.onError(`Son indisponible dans ce navigateur : ${(e as Error).message}`));
    }
    if (this.ctx.state !== "running") void this.ctx.resume().catch(() => {});
  }
  get running() { return this.ctx?.state === "running" && this.node !== null; }

  private send(m: ToSound) {
    if (!this.node) { this.pending.push(m); return; }
    this.node.port.postMessage(m, m.type === "block" ? m.block.channels.map((c) => c.buffer) : []);
  }

  /** Nouvelle lecture [run], qui commencera à l'instant [position] du FLAC (90 kHz). */
  reset(run: number, position: number) {
    const sample = Math.round(position / UNIT);
    this.run = run; this.end = sample; this.complete = false; this.pending = [];
    this.clock = new SoundClock(RATE, sample); this.clock.trim = this.trim;
    this.send({ type: "reset", run, sample, speed: this.speed });
  }
  push(block: SoundBlock) { this.end = Math.max(this.end, block.sample + block.channels[0]!.length); this.send({ type: "block", run: this.run, block }); }
  finish() { this.complete = true; this.send({ type: "end", run: this.run }); }
  /** Son en attente oublié (menu quitté ou coupé) ; l'heure continue. */
  drop() { this.send({ type: "drop", run: this.run }); }
  play() { this.send({ type: "play", run: this.run }); }
  pause() { this.send({ type: "pause", run: this.run }); }
  setSpeed(speed: number) { this.speed = speed; this.send({ type: "speed", run: this.run, speed }); }
  /** Page cachée : rend la sortie à iOS. */
  sleep() { if (this.ctx?.state === "running") void this.ctx.suspend().catch(() => {}); }

  setTrim(ms: number) { this.trim = this.clock.trim = ms; }
  get lag() { return this.clock.lag; }

  private output() {
    const c = this.ctx!, t = c.getOutputTimestamp?.() ?? {};
    return { currentTime: c.currentTime, contextTime: t.contextTime ?? 0, performanceTime: t.performanceTime ?? 0, latency: c.outputLatency || c.baseLatency || 0 };
  }
  /** Instant du FLAC entendu à [now] (90 kHz) : lissé pour l'image, brut pour la mesure. */
  position(now: number) { return this.ctx ? this.clock.position(now, this.output()) * UNIT : 0; }
  raw(now: number) { return this.ctx ? this.clock.raw(now, this.output()) * UNIT : 0; }
  get playing() { return this.clock.playing; }
  /** Son reçu d'avance (s). */
  ahead(position: number) { return this.complete ? Infinity : this.end / RATE - position / 90_000; }
  describe() {
    if (!this.ctx) return "";
    const o = this.output();
    return `currentTime ${o.currentTime.toFixed(3)} s, relevé ${o.performanceTime > 0 ? `${((o.currentTime - o.contextTime - (performance.now() - o.performanceTime) / 1000) * 1000).toFixed(1)} ms derrière` : "absent"}, ` +
      `outputLatency ${((this.ctx.outputLatency ?? 0) * 1000).toFixed(1)} ms, baseLatency ${((this.ctx.baseLatency ?? 0) * 1000).toFixed(1)} ms, retard retenu ${this.lag.toFixed(1)} ms, réglage ${this.trim} ms`;
  }
}
