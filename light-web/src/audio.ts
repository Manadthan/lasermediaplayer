/** FEAT-070 — fil audio (AudioWorklet) : joue la file et dit à la page quel échantillon tombe sur quelle image de son. */
import { SoundQueue } from "./core/soundqueue.ts";
import type { FromSound, ToSound } from "./protocol.ts";

registerProcessor("lmp-sound", class extends AudioWorkletProcessor {
  private queue = new SoundQueue();
  private run = 0;

  constructor() {
    super();
    this.port.onmessage = (e: MessageEvent<ToSound>) => {
      const m = e.data, q = this.queue;
      if (m.type === "reset") { this.run = m.run; q.speed = m.speed; q.reset(m.sample); return; }
      if (m.run !== this.run) return;                                 // reste d'avant un saut
      if (m.type === "block") q.push(m.block);
      else if (m.type === "end") q.complete = true;
      else if (m.type === "drop") q.drop();
      else if (m.type === "speed") { q.speed = m.speed; this.tell(); }
      else { q.playing = m.type === "play"; this.tell(); }
    };
  }
  private tell(starved = false) {
    this.port.postMessage({ run: this.run, frame: currentFrame, sample: this.queue.position, playing: this.queue.playing, starved, speed: this.queue.speed } satisfies FromSound);
  }
  process(_: Float32Array[][], outputs: Float32Array[][]) {
    if (!this.queue.fill(outputs[0]!)) this.tell(true);
    return true;
  }
});
