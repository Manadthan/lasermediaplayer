/** FEAT-081 — lecture d'un CD : une balise `<audio>` et un seul flux pour tout le disque, que Safari garde en vie écran éteint. */
import { DiscError, type ByteSource } from "./core/bytes.ts";
import { CdQueue, type Cd } from "./core/cd.ts";
import { DriveError, type IsoFile } from "./core/drive.ts";
import { openFlac, type FlacInfo } from "./core/flac.ts";
import { FlacSplitter, initSegment, mediaSegment, MIME, type FlacFrame } from "./core/flacmp4.ts";

/** Musique gardée devant et derrière la lecture (s) ; morceau lu sur Drive ; reste du CD pris d'avance quand l'accès Google finit dans [EXPIRY] ms. */
const AHEAD = 120, BEHIND = 20, CHUNK = 256 * 1024, EXPIRY = 5 * 60_000, RETRY = 5_000;
type Source = new () => MediaSource;
const Media = () => { const g = globalThis as unknown as { ManagedMediaSource?: Source & { isTypeSupported(t: string): boolean }; MediaSource?: Source & { isTypeSupported(t: string): boolean } }, M = g.ManagedMediaSource ?? g.MediaSource; return M?.isTypeSupported(MIME) ? M : null; };
/** Piste posée dans le flux : début et longueur, en secondes. */
interface Placed { track: number; start: number; length: number }

export class CdPlayer {
  cd: Cd | null = null; error: string | null = null;
  private audio = new Audio(); private queue: CdQueue | null = null;
  private media: MediaSource | null = null; private buffer: SourceBuffer | null = null; private url = "";
  private placed: Placed[] = []; private quit = new AbortController(); private sequence = 0; private written = 0;
  private held = new Map<number, Blob>(); private taking = false; private wanted = false; private track = -1; private room: (() => void) | null = null;
  /** Sans lecture en continu : une piste entière à la fois. */
  private pieces = false; private pieceAt = 0;
  /** Position demandée (s), pas encore donnée à la balise : avant les premiers morceaux de son, le navigateur l'oublierait. */
  private aim: number | null = null;
  private get time() { return this.aim ?? this.audio.currentTime; }
  onChange: () => void = () => {}; onEnd: (cd: Cd) => void = () => {};
  private source: (f: IsoFile, signal: AbortSignal) => ByteSource; private expiresAt: () => number; private log: (line: string) => void;

  constructor(source: (f: IsoFile, signal: AbortSignal) => ByteSource, expiresAt: () => number, log: (line: string) => void) {
    this.source = source; this.expiresAt = expiresAt; this.log = log;
    const a = this.audio; a.preload = "auto"; (a as { disableRemotePlayback?: boolean }).disableRemotePlayback = true;
    a.ontimeupdate = () => this.tick(); a.onplay = a.onplaying = () => this.onChange();
    // Safari peut reprendre la mémoire du son déjà donné : relire à partir d'ici
    a.onwaiting = () => { if (this.playing && this.media && this.written - a.currentTime > 1 && this.ahead() < 0.2) { this.log("CD : son repris par le navigateur, relu"); this.go(this.track, this.ms); } else this.onChange(); };
    a.onpause = () => { if (this.cd && a.paused && !a.ended && !this.error && a.getAttribute("src")) { this.wanted = false; this.onChange(); } };      // écouteurs débranchés, appel
    a.onended = () => { if (this.pieces) this.go(this.queue?.after(this.track) ?? null); else this.finished(); };
    a.onerror = () => { if (this.cd && a.getAttribute("src")) this.fail(new Error(a.error?.message || "lecture impossible")); };
  }
  /** Cette piste est déjà entière ici : lisible sans accès à Google. */
  holds(cd: Cd, track: number) { return this.cd === cd && this.held.has(track); }
  get current() { return this.track; }
  get playing() { return this.wanted && !this.error; }
  get waiting() { return this.playing && this.audio.readyState < 3; }
  private get here() { return this.placed.find((p) => this.time < p.start + p.length - 0.01) ?? this.placed.at(-1) ?? null; }
  get ms(): number { const h = this.here; return h && h.track === this.track ? Math.max(0, (this.time - h.start) * 1000) : 0; }
  /** Débit de lecture réel : l'heure de la balise, pour les essais. */
  get clock() { return this.audio.currentTime; }

  play(cd: Cd, from: number, ms = 0) {
    if (this.cd !== cd) { this.stop(); this.cd = cd; this.queue = new CdQueue(cd); }
    const track = this.queue!.from(from);
    if (track !== null) this.go(track, track === from ? ms : 0);
  }
  toggle() { if (this.error) this.retry(); else if (this.playing) this.pause(); else this.resume(); }
  pause() { this.wanted = false; this.audio.pause(); this.onChange(); }
  resume() { if (this.error) { this.retry(); return; } this.wanted = true; void this.audio.play().catch(() => {}); this.onChange(); }
  retry() { const ms = this.ms; this.error = null; this.halt(); this.go(this.track, ms); }
  next() { const t = this.queue?.after(this.track); if (t !== undefined && t !== null) this.go(t); }
  previous() { if (this.queue) this.go(this.queue.before(this.track, this.ms)); }
  seek(ms: number) { this.go(this.track, ms); }
  stop() { if (!this.cd) return; this.wanted = false; this.halt(); this.cd = null; this.queue = null; this.track = -1; this.error = null; this.held.clear(); this.onChange(); }
  private halt() { this.quit.abort(); this.audio.pause(); this.audio.removeAttribute("src"); this.audio.load(); if (this.url) URL.revokeObjectURL(this.url); this.url = ""; this.media = null; this.buffer = null; this.placed = []; this.aim = null; this.room = null; this.written = 0; }
  private finished() { const cd = this.cd; if (!cd) return; this.log("CD : terminé"); this.stop(); this.onEnd(cd); }

  /** Va à [ms] de la piste [track] : dans ce qui est déjà là, sinon en repartant de là. */
  private go(track: number | null, ms = 0) {
    if (track === null) { this.finished(); return; }
    const p = this.placed.find((x) => x.track === track), at = p ? p.start + ms / 1000 : -1, b = this.buffer?.buffered;
    this.wanted = true; this.track = track; this.error = null;
    if (b && !this.pieces) for (let i = 0; i < b.length; i++) if (at >= b.start(i) - 0.001 && at < b.end(i) - 1) { this.aim = null; this.audio.currentTime = Math.max(at, b.start(i)); void this.audio.play().catch(() => {}); this.room?.(); this.onChange(); return; }
    this.halt(); const quit = (this.quit = new AbortController());
    this.log(`CD : piste ${track + 1} à ${(ms / 1000).toFixed(0)} s`);
    const M = this.pieces ? null : Media();
    if (!M) { if (!this.pieces) this.log("CD : lecture en continu indisponible, piste par piste (court blanc entre deux)"); this.pieces = true; this.pieceAt = ms; void this.piece(track, quit.signal); this.onChange(); return; }
    this.media = new M(); this.url = URL.createObjectURL(this.media); this.audio.src = this.url;
    void this.audio.play().catch((e: Error) => { if (e.name === "NotAllowedError" && !quit.signal.aborted) { this.wanted = false; this.onChange(); } });     // dans le geste du doigt
    this.media.addEventListener("sourceopen", () => { void this.stream(track, ms, quit.signal); }, { once: true });
    this.onChange();
  }

  private reader(track: number, signal: AbortSignal): ByteSource {
    const f = this.cd!.tracks[track]!.file!, drive = this.source(f, signal);
    return { size: f.size, read: async (p, n) => { const b = this.held.get(track); return b ? new Uint8Array(await b.slice(p, p + n).arrayBuffer()) : drive.read(p, n); } };
  }
  /** Rejoue une lecture ratée tant qu'il reste de la musique devant ; sans rien devant, la panne est annoncée. */
  private async insist<T>(what: () => Promise<T>, signal: AbortSignal): Promise<T> {
    for (;;) try { return await what(); } catch (e) {
      signal.throwIfAborted();
      if (!(e instanceof DriveError) || e.kind === "missing" || this.ahead() < 1) throw e;
      this.log(`CD : ${e.message}, ${this.ahead().toFixed(0)} s de musique d'avance`);
      await new Promise((r) => setTimeout(r, Math.min(RETRY, this.ahead() * 500))); signal.throwIfAborted();
    }
  }
  private ahead(): number { const b = this.buffer?.buffered, t = this.audio.currentTime; if (b) for (let i = 0; i < b.length; i++) if (t >= b.start(i) - 0.5 && t <= b.end(i)) return b.end(i) - t; return 0; }

  private async stream(first: number, ms: number, signal: AbortSignal) {
    const media = this.media!, buffer = (this.buffer = media.addSourceBuffer(MIME)), queue = this.queue!;
    const put = (data: Uint8Array) => new Promise<void>((ok, ko) => { buffer.onupdateend = () => ok(); buffer.onerror = () => ko(new Error("son refusé par le navigateur")); buffer.appendBuffer(data as Uint8Array<ArrayBuffer>); });
    const cut = (from: number, to: number) => new Promise<void>((ok) => { buffer.onupdateend = () => ok(); buffer.remove(from, to); });
    let start = 0, from = ms / 1000;
    try {
      for (let track: number | null = first; track !== null; track = queue.after(track)) {
        try {
          const source = this.reader(track, signal), info = await this.insist(() => openFlac(source), signal);
          signal.throwIfAborted();
          if (!info.total) throw new DiscError("longueur inconnue");
          const target = Math.min(Math.floor(from * info.rate), Math.max(0, info.total - info.rate)); from = 0;
          this.placed.push({ track, start, length: info.total / info.rate });
          if (track === first && target) this.aim = start + target / info.rate;
          await put(initSegment(info));
          const base = Math.round(start * info.rate);
          for await (const frames of this.frames(source, info, target, signal)) {
            for (let done = false; !done;) try { await put(mediaSegment(++this.sequence, base + frames[0]!.sample, frames)); done = true; this.written = start + (frames.at(-1)!.sample + frames.at(-1)!.length) / info.rate; } catch (e) {
              if ((e as Error).name !== "QuotaExceededError") throw e;
              if (this.audio.currentTime > BEHIND) await cut(0, this.audio.currentTime - 5); await this.room_(signal, 5);
            }
            signal.throwIfAborted();
            if (this.aim !== null) { if (this.audio.readyState < 1) await new Promise<void>((ok) => { this.audio.addEventListener("loadedmetadata", () => ok(), { once: true }); signal.addEventListener("abort", () => ok(), { once: true }); }); signal.throwIfAborted(); this.audio.currentTime = this.aim; this.aim = null; }
            const old = this.audio.currentTime - BEHIND; if (buffer.buffered.length && old - buffer.buffered.start(0) > 30) await cut(0, old);
            while (this.ahead() > AHEAD) await this.room_(signal, 1);
          }
          start += info.total / info.rate;
        } catch (e) {
          signal.throwIfAborted();
          if (!(e instanceof DiscError) && !(e instanceof DriveError && e.kind === "missing")) throw e;
          this.log(`CD : piste ${track + 1} sautée (${e.message})`); this.placed = this.placed.filter((p) => p.track !== track); queue.remove(track);
          if (this.track === track) { const to = queue.from(track); if (to === null) { this.finished(); return; } this.track = to; this.aim = null; this.audio.currentTime = start; }
          this.onChange();
        }
      }
      if (media.readyState === "open") media.endOfStream();
    } catch (e) { if (!signal.aborted) this.fail(e); }
  }
  /** Attend que la lecture avance, ou [seconds] s. */
  private room_(signal: AbortSignal, seconds: number) { return new Promise<void>((ok, ko) => { const t = setTimeout(() => { this.room = null; if (signal.aborted) ko(signal.reason); else ok(); }, seconds * 1000); this.room = () => { clearTimeout(t); this.room = null; ok(); }; }); }

  /** Trames depuis celle qui contient [target], par paquets. */
  private async *frames(source: ByteSource, info: FlacInfo, target: number, signal: AbortSignal): AsyncGenerator<FlacFrame[]> {
    for (let back = 2; ; back *= 4) {
      const want = target - back * info.rate, from = want <= 0 ? 0 : Math.floor(((source.size - info.start) * want) / info.total), split = new FlacSplitter(info);
      let begun = false, late = false;
      for (let o = info.start + from; o < source.size && !late; o += CHUNK) {
        const data = await this.insist(() => source.read(o, Math.min(CHUNK, source.size - o)), signal); signal.throwIfAborted();
        let all = split.push(data, o + CHUNK >= source.size);
        if (!all.length) continue;
        if (!begun && from > 0 && all[0]!.sample > target) { late = true; break; }
        begun = true; all = all.filter((f) => f.sample + f.length > target); if (all.length) yield all;
      }
      if (begun) return;
      if (!late && from === 0) throw new DiscError("aucun son lisible");
    }
  }
  /** Une piste entière, puis la suivante à la fin de celle-ci. */
  private async piece(track: number, signal: AbortSignal) {
    try {
      const b = this.held.get(track) ?? await this.whole(track, signal); signal.throwIfAborted();
      this.held.clear(); this.held.set(track, b); this.placed = [{ track, start: 0, length: this.cd!.tracks[track]!.ms / 1000 }];
      this.url = URL.createObjectURL(b); this.audio.src = this.url; if (this.pieceAt) this.audio.currentTime = this.pieceAt / 1000;
      if (this.wanted) await this.audio.play().catch(() => {});
      const next = this.queue!.after(track); if (next !== null) { const ahead = await this.whole(next, signal); signal.throwIfAborted(); this.held.set(next, ahead); }
    } catch (e) {
      if (signal.aborted) return;
      if (e instanceof DriveError && e.kind === "missing" && this.track === track) { this.queue!.remove(track); this.go(this.queue!.from(track)); } else if (this.track === track && !this.placed.length) this.fail(e);
    }
  }
  private async whole(track: number, signal: AbortSignal): Promise<Blob> {
    const f = this.cd!.tracks[track]!.file!, source = this.source(f, signal), parts: Blob[] = [];
    for (let o = 0; o < f.size; o += 16 * CHUNK) { parts.push(new Blob([await source.read(o, Math.min(16 * CHUNK, f.size - o)) as Uint8Array<ArrayBuffer>])); signal.throwIfAborted(); }
    return new Blob(parts, { type: "audio/flac" });
  }

  private tick() {
    const h = this.here;
    if (!this.cd || !h) return;
    if (h.track !== this.track && !this.pieces && this.time >= h.start) { this.track = h.track; this.log(`CD : piste ${h.track + 1}`); }
    if (this.ahead() < AHEAD - 5) this.room?.();
    if (!this.taking && !this.pieces && this.playing && this.expiresAt() - Date.now() < EXPIRY) void this.takeRest();
    this.onChange();
  }
  /** L'accès Google finit bientôt : le reste du CD, tant qu'il est lisible. */
  private async takeRest() {
    this.taking = true; const cd = this.cd, signal = this.quit.signal;
    try { for (let t: number | null = this.track, n = 0; t !== null; t = this.queue!.after(t)) if (!this.held.has(t)) { const b = await this.whole(t, new AbortController().signal); if (this.cd !== cd) return; this.held.set(t, b); if (!n++) this.log("CD : reste du disque pris d'avance, l'accès Google finit bientôt"); } }
    catch (e) { if (!signal.aborted) this.log(`CD : reste du disque non pris (${(e as Error).message})`); }
    finally { if (this.cd !== cd || this.expiresAt() - Date.now() > EXPIRY) this.taking = false; else setTimeout(() => { this.taking = false; }, 60_000); }
  }
  private fail(e: unknown) { this.error = (e as Error).message; this.log(`ERREUR CD : ${this.error}`); this.audio.pause(); this.onChange(); }
}
