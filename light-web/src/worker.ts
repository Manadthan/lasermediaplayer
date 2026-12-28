/** FEAT-070 — fil de lecture : Drive, démuxage et décodage, hors du fil de dessin. */
import { WholeFrames, type Seen } from "./core/fields.ts";
import { AC3_FRAME, type Ac3Frame } from "./core/ac3.ts";
import { DiscError, SECTOR, type ByteSource } from "./core/bytes.ts";
import { Decoder, type Decoded } from "./core/decoder.ts";
import { Demuxer, type Picture } from "./core/demux.ts";
import plus from "../build/offsets.json";
import { Images } from "./images.ts";
import { Packs } from "./core/packs.ts";
import { disk } from "./packdisk.ts";
import { SpuAssembler } from "./core/spu.ts";
import { filmOf, merge, usVoice, voiceOf, type Catalog } from "./core/catalog.ts";
import { cdOf } from "./core/cd.ts";
import { Disc, type Episode } from "./core/disc.ts";
import { MenuReader, MenuSession, Navigator } from "./core/menu.ts";
import { rgba } from "./core/yuv.ts";
import { Drive, DriveError, type FlacId, type IsoFile, type Tree } from "./core/drive.ts";
import { Blocks, flacFrom, openFlac, type FlacInfo } from "./core/flac.ts";
import { Store } from "./core/store.ts";
import { Timeline } from "./core/timeline.ts";
import { LANGS, parse, subtitlesOf, type Lang } from "./core/subtitles.ts";
import { withSilences } from "./core/silence.ts";
import { Skipper, TimeMap } from "./core/timemap.ts";
import { FLACS, nameSounds, nameSubtitles, streamOf, isFlac, type TrackId } from "./core/tracks.ts";
import type { FromWorker, Playable, Roots, ToWorker } from "./protocol.ts";

const post = (m: FromWorker, transfer: Transferable[] = []) => (self as unknown as Worker).postMessage(m, transfer);
const log = (line: string) => post({ type: "log", line });

/** Images décodées au plus : dans la file de la page, à l'écran ou en route. */
const FRAMES = 20;
let token = "";
const drive = new Drive(() => token, {
  fetch: (...a) => fetch(...a), now: () => performance.now(), log,
  sleep: (ms) => new Promise((r) => setTimeout(r, ms)),
});
/** Épisodes gardés sur l'appareil (FEAT-086) : lus là, sinon sur Drive. */
const packs = new Packs(disk, (f, signal) => drive.source(f, signal), () => { telling ??= setTimeout(tellPacks, 300); }, log);
let telling: ReturnType<typeof setTimeout> | undefined;
async function tellPacks() { telling = undefined; const free = await disk.free().catch(() => null); post({ type: "packs", packs: packs.list(), free }); }
const loaded = packs.load().catch((e: unknown) => log(`épisodes gardés illisibles : ${(e as Error).message}`));
const source = (f: { id: string; size: number }, signal?: AbortSignal, priority?: "high") => packs.over(f, drive.source(f, signal, priority));
let file: IsoFile | null = null;
let disc: Disc | null = null;
/** FLAC, sous-titres et catalogues de Drive, lus au premier disque ouvert. */
let library: { flacs: IsoFile[]; subtitles: IsoFile[]; catalog: Catalog } | null = null;
/** Ce qui reste d'un saut ou d'une piste à l'autre : l'épisode ouvert, sa réserve et son dernier FLAC. */
interface Voice { id: FlacId; blocks: Blocks; info: FlacInfo }
interface Ready { title: number; timeline: Timeline; store: Store; voice: Voice | null; quit: AbortController }
let ready: Ready | null = null;

/** Son décodé d'avance (s) ; la page dit où en est l'écoute. */
const SOUND_AHEAD = 8, RATE = 48_000;
/** Son du DVD : démuxé au moins jusque-là après l'image à décoder (90 kHz) ; sans son plus loin que [MUTE] : piste illisible. */
const DVD_AHEAD = 2 * 90_000, MUTE = 6 * 90_000;
let heard = { run: 0, sample: 0 };
let listening: (() => void) | null = null;

// Images recyclées entre les deux fils
let pool: ArrayBuffer[] = [];
let allocated = 0, frameBytes = 0;
let waiting: (() => void) | null = null;
async function buffer(size: number, signal: AbortSignal): Promise<ArrayBuffer> {
  frameBytes = size;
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

/** Panne d'une piste son : l'autre peut encore servir. */
class TrackError extends Error {
  readonly track: TrackId; readonly why: unknown;
  constructor(track: TrackId, why: unknown) { super(); this.track = track; this.why = why; }
}
function fail(run: number | null, e: unknown) {
  const [why, track] = e instanceof TrackError ? [e.why, e.track] as const : [e];
  const kind = why instanceof DriveError ? why.kind : why instanceof DiscError ? "content" : "other";
  post({ type: "error", run, kind, message: String((why as Error)?.message ?? why), track });
}

/** Catalogues de Drive d'abord, puis celui de Plus ; un Drive sans catalogue lisible ne bloque rien, un accès expiré si. */
async function readLibrary() {
  const without = (what: string) => (e: unknown): never[] => {
    if (e instanceof DriveError && e.kind === "auth") throw e;
    log(`${what} de Drive illisibles : ${(e as Error).message}`); return [];
  };
  if (!roots) throw new DriveError("missing", "Choisis d'abord le dossier des DVD.");
  const { files } = await tree(), named = (...ends: string[]) => files.filter((f) => ends.some((e) => f.name.toLowerCase().endsWith(e)));
  const flacs = named(".flac"), subtitles = named(".srt", ".vtt"), sources = await drive.catalogs(files).catch(without("catalogues"));
  const catalog = merge([...sources, { name: "", text: JSON.stringify(plus), embedded: true }]);
  log(`catalogues : ${catalog.loaded} (${sources.length} de Drive), ${catalog.discs.length} disques${catalog.errors.map((e) => ` ; ${e}`).join("")}`);
  return { flacs, subtitles, catalog };
}

/** Répliques d'un fichier de Drive ; aucune : illisible. */
async function readSubtitles(title: number, lang: Lang, f: IsoFile) {
  const name = `sous-titres ${lang.toUpperCase()} du titre ${title}`;
  try {
    if (f.size < 1 || f.size > 4e6) throw new Error(`${f.size} octets`);
    const { cues, ignored, charset } = parse(await source(f).read(0, f.size));
    log(`${name} : ${cues.length} répliques (${charset})${ignored ? `, ${ignored} illisibles ignorées` : ""}`);
    post({ type: "subtitles", title, lang, cues: cues.length ? cues : null });
  } catch (e) { log(`ERREUR ${name} : ${(e as Error).message}`); post({ type: "subtitles", title, lang, cues: null }); }
}

let current: AbortController | null = null;
/** Vrai de « lire » à la fin ou à l'arrêt : le réseau est pour le film. */
let reading = false;
const images = new Images(drive, () => reading, (f, side, blob) => post({ type: "image", id: f.id, side, blob }), log);

/** Dossiers choisis, et ce qu'il y a dans celui des DVD : lu une fois, puis à chaque « list ». */
let roots: Roots | null = null, dvds: Promise<Tree> | null = null;
function tree(): Promise<Tree> {
  if (dvds) return dvds;
  const mine = drive.walk(roots!.dvd.id, roots!.cd?.id).catch((e: unknown) => {
    if (dvds === mine) dvds = null;
    throw e instanceof DriveError && e.kind === "missing" ? new DriveError("missing", "Le dossier des DVD n'est plus sur Drive : choisis-le de nouveau avec « Dossiers des DVD et des CD », en bas de l'accueil.") : e;
  });
  return (dvds = mine);
}
/** ISO du dossier des DVD, images des seuls dossiers où il y en a, puis CD ; le dossier choisi ne nomme pas de série. */
async function readShelf(asked: Roots) {
  roots = asked; dvds = null; library = null;
  const t = performance.now(), all = await tree(), isos = all.files.filter((f) => f.name.toLowerCase().endsWith(".iso")), used = new Set(isos.map((f) => f.folder ?? ""));
  if (roots !== asked) return;                                       // d'autres dossiers choisis entre-temps
  const pictures = all.files.filter((f) => f.picture && used.has(f.folder ?? ""));
  log(`${isos.length} ISO dans ${used.size} dossier(s), ${pictures.length} images ; ${all.folders.size + 1} dossiers lus en ${Math.round(performance.now() - t)} ms${all.full ? " ; ERREUR trop de dossiers, liste coupée" : ""}`);
  post({ type: "isos", files: isos, images: pictures, folders: [...all.paths].filter(([id]) => used.has(id)) });
  const lost = (e: unknown) => { if (e instanceof DriveError && e.kind === "auth") throw e; log(`CD audio illisibles : ${(e as Error).message}`); return null; };
  const cds = asked.cd ? (await drive.walk(asked.cd.id).then((t) => drive.cds(t)).catch(lost))?.map((f) => cdOf(f, f.json)) : [];
  if (roots !== asked) return;
  if (cds) { log(`${cds.length} CD audio`); post({ type: "cds", cds }); }
  if (pictures.length && cds) await images.tidy([...pictures, ...cds.flatMap((d) => Object.values(d.images).flat())]).catch(() => {});
}
/** Images entières du titre en cours, pour ne mesurer que les contours utiles. */
const nature = new WholeFrames();
let natureOf: number | null = null;
let playing: Promise<void> = Promise.resolve();
function stop() { current?.abort(); current = null; reading = false; wake(); images.pump(); }

function forget() { ready?.store.clear(); ready?.quit.abort(); ready = null; }
async function prepare(episode: Pick<Episode, "title" | "part">, signal: AbortSignal): Promise<Ready> {
  if (ready?.title === episode.title) return ready;
  forget();
  const iso = file!, near: ByteSource = source(iso, signal);
  const timeline = await Timeline.build(await disc!.cells(episode), (s) => near.read(s * SECTOR, SECTOR));
  signal.throwIfAborted();
  return (ready = { title: episode.title, timeline, store: new Store((s) => source(iso, s), timeline), voice: null, quit: new AbortController() });
}
/** FLAC de la piste [id] : en-tête lu en même temps que les repères de l'image. */
async function openVoice(episode: Playable, id: FlacId, signal: AbortSignal): Promise<{ voice: Voice; quit: AbortController | null }> {
  if (ready?.title === episode.title && ready.voice?.id === id) return { voice: ready.voice, quit: null };
  const quit = new AbortController(), blocks = new Blocks(source(episode.flacs[id]!.file, quit.signal, "high"));
  signal.addEventListener("abort", () => { if (ready?.quit !== quit) quit.abort(); }, { once: true });
  try {
    const info = await openFlac(blocks);
    if (info.rate !== RATE) throw new DiscError(`son à ${info.rate} Hz : la page ne lit que ${RATE} Hz.`);
    return { voice: { id, blocks, info }, quit };
  } catch (e) { signal.throwIfAborted(); throw new TrackError(id, e); }
}

/** Décode le FLAC à partir de l'instant [from] du son (90 kHz), avec [SOUND_AHEAD] secondes d'avance sur l'écoute. */
async function speak(run: number, { blocks, info }: Voice, dec: Decoder, map: TimeMap, from: number, signal: AbortSignal) {
  blocks.eager = false;
  const at = (t: number) => Math.round((t * RATE) / 90_000), sample = at(from), file = flacFrom(dec, blocks, info, at(map.toFile(from)), signal);
  for await (const block of map.silences.length ? withSilences(file, map.silences.map((s) => ({ file: at(s.file), length: at(s.length) }))) : file) {
    blocks.eager = true;
    post({ type: "sound", run, block }, block.channels.map((c) => c.buffer));
    while (block.sample - (heard.run === run ? heard.sample : sample) > SOUND_AHEAD * RATE) {
      await new Promise<void>((r) => { listening = r; });
      signal.throwIfAborted();
    }
  }
  signal.throwIfAborted();
  post({ type: "sound-end", run });
}

/** Son du DVD : trames AC-3 du flux → échantillons à leur place, bout à bout tant que les repères le permettent. */
function dvdSpeaker(run: number, dec: Decoder, track: TrackId, stream: number, from: number) {
  dec.resetAc3();
  let next = NaN;
  const s = {
    stream, end: from, blocks: 0, errors: 0,
    /** Plus de son dans le flux jusqu'à [to] : silence. */
    skip: (to: number) => { s.end = to; post({ type: "sound", run, block: { sample: Math.round((to * RATE) / 90_000), channels: [new Float32Array(1)] } }); },
    emit: ({ data, pts }: Ac3Frame) => {
      const got = dec.ac3(data);
      s.end = pts + AC3_FRAME;
      if (!got) { s.errors++; return; }
      if (got.rate !== RATE) throw new TrackError(track, new DiscError(`Son du DVD à ${got.rate} Hz : la page ne lit que ${RATE} Hz.`));
      const at = Math.round((pts * RATE) / 90_000), sample = Math.abs(at - next) <= RATE / 1000 ? next : at;
      next = sample + got.channels[0]!.length; s.blocks++;
      if (s.end > from) post({ type: "sound", run, block: { sample, channels: got.channels } }, got.channels.map((c) => c.buffer));
    },
  };
  return s;
}

async function play(run: number, episode: Playable, track: TrackId, from: number, asked: number, abort: AbortController) {
  if (!disc || !file) throw new DiscError("Aucun disque ouvert.");
  const signal = abort.signal, t0 = performance.now(), since = () => Math.round(performance.now() - asked);
  const id = isFlac(track) ? track : null, stream = streamOf(track), flac = id && episode.flacs[id];
  if (id ? !flac : !episode.sounds.some((s) => s.stream === stream)) throw new TrackError(track, new DiscError("Cette piste n'existe pas pour cet épisode."));
  const dec = await decoder, map = new TimeMap(flac?.steps ?? null, flac?.film);
  const [open, spoken] = await Promise.all([prepare(episode, signal), id ? openVoice(episode, id, signal) : null]);
  if (spoken?.quit) { open.quit.abort(); open.voice = spoken.voice; open.quit = spoken.quit; }
  const { timeline, store } = open, voice = spoken?.voice ?? null;
  const opened = since();
  const speaking = voice && speak(run, voice, dec, map, map.toSound(from), signal)
    .catch((e) => { if (!signal.aborted) { fail(run, new TrackError(track, e)); abort.abort(); } });
  const own = voice ? null : dvdSpeaker(run, dec, track, stream!, from);
  const at = from > 0 ? await timeline.seek(from, (s) => store.sector(s, signal)) : { sector: 0, time: 0, reads: 0 };
  let next = store.index(at.sector);
  store.aim(next);
  const found = since(), kept = store.ready;

  const pictures: Picture[] = [];
  const demux = new Demuxer(timeline, (p) => pictures.push(p), own ?? undefined,
    episode.dvdSubtitles.length ? new SpuAssembler((packet) => post({ type: "spu", run, packet }, [packet.data.buffer as ArrayBuffer])) : undefined), skipper = new Skipper();
  demux.resync(); dec.flush();
  const errors0 = dec.errors, bytesPer90k = (timeline.sectors * SECTOR) / timeline.duration;
  let started = false, last = 0;
  const durations = new Map<number, number>();
  if (natureOf !== episode.title) { natureOf = episode.title; nature.forget(); }
  nature.reset();
  let seen: Seen[] = [];

  const progress = (force = false) => {
    const now = performance.now();
    if (!force && now - last < 250) return;
    last = now;
    post({ type: "progress", run, progress: {
      ahead: store.ready / bytesPer90k / 90_000, complete: store.complete, bytes: drive.bytes, activeMs: drive.activeMs,
      retries: drive.retries, decodeErrors: dec.errors - errors0, soundErrors: own ? own.errors : dec.flacErrors,
      memory: store.held + (open.voice?.blocks.held ?? 0) + dec.memory + allocated * frameBytes,
    } });
  };
  const show = async (d: Decoded, ms: number) => {
    const duration = durations.get(d.pts) ?? 3753.75;
    durations.delete(d.pts);
    nature.decoded(d.pts, d.votes);
    seen.push({ pts: map.toSound(d.pts), votes: d.votes, edges: !d.field || nature.proven ? dec.edges() : null });   // image désentrelacée : jamais accentuée, donc pas mesurée
    if (d.pts + duration <= from) return;                            // images d'avant la position demandée
    if (!started) {
      started = true;
      const detail = `arrêt ${Math.round(t0 - asked)}, ouverture ${opened}, position ${found} (${at.reads} repères), 1re image ${since()} ms ; ${(kept / 1e6).toFixed(1)} Mo déjà là`;
      post({ type: "start", run, duration: timeline.duration, aspect: episode.aspect, chapters: timeline.chapters(episode.kind === "title" ? Infinity : 5), detail });
    }
    const pts = map.toSound(d.pts);
    if (!skipper.show(pts, duration)) return;                        // palier du FLAC qui recule : = Light
    // copie avant d'attendre : la zone du décodeur ne vaut que jusqu'au prochain appel
    const quant = d.quant, b = await buffer(d.data.length + ((d.width + 15) >> 4) * ((d.height + 15) >> 4), signal);
    new Uint8Array(b).set(d.data); if (quant) new Uint8Array(b).set(quant, d.data.length);
    post({ type: "frame", run, decodeMs: ms, frame: { buffer: b, width: d.width, height: d.height, pts, duration, bt709: d.bt709, field: d.field, quant: !!quant, seen } }, [b]);
    seen = [];
  };

  // tant que la lecture attend une image libre, l'avance continue de se remplir : la page doit le savoir
  const timer = setInterval(() => progress(true), 250);
  try {
    let n = 0, over = false;
    while (!over || pictures.length) {
      // le son du DVD arrive dans le flux après l'image du même instant : prendre assez d'avance sur elle
      if (over || (pictures.length && (!own || own.end >= pictures[0]!.pts + DVD_AHEAD))) {
        const p = pictures.shift()!;
        durations.set(p.pts, p.duration);
        const t = performance.now(), d = dec.decode(p.data, p.pts), ms = performance.now() - t;
        if (d) await show(d, ms);
        if (++n % 8 === 0) await breathe();
        signal.throwIfAborted();
        progress();
        continue;
      }
      const chunk = await store.take(next++, signal);
      if (!chunk) { demux.flush(); over = true; if (own) post({ type: "sound-end", run }); }
      for (let o = 0; chunk && o < chunk.data.length; o += SECTOR) if (chunk.virtual + o / SECTOR >= at.sector) demux.feed(chunk.virtual + o / SECTOR, chunk.data, o);
      if (demux.scrambled) throw new DiscError("Cet ISO est encore chiffré (CSS) : la page ne peut pas le lire.");
      const reached = pictures.at(-1)?.pts ?? 0;
      if (own && (over || reached - Math.max(own.end, pictures[0]?.pts ?? 0) > MUTE)) {
        if (!own.blocks) throw new TrackError(track, new DiscError("Ce son du DVD est illisible."));
        if (!over) own.skip(reached);
      }
    }
    for (let d = dec.drain(); d; d = dec.drain()) await show(d, 0);
    if (!started) throw new DiscError("Aucune image lue dans cet épisode.");
    progress(true);
    post({ type: "end", run });
    await speaking;
  } finally { clearInterval(timer); }
}

// ---- Menu du DVD (FEAT-088) : son moteur n'est chargé qu'au premier menu ouvert
let navigator_: Promise<Navigator> | null = null;
function navigation() {
  const p = navigator_ ?? fetch(`menu.wasm?v=${VERSION}`).then((r) => { if (!r.ok) throw new Error(`erreur ${r.status}`); return r.arrayBuffer(); }).then((b) => Navigator.load(b))
    .catch((e: unknown) => { navigator_ = null; throw new DriveError("network", `moteur des menus non reçu : ${(e as Error).message}`); });
  return (navigator_ = p);
}
/** Images du menu : deux au plus en route. */
let sheets: ArrayBuffer[] = [], sheetsOut = 0, sheetBack: (() => void)[] = [];
const freed = () => { for (const ok of sheetBack.splice(0)) ok(); };
let menu: { run: number; session: MenuSession } | null = null;
/** Où s'entend le début de la musique des menus, dit par la page. */
let zero: number | null = null;

async function openMenu(run: number, signal: AbortSignal) {
  if (!disc || !file) throw new DiscError("Aucun disque ouvert.");
  forget();
  const t0 = performance.now(), d = disc, [dec, nav, target] = await Promise.all([decoder, navigation(), d.targets()]);
  signal.throwIfAborted();
  const reader = new MenuReader(source(file, signal), signal);
  sheets = []; sheetsOut = 0;
  signal.addEventListener("abort", freed, { once: true });
  let first = true;
  const session = new MenuSession(nav, reader, dec, {
    image: async (x, aspect) => {
      const size = x.width * x.height * 4;
      while (sheetsOut >= 2) { await new Promise<void>((ok) => { sheetBack.push(ok); }); signal.throwIfAborted(); }
      let b = sheets.pop(); if (b?.byteLength !== size) b = new ArrayBuffer(size);
      rgba(x, new Uint8ClampedArray(b)); sheetsOut++;
      if (first) { first = false; log(`menu : 1re image après ${Math.round(performance.now() - t0)} ms, ${(reader.bytes / 1e6).toFixed(1)} Mo lus`); }
      post({ type: "menu-image", run, buffer: b, width: x.width, height: x.height, aspect }, [b]);
    },
    drawing: (image) => post({ type: "menu-drawing", run, image }),
    buttons: (buttons, now) => { log(`menu : ${buttons.length} boutons, le ${now} en cours, ${(reader.bytes / 1e6).toFixed(1)} Mo lus`); post({ type: "menu-buttons", run, buttons }); },
    wanted: (title, chapter) => target(title, chapter) !== null,
    bonus: (title) => log(`menu : titre ${title}, absent de la liste, lu dans le menu`),
    sound: (block) => post({ type: "menu-sound", run, block }, block?.channels.map((c) => c.buffer)), log,
  }, signal);
  menu = { run, session }; session.heard(zero);
  let to: { title: number; chapter: number };
  try { to = await session.run(); }
  catch (e) { if (e instanceof WebAssembly.RuntimeError) { navigator_ = null; log(`ERREUR moteur des menus arrêté : ${e.message}`); throw new DiscError("Menu indisponible : ce disque a arrêté le moteur des menus."); } throw e; }
  finally { menu = null; sheets = []; }
  const { episode, chapter } = target(to.title, to.chapter)!;
  let from: number | null = null;
  if (to.chapter > 1 && chapter > 1) from = (await prepare(episode, signal)).timeline.cells.find((c) => c.cell.chapter >= chapter)?.start ?? null;
  log(`menu : titre ${to.title}, chapitre ${to.chapter} → titre ${episode.title} de la liste${from === null ? "" : `, chapitre ${chapter}`} ; ${(reader.bytes / 1e6).toFixed(1)} Mo lus`);
  signal.throwIfAborted();
  post({ type: "menu-title", run, title: episode.title, from });
}

self.onmessage = async (e: MessageEvent<ToWorker>) => {
  const m = e.data;
  switch (m.type) {
    case "token": token = m.token; return;
    case "recycle": pool.push(m.buffer); wake(); return;
    case "heard": heard = m; listening?.(); listening = null; return;
    case "stop": stop(); forget(); return;
    case "menu-back": sheetsOut--; if (menu) sheets.push(m.buffer); freed(); return;
    case "menu-act": if (m.act === "heard") { zero = m.zero === null ? null : m.zero - performance.timeOrigin; menu?.session.heard(zero); return; } if (menu?.run !== m.run) return; if (m.act === "press") menu.session.activate(m.button); else if (m.act === "root") menu.session.root(); else menu.session.pause(m.on); return;
    case "subtitles": for (const l of LANGS) { const f = m.files[l]; if (f) void readSubtitles(m.title, l, f); } return;
    case "list":
      try { await readShelf(m.roots); } catch (x) { fail(null, x); }
      post({ type: "listed" });
      return;
    case "keep": await loaded; try { await packs.add(m.file, m.disc, m.episode); } catch (x) { log(`ERREUR téléchargement refusé : ${(x as Error).message}`); post({ type: "unkept", message: (x as Error).message }); } return;
    case "pack": await loaded; if (m.act === "resume") packs.resume(m.key); else if (m.act === "stop") packs.stop(m.key); else await packs.remove(m.key); return;
    case "hold": packs.pause(m.on); return;
    case "image": images.ask(m.file, m.side); return;
    case "open":
      stop(); forget(); disc = null; natureOf = null; file = m.file;
      try {
        await loaded;
        if (m.kept) {
          const heads = packs.of(m.file); if (!heads.length) throw new DiscError("Cet épisode n'est plus sur l'appareil.");
          const d = await Disc.open(source(m.file), m.file.name); if (file !== m.file) return;
          disc = d; log(`disque ${d.label} ouvert hors ligne, ${heads.length} épisodes gardés`);
          post({ type: "disc", ...heads[0]!.disc, episodes: heads.map((h) => h.episode), kept: true, menu: false }); return;
        }
        const t = performance.now(), from = roots, [d, lib] = await Promise.all([Disc.open(source(m.file), m.file.name), library ?? readLibrary()]);
        if (from === roots) library = lib;
        const [id, tracks] = await Promise.all([d.id(), Promise.all(d.episodes.map((e) => d.tracks(e)))]);
        if (file !== m.file) return;
        disc = d;
        log(`disque ${d.label} ouvert en ${Math.round(performance.now() - t)} ms, ${d.episodes.filter((e) => !e.minor).length} titres sur ${d.episodes.length}${d.problem ? ` ; disposition inattendue : ${d.problem}` : ""}`);
        const key = { id, label: d.label, volume: d.volume };
        const found = d.episodes.map((e) => FLACS.map((t) => (e.kind === "title" ? filmOf(lib.catalog, key, e.title, lib.flacs, t, () => log(`titre ${e.title} : le FLAC cité par le catalogue n'est pas sur ce Drive`))  : e.kind === "us" ? usVoice(lib.catalog, key, e.number, lib.flacs, t) : voiceOf(lib.catalog, key, e.number, lib.flacs, t, e.kind === "gt"))));
        const episodes = d.episodes.map((e, i): Playable => ({ ...e, flacs: Object.fromEntries(FLACS.flatMap((t, k) => { const v = found[i]![k]; return v?.rate === 1 ? [[t, { file: v.file, steps: v.steps, film: v.film }]] : []; })), sounds: nameSounds(tracks[i]!.sounds), aspect: tracks[i]!.aspect,
          subtitles: subtitlesOf(e, m.file.name, lib.subtitles), dvdSubtitles: nameSubtitles(tracks[i]!.subtitles), palette: tracks[i]!.palette, lines: tracks[i]!.lines }));
        const count = (k: number) => {
          const all = found.map((f) => f[k]), odd = all.filter((v) => v && v.rate !== 1).length;
          return `${all.filter((v) => v?.rate === 1).length} FLAC sur ${episodes.length}, ${all.filter((v) => v?.catalog).length} calés par un catalogue${odd ? `, ${odd} à un rythme non pris en charge` : ""}`;
        };
        log(`VF : ${count(0)} ; JP TV : ${count(1)} ; ` +
          `son du DVD : ${[...new Set(tracks.map((t) => t.sounds.map((s) => `${s.lang || "?"} ${s.codec}`).join(" + ") || "aucun"))].join(", ")}`);
        log(`sous-titres : ${LANGS.map((l) => `${l.toUpperCase()} pour ${episodes.filter((e) => e.subtitles[l]).length}`).join(", ")} ${d.episodes[0]?.kind === "title" ? "titres" : "épisodes"} sur ${episodes.length} ; ` +
          `sur le DVD : ${[...new Set(episodes.flatMap((e) => e.dvdSubtitles.map((s) => s.label)))].join(", ") || "aucun"}`);
        post({ type: "disc", name: d.name, id, label: d.label, episodes, kept: false, menu: d.hasMenu });
      } catch (x) { if (file === m.file) fail(null, x); }
      return;
    case "menu": {
      stop(); reading = true;
      const ctl = (current = new AbortController()), before = playing;
      playing = (async () => {
        await before;
        if (ctl.signal.aborted) return;
        try { await openMenu(m.run, ctl.signal); }
        catch (x) { if (!ctl.signal.aborted) { log(`ERREUR menu : ${(x as Error).message}`); post({ type: "menu-error", run: m.run, kind: x instanceof DriveError ? x.kind : x instanceof DiscError ? "content" : "other", message: String((x as Error)?.message ?? x) }); } }
      })();
      return;
    }
    case "play": {
      stop(); reading = true;
      const ctl = (current = new AbortController()), before = playing, asked = performance.now();
      playing = (async () => {
        await before;                                                // un seul décodeur : la lecture d'avant s'arrête d'abord
        if (ctl.signal.aborted) return;
        try { await play(m.run, m.episode, m.track, m.from, asked, ctl); } catch (x) { if (!ctl.signal.aborted) { fail(m.run, x); ctl.abort(); } }
      })();
    }
  }
};
