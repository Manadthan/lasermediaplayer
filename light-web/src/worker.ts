/** FEAT-070 — fil de lecture : Drive, démuxage et décodage, hors du fil de dessin. */
import { DiscError, SECTOR, type ByteSource } from "./core/bytes.ts";
import { Decoder, type Decoded } from "./core/decoder.ts";
import { Demuxer, type Picture } from "./core/demux.ts";
import catalog from "../build/offsets.json";
import { Disc } from "./core/disc.ts";
import { Drive, DriveError, type IsoFile } from "./core/drive.ts";
import { Blocks, flacFrom, openFlac, type FlacInfo } from "./core/flac.ts";
import { Store } from "./core/store.ts";
import { Timeline } from "./core/timeline.ts";
import { Skipper, TimeMap, type Steps } from "./core/timemap.ts";
import type { FromWorker, Playable, ToWorker } from "./protocol.ts";

const post = (m: FromWorker, transfer: Transferable[] = []) => (self as unknown as Worker).postMessage(m, transfer);
const log = (line: string) => post({ type: "log", line });

/** Images décodées au plus : dans la file de la page, à l'écran ou en route. */
const FRAMES = 20;
let token = "";
const drive = new Drive(() => token, {
  fetch: (...a) => fetch(...a), now: () => performance.now(), log,
  sleep: (ms) => new Promise((r) => setTimeout(r, ms)),
});
let file: IsoFile | null = null;
let disc: Disc | null = null;
/** Paliers de la VF par épisode (catalogue de Plus, offsets.mjs). */
const offsets = catalog as unknown as Record<number, Steps | undefined>;
let sounds: Map<number, IsoFile> | null = null;
/** Ce qui reste d'un saut à l'autre : l'épisode ouvert, sa réserve et l'en-tête de son FLAC. */
let ready: { title: number; timeline: Timeline; store: Store; flac: FlacInfo | null; voice: Blocks | null; quit: AbortController } | null = null;

/** Son décodé d'avance (s) ; la page dit où en est l'écoute. */
const SOUND_AHEAD = 8, RATE = 48_000;
let heard = { run: 0, sample: 0 };
let listening: (() => void) | null = null;

// Images recyclées entre les deux fils
let pool: ArrayBuffer[] = [];
let allocated = 0;
let waiting: (() => void) | null = null;
async function buffer(size: number, signal: AbortSignal): Promise<ArrayBuffer> {
  for (;;) {
    signal.throwIfAborted();
    const b = pool.pop();
    if (b?.byteLength === size) return b;
    if (b) { allocated--; continue; }
    if (allocated < FRAMES) { allocated++; return new ArrayBuffer(size); }
    await new Promise<void>((r) => { waiting = r; });
  }
}
const wake = () => { waiting?.(); waiting = null; listening?.(); listening = null; };

// Rend la main aux messages sans le délai minimal de setTimeout
const channel = new MessageChannel();
let resume: (() => void) | null = null;
channel.port1.onmessage = () => resume?.();
const breathe = () => new Promise<void>((r) => { resume = r; channel.port2.postMessage(0); });

const decoder = fetch(`decoder.wasm?v=${VERSION}`)
  .then((r) => { if (!r.ok) throw new Error(`décodeur introuvable (${r.status})`); return r.arrayBuffer(); })
  .then((b) => Decoder.open(b));
decoder.then(() => post({ type: "ready" }), (e) => fail(null, new DiscError(`Décodeur vidéo indisponible : ${(e as Error).message}`)));

function fail(run: number | null, e: unknown) {
  if (e instanceof DriveError) post({ type: "error", run, kind: e.kind, message: e.message });
  else if (e instanceof DiscError) post({ type: "error", run, kind: "content", message: e.message });
  else post({ type: "error", run, kind: "other", message: String((e as Error)?.message ?? e) });
}

let current: AbortController | null = null;
let playing: Promise<void> = Promise.resolve();
function stop() { current?.abort(); current = null; wake(); }

function forget() { ready?.store.clear(); ready?.quit.abort(); ready = null; }
async function prepare(episode: Playable, signal: AbortSignal) {
  if (ready?.title === episode.title) return ready;
  forget();
  const quit = new AbortController();
  const iso = file!, sound = sounds?.get(episode.number), source: ByteSource = drive.source(iso, signal);
  const voice = episode.sound && sound ? new Blocks(drive.source(sound, quit.signal, "high")) : null;
  const [timeline, flac] = await Promise.all([
    disc!.cells(episode).then((cells) => Timeline.build(cells, (s) => source.read(s * SECTOR, SECTOR))),
    voice && openFlac(voice),
  ]);
  if (flac && flac.rate !== RATE) throw new DiscError(`Son français à ${flac.rate} Hz : la page d'essai ne lit que ${RATE} Hz.`);
  return (ready = { title: episode.title, timeline, store: new Store((s) => drive.source(iso, s), timeline), flac, voice, quit });
}

/** Décode le FLAC à partir de [sample], avec [SOUND_AHEAD] secondes d'avance sur l'écoute. */
async function speak(run: number, voice: Blocks | null, flac: FlacInfo | null, dec: Decoder, sample: number, signal: AbortSignal) {
  if (voice) voice.eager = false;
  if (flac && voice) for await (const block of flacFrom(dec, voice, flac, sample, signal)) {
    voice.eager = true;
    post({ type: "sound", run, block }, block.channels.map((c) => c.buffer));
    while (block.sample - (heard.run === run ? heard.sample : sample) > SOUND_AHEAD * RATE) {
      await new Promise<void>((r) => { listening = r; });
      signal.throwIfAborted();
    }
  }
  signal.throwIfAborted();
  post({ type: "sound-end", run });
}

async function play(run: number, episode: Playable, from: number, asked: number, abort: AbortController) {
  if (!disc || !file) throw new DiscError("Aucun disque ouvert.");
  const signal = abort.signal, t0 = performance.now(), since = () => Math.round(performance.now() - asked);
  const dec = await decoder, { timeline, store, flac, voice } = await prepare(episode, signal), map = new TimeMap(episode.sound);
  const opened = since();
  const speaking = speak(run, voice, flac, dec, Math.round((map.toSound(from) * RATE) / 90_000), signal)
    .catch((e) => { if (!signal.aborted) { fail(run, e); abort.abort(); } });
  const at = from > 0 ? await timeline.seek(from, (s) => store.sector(s, signal)) : { sector: 0, time: 0, reads: 0 };
  let next = store.index(at.sector);
  store.aim(next);
  const found = since(), kept = store.ready;

  const pictures: Picture[] = [];
  const demux = new Demuxer(timeline, (p) => pictures.push(p)), skipper = new Skipper();
  demux.resync(); dec.flush();
  const errors0 = dec.errors, bytesPer90k = (timeline.sectors * SECTOR) / timeline.duration;
  let started = false, last = 0;
  const durations = new Map<number, number>();

  const progress = (force = false) => {
    const now = performance.now();
    if (!force && now - last < 250) return;
    last = now;
    post({ type: "progress", run, progress: {
      ahead: store.ready / bytesPer90k / 90_000, complete: store.complete, bytes: drive.bytes, activeMs: drive.activeMs,
      retries: drive.retries, decodeErrors: dec.errors - errors0, soundErrors: flac ? dec.flacErrors : 0,
      memory: store.held + (voice?.held ?? 0) + dec.memory + allocated * 518_400,
    } });
  };
  const show = async (d: Decoded, ms: number) => {
    const duration = durations.get(d.pts) ?? 3753.75;
    durations.delete(d.pts);
    if (d.pts + duration <= from) return;                            // images d'avant la position demandée
    if (!started) {
      started = true;
      const detail = `arrêt ${Math.round(t0 - asked)}, ouverture ${opened}, position ${found} (${at.reads} repères), 1re image ${since()} ms ; ${(kept / 1e6).toFixed(1)} Mo déjà là`;
      post({ type: "start", run, duration: timeline.duration, aspect: demux.sequence?.aspect ?? 4 / 3, detail });
    }
    const pts = map.toSound(d.pts);
    if (!skipper.show(pts, duration)) return;                        // palier de la VF qui recule : = Light
    // copie avant d'attendre : la zone du décodeur ne vaut que jusqu'au prochain appel
    const b = await buffer(d.data.length, signal);
    new Uint8Array(b).set(d.data);
    post({ type: "frame", run, decodeMs: ms, frame: { buffer: b, width: d.width, height: d.height, pts, duration, bt709: d.bt709 } }, [b]);
  };

  // tant que la lecture attend une image libre, l'avance continue de se remplir : la page doit le savoir
  const timer = setInterval(() => progress(true), 250);
  try {
    let n = 0;
    for (;;) {
      const chunk = await store.take(next++, signal);
      if (!chunk) demux.flush();
      for (let o = 0; chunk && o < chunk.data.length; o += SECTOR) if (chunk.virtual + o / SECTOR >= at.sector) demux.feed(chunk.virtual + o / SECTOR, chunk.data, o);
      if (demux.scrambled) throw new DiscError("Cet ISO est encore chiffré (CSS) : la page ne peut pas le lire.");
      for (const p of pictures) {
        durations.set(p.pts, p.duration);
        const t = performance.now(), d = dec.decode(p.data, p.pts), ms = performance.now() - t;
        if (d) await show(d, ms);
        if (++n % 8 === 0) await breathe();
        signal.throwIfAborted();
        progress();
      }
      pictures.length = 0;
      if (!chunk) break;
    }
    for (let d = dec.drain(); d; d = dec.drain()) await show(d, 0);
    if (!started) throw new DiscError("Aucune image lue dans cet épisode.");
    progress(true);
    post({ type: "end", run });
    await speaking;
  } finally { clearInterval(timer); }
}

self.onmessage = async (e: MessageEvent<ToWorker>) => {
  const m = e.data;
  switch (m.type) {
    case "token": token = m.token; return;
    case "recycle": pool.push(m.buffer); wake(); return;
    case "heard": heard = m; listening?.(); listening = null; return;
    case "stop": stop(); forget(); return;
    case "list":
      try { post({ type: "isos", files: await drive.listIsos() }); } catch (x) { fail(null, x); }
      return;
    case "open":
      stop(); forget(); disc = null; file = m.file;
      try {
        const t = performance.now(), [d, s] = await Promise.all([Disc.open(drive.source(m.file)), sounds ?? drive.listSounds()]);
        if (file !== m.file) return;
        disc = d; sounds = s;
        log(`disque ${d.label} ouvert en ${Math.round(performance.now() - t)} ms`);
        const known = d.episodes.map((e) => ({ ...e, sound: s.has(e.number) ? offsets[e.number] ?? [[0, 0]] : null }) satisfies Playable);
        log(`VF : ${known.filter((e) => e.sound).length} FLAC sur ${known.length}, ${known.filter((e) => e.sound && offsets[e.number]).length} calés par le catalogue`);
        post({ type: "disc", label: d.label, volume: d.volume, episodes: known });
      } catch (x) { if (file === m.file) fail(null, x); }
      return;
    case "play": {
      stop();
      const ctl = (current = new AbortController()), before = playing, asked = performance.now();
      playing = (async () => {
        await before;                                                // un seul décodeur : la lecture d'avant s'arrête d'abord
        if (ctl.signal.aborted) return;
        try { await play(m.run, m.episode, m.from, asked, ctl); } catch (x) { if (!ctl.signal.aborted) { fail(m.run, x); ctl.abort(); } }
      })();
    }
  }
};
