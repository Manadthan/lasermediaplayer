/** FEAT-070 — fil de lecture : Drive, démuxage et décodage, hors du fil de dessin. */
import { DiscError, SECTOR, type ByteSource } from "./core/bytes.ts";
import { Decoder, type Decoded } from "./core/decoder.ts";
import { Demuxer, type Picture } from "./core/demux.ts";
import { Disc, type Episode } from "./core/disc.ts";
import { Drive, DriveError, type IsoFile } from "./core/drive.ts";
import { ReadAhead } from "./core/readahead.ts";
import { Timeline } from "./core/timeline.ts";
import type { FromWorker, ToWorker } from "./protocol.ts";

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
const timelines = new Map<number, Timeline>();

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
const wake = () => { waiting?.(); waiting = null; };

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

async function play(run: number, episode: Episode, from: number, signal: AbortSignal) {
  if (!disc || !file) throw new DiscError("Aucun disque ouvert.");
  const dec = await decoder, source: ByteSource = drive.source(file, signal);
  const sector = (s: number) => source.read(s * SECTOR, SECTOR);
  const t0 = performance.now();
  let timeline = timelines.get(episode.title);
  if (!timeline) { timeline = await Timeline.build(await disc.cells(episode), sector); timelines.set(episode.title, timeline); }
  const at = from > 0 ? await timeline.seek(from, sector) : { sector: 0, time: 0, reads: 0 };
  signal.throwIfAborted();
  const seekMs = performance.now() - t0;

  const pictures: Picture[] = [];
  const demux = new Demuxer(timeline, (p) => pictures.push(p));
  demux.resync(); dec.flush();
  const errors0 = dec.errors, bytesPer90k = (timeline.sectors * SECTOR) / timeline.duration;
  const ahead = new ReadAhead(source, timeline, at.sector);
  let started = false, last = 0;
  const durations = new Map<number, number>();

  const progress = (force = false) => {
    const now = performance.now();
    if (!force && now - last < 250) return;
    last = now;
    post({ type: "progress", run, progress: {
      ahead: ahead.ready / bytesPer90k / 90_000, complete: ahead.complete, bytes: drive.bytes, activeMs: drive.activeMs,
      retries: drive.retries, decodeErrors: dec.errors - errors0, memory: ahead.held + dec.memory + allocated * 518_400,
    } });
  };
  const show = async (d: Decoded, ms: number) => {
    const duration = durations.get(d.pts) ?? 3753.75;
    durations.delete(d.pts);
    if (d.pts + duration <= from) return;                            // images d'avant la position demandée
    if (!started) { started = true; post({ type: "start", run, duration: timeline!.duration, aspect: demux.sequence?.aspect ?? 4 / 3, seekMs, seekReads: at.reads }); }
    // copie avant d'attendre : la zone du décodeur ne vaut que jusqu'au prochain appel
    const b = await buffer(d.data.length, signal);
    new Uint8Array(b).set(d.data);
    post({ type: "frame", run, decodeMs: ms, frame: { buffer: b, width: d.width, height: d.height, pts: d.pts, duration, bt709: d.bt709 } }, [b]);
  };

  // tant que la lecture attend une image libre, l'avance continue de se remplir : la page doit le savoir
  const timer = setInterval(() => progress(true), 250);
  try {
    let n = 0;
    for (;;) {
      const chunk = await ahead.take();
      signal.throwIfAborted();
      if (!chunk) demux.flush();
      for (let o = 0; chunk && o < chunk.data.length; o += SECTOR) demux.feed(chunk.virtual + o / SECTOR, chunk.data, o);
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
  } finally { clearInterval(timer); ahead.stop(); }
}

self.onmessage = async (e: MessageEvent<ToWorker>) => {
  const m = e.data;
  switch (m.type) {
    case "token": token = m.token; return;
    case "recycle": pool.push(m.buffer); wake(); return;
    case "stop": stop(); return;
    case "list":
      try { post({ type: "isos", files: await drive.listIsos() }); } catch (x) { fail(null, x); }
      return;
    case "open":
      stop(); timelines.clear(); disc = null; file = m.file;
      try {
        const t = performance.now(), d = await Disc.open(drive.source(m.file));
        if (file !== m.file) return;
        disc = d;
        log(`disque ${d.label} ouvert en ${Math.round(performance.now() - t)} ms`);
        post({ type: "disc", label: d.label, volume: d.volume, episodes: d.episodes });
      } catch (x) { if (file === m.file) fail(null, x); }
      return;
    case "play": {
      stop();
      const ctl = (current = new AbortController());
      const before = playing;
      playing = (async () => {
        await before;                                                // un seul décodeur : la lecture d'avant s'arrête d'abord
        if (ctl.signal.aborted) return;
        try { await play(m.run, m.episode, m.from, ctl.signal); } catch (x) { if (!ctl.signal.aborted) fail(m.run, x); }
      })();
    }
  }
};
