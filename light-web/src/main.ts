/** FEAT-070 à FEAT-073 — la page : connexion Google, volumes et épisodes, image calée sur la piste choisie, sous-titres, enchaînement, filtre d'image, mesures. */
import { authorizeUrl, parseReturn, clientIdIn, type Token } from "./core/auth.ts";
import { pretty, shelf } from "./core/disc.ts";
import type { IsoFile } from "./core/drive.ts";
import { LABELS, type Profile } from "./core/image.ts";
import { Presenter, summary } from "./core/presenter.ts";
import { LANGS, textAt, type Cue, type Lang } from "./core/subtitles.ts";
import { TimeMap } from "./core/timemap.ts";
import * as journal from "./journal.ts";
import { Renderer } from "./render.ts";
import { Sound } from "./sound.ts";
import { choose as pick, isFlac, labelOf, preference, tracksOf, type TrackId } from "./core/tracks.ts";
import type { Frame, FromWorker, Playable, Progress, ToWorker } from "./protocol.ts";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const read = <T>(key: string): T | null => { try { return JSON.parse(localStorage.getItem(`lmp.${key}`) ?? "null") as T | null; } catch { return null; } };
const write = (key: string, v: unknown) => (v === null ? localStorage.removeItem(`lmp.${key}`) : localStorage.setItem(`lmp.${key}`, JSON.stringify(v)));
const clock = (t: number) => { const s = Math.max(0, Math.floor(t / 90_000)); return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`; };
const log = journal.log;

/** Avance voulue avant de démarrer (réseau rapide, ou lent), puis après une coupure (s de vidéo) ; et pour le son. */
const FAST_AHEAD = 1.5, START_AHEAD = 3, REBUFFER_AHEAD = 5, START_FRAMES = 8, SOUND_AHEAD = 1;
/** Débit (Mbit/s) à partir duquel l'avance se remplit nettement plus vite qu'elle ne se vide. */
const FAST = 14;
/** [position] : instant de l'image (90 kHz), pas du FLAC. */
interface Saved { file: IsoFile; episode: Playable; position: number; track?: string }
/** Attente avant l'épisode suivant (s), comme Light. */
const COUNTDOWN = 5;

/** Taille des sous-titres : hauteur d'une ligne, en part de la hauteur de l'image (= `SubtitleSize`) ; marge du bas et des côtés. */
const SIZES = { small: ["Petite", 0.045], medium: ["Moyenne", 0.058], large: ["Grande", 0.075] } as const, MARGIN = 0.06;
type Size = keyof typeof SIZES;

// ---------------------------------------------------------------- Accueil et connexion

const standalone = matchMedia("(display-mode: standalone)").matches || (navigator as { standalone?: boolean }).standalone === true;
let token = read<Token>("token");
let files: IsoFile[] = [];
let file: IsoFile | null = null;
let episodes: Playable[] = [];     // du disque ouvert
let saved = read<Saved>("saved");
/** « Épisode 5 », nom du film, « Titre 3 » ; un point de reprise d'avant FEAT-074 n'a que le n° d'épisode. */
const labelEpisode = (e: Playable) => (e.kind === "title" ? e.name || `Titre ${e.title}` : `Épisode ${e.number}`);
const logged = (e: Playable) => (e.kind === "title" ? `titre ${e.title}` : `épisode ${e.number}`);
function resumeText({ episode: e, file: f }: Saved) {
  if (e.kind === "gt") return `Reprendre l'épisode ${e.number} de Dragon Ball GT à`;
  return e.kind === "title" ? `Reprendre ${e.name ? `« ${e.name} »` : `${pretty(f.name)}, titre ${e.title},`} à` : `Reprendre l'épisode ${e.number} à`;
}
const connected = () => token !== null && token.expiresAt > Date.now() + 30_000;

function notice(text: string | null) { $("notice").hidden = !text; $("notice").textContent = text ?? ""; }

function signIn() {
  const typed = $<HTMLInputElement>("client").value.trim() || (read<string>("client") ?? ""), id = clientIdIn(typed);
  if (!id) {
    closePlayer();
    notice(/GOCSPX/i.test(typed) ? "C'est le code secret du client, pas son ID. Copie la ligne « ID client », qui finit par .apps.googleusercontent.com."
      : "Aucun ID client dans ce texte : il commence par des chiffres et finit par .apps.googleusercontent.com.");
    return;
  }
  write("client", id);
  const state = crypto.randomUUID();
  write("state", state); write("playing", null);
  log("Google : ouverture de la connexion");
  journal.save();
  location.assign(authorizeUrl(id, new URL(".", location.href).href.split(/[?#]/)[0]!, state));
}

function home() {
  $("home").hidden = false;
  $("connect").hidden = connected();
  $("install").hidden = standalone;
  $("forget").hidden = !read<string>("client");
  $<HTMLInputElement>("client").value = read<string>("client") ?? "";
  $("resume").hidden = !connected() || !saved;
  if (saved) $("resume-button").textContent = `${resumeText(saved)} ${clock(saved.position)}`;
  $("isos").hidden = !connected() || file !== null;
  $("disc").hidden = !connected() || file === null;
}

function item(list: HTMLElement, text: string, action: () => void) {
  const b = document.createElement("button"), li = document.createElement("li");
  b.textContent = text; b.onclick = action; li.append(b); list.append(li);
}
function showFiles() {
  const list = $("iso-list"), q = $<HTMLInputElement>("filter").value.trim().toLowerCase(), rest = $("other-list");
  list.replaceChildren(); rest.replaceChildren();
  let others = 0;
  for (const { name, discs } of shelf(files.filter((f) => `${f.name} ${pretty(f.name)}`.toLowerCase().includes(q)))) {
    const h = document.createElement("h2"), ul = document.createElement("ul");
    h.textContent = name;
    for (const { file: f, label, playable } of discs)
      if (playable) item(ul, label, () => open(f)); else { const li = document.createElement("li"); li.textContent = label; rest.append(li); others++; }
    if (ul.childElementCount) list.append(h, ul);
  }
  $("others").hidden = !others; $("others-count").textContent = `Pas encore lisibles ici (${others})`;
  if (files.length && !list.childElementCount) list.textContent = "Aucun disque ne porte ce nom.";
}
/** Épisodes ou titres du disque ouvert ; [all] : les courts et les jumeaux aussi. */
function showTitles(all: boolean) {
  $("episodes").replaceChildren();
  for (const ep of episodes) if (all || !ep.minor) {
    const parts = [labelEpisode(ep) + (ep.kind === "gt" ? ` — ${ep.name}` : "")];
    if (ep.kind === "title") parts.push(ep.ms < 60_000 ? `${Math.round(ep.ms / 1000)} s` : `${Math.round(ep.ms / 60_000)} min`);
    const tracks = tracksOf(ep).map((t) => labelOf(ep, t)), langs = langsOf(ep).map(upper);
    parts.push(...(tracks.length ? tracks : ["aucun son lisible ici"]), ...(langs.length ? [`ST ${langs.join(" ")}`] : []));
    item($("episodes"), parts.join(" · "), () => play(ep, 0));
  }
  $("all-titles").hidden = all || !episodes.some((ep) => ep.minor);
}
function open(f: IsoFile) {
  sound.unlock();
  file = f;
  $("disc-name").textContent = "Lecture du disque…"; $("episodes").replaceChildren(); $("all-titles").hidden = $("disc-note").hidden = true;
  notice(null); home();
  send({ type: "open", file: f });
}

// ---------------------------------------------------------------- Fil de lecture

const worker = new Worker(`worker.js?v=${VERSION}`);
const send = (m: ToWorker, transfer: Transferable[] = []) => worker.postMessage(m, transfer);
const recycle = (f: Frame) => send({ type: "recycle", buffer: f.buffer }, [f.buffer]);
let autoplay: Saved | null = null;

worker.onerror = (e) => { log(`erreur du fil de lecture : ${e.message}`); notice("La page n'a pas pu démarrer sa partie lecture."); };
worker.onmessage = (e: MessageEvent<FromWorker>) => {
  const m = e.data;
  if ("run" in m && m.run !== null && m.run !== run) { if (m.type === "frame") recycle(m.frame); return; }   // lecture déjà quittée
  switch (m.type) {
    case "ready": log("décodeur prêt"); break;
    case "log": log(m.line); break;
    case "isos":
      files = m.files; log(`${files.length} ISO sur Drive`); showFiles();
      notice(files.length ? null : "Aucun fichier .iso trouvé sur ce Drive.");
      break;
    case "disc":
      episodes = m.episodes; subsOf = 0;
      $("disc-name").textContent = m.name;
      showTitles(false);
      $("disc-note").hidden = !m.episodes.some((ep) => ep.dvdSubtitles.length);
      if (!renderer) try { renderer = screenRenderer(); renderer.prepare(); log("filtres préparés"); } catch (e) { log(`filtres non préparés : ${(e as Error).message}`); }
      if (autoplay) { const s = autoplay, ep = m.episodes.find((x) => x.title === s.episode.title); autoplay = null; if (ep) play(ep, s.position, s.track); }
      break;
    case "subtitles": received(m.title, m.lang, m.cues); break;
    case "start":
      duration = m.duration; aspect = m.aspect;
      log(`début du flux : ${m.detail}`);
      resize(); break;
    case "frame": decodeMs.push(m.decodeMs); presenter?.push(m.frame); break;
    case "sound": sound.push(m.block); break;
    case "sound-end": sound.finish(); break;
    case "progress": progress = m.progress; break;
    case "end": if (presenter) presenter.complete = true; break;
    case "error": failed(m.kind, m.message, m.track); break;
  }
};

function failed(kind: string, message: string, culprit?: TrackId) {
  log(`ERREUR ${kind}${culprit ? `, piste ${episode ? labelOf(episode, culprit) : culprit}` : ""} : ${message}`);
  autoplay = null;
  if (kind === "auth") {
    token = null; write("token", null);
    if (presenter) { remember(); halt(); expired(); }
    else { notice(`${message}. Reconnecte-toi.`); home(); }
    return;
  }
  const text = kind === "network" ? `Réseau perdu (${message}).` : message;
  if (presenter && episode) { remember(); const at = map.toVideo(presenter.position), ep = episode; halt();
    // un fichier illisible le restera : les autres pistes d'abord
    const retry: Choice = ["Réessayer", () => play(ep, at, track)], swap = culprit ? tracksOf(ep).filter((t) => t !== culprit).map((t): Choice => [`Écouter : ${labelOf(ep, t)}`, () => play(ep, at, t)]) : [];
    tell(culprit && isFlac(culprit) ? `${labelOf(ep, culprit)} : ${text}` : text, ...(kind === "network" ? [retry, ...swap] : [...swap, retry]));
  }
  else { notice(text); file = null; home(); }
}

// ---------------------------------------------------------------- Lecteur

let renderer: Renderer | null = null;
let profile: Profile = read<Profile>("profile") === "anime90s" ? "anime90s" : "puriste";
let used = new Set<Profile>();     // filtres vus pendant l'épisode
let presenter: Presenter<Frame> | null = null;
let episode: Playable | null = null;
let track: TrackId = "fr_vf";
let map = new TimeMap(null);
const sound = new Sound(log);
sound.setTrim(read<number>("trim") ?? 0);
sound.onError = (m) => failed("content", m);
sound.onStarved = () => { if (presenter?.state === "playing") { presenter.rebuffers++; presenter.buffer(); } };
let run = 0;
let duration = 0, aspect = 4 / 3;
let progress: Progress | null = null;
let wanted = true;                 // lecture demandée (false : pause)
let halted = false;                // arrêt sur erreur : plus rien n'arrive
let asked = 0;                     // instant du toucher, tant que l'image ne bouge pas encore
let seeking = false;
let lock: { release(): Promise<void> } | null = null;

// Mesures : cumul de la lecture et fenêtre de 10 s
let decodeMs: number[] = [], drawMs: number[] = [];
let intervals: number[] = [];
let drift: number[] = [], drifts: number[] = [];       // image − son (ms, > 0 : image en avance)
let reports = 0, heardAt = 0;
let lastFrame = 0, vsync = 1000 / 60;
let windowAt = 0, windowBytes = 0, windowActive = 0, windowShown = 0, windowLost = 0;
let total = { shown: 0, lost: 0, rebuffers: 0 };
let line = "";

async function awake(on: boolean) {
  try {
    if (!on) { await lock?.release(); lock = null; return; }
    lock = await navigator.wakeLock.request("screen");
  } catch (e) { log(`écran allumé non garanti : ${(e as Error).message}`); }
}

/** Accès Google expiré : la page garde l'endroit et la piste, « Reprendre » y revient. */
function expired() { token = null; write("token", null); tell("Ton accès Google a expiré.", ["Se reconnecter", signIn]); }

/** [on] : piste voulue, sinon la dernière choisie, sinon la première de l'épisode (voir `choose`). */
function play(ep: Playable, from: number, on?: string) {
  sound.unlock();
  const chosen = pick(ep, on, read<string>("track") ?? "fr_vf");
  if (!chosen) { closePlayer(); notice(`${labelEpisode(ep)} : aucun FLAC sur ton Drive, et le son du DVD n'est pas dans un format que la page sait lire.`); return; }
  const steps = isFlac(chosen) ? ep.flacs[chosen]!.steps : null;
  if (!connected()) {
    if (file) { saved = { file, episode: ep, position: from, track: chosen }; write("saved", saved); }
    if (!$("player").hidden) expired(); else { token = null; notice("Ton accès Google a expiré."); home(); }
    return;
  }
  try { renderer ??= screenRenderer(); } catch (e) { failed("content", (e as Error).message); return; }
  if (!episode) {
    total = { shown: 0, lost: 0, rebuffers: 0 }; line = ""; drifts = []; reports = 0; used = new Set([profile]);
    log(`LECTURE ${logged(ep)} depuis ${clock(from)}, piste ${labelOf(ep, chosen)}${steps ? `, ${steps.length} paliers` : ""}, filtre ${LABELS[profile]}`);
    write("playing", { episode: logged(ep), since: Date.now() });
  }
  episode = ep; track = chosen; map = new TimeMap(steps);
  $("track").textContent = `Piste : ${labelOf(ep, chosen)}`; $("title").textContent = labelEpisode(ep);
  $("home").hidden = true; $("player").hidden = false;
  loadSubtitles(ep);
  begin(from);
  void awake(true);
}

/** (Re)lance le flux à la position [from] : début, saut, nouvel essai. */
function begin(from: number) {
  bank();
  run++; halted = false; wanted = true; asked = performance.now(); progress = null;
  presenter?.clear();
  presenter = new Presenter<Frame>(map.toSound(from), recycle);
  sound.reset(run, map.toSound(from));
  windowAt = performance.now(); windowShown = windowLost = 0; decodeMs = []; drawMs = []; intervals = []; drift = [];
  tell(null); shownAt = 0; imageAt = from; subtitle();
  controls(true);
  send({ type: "play", run, episode: episode!, track, from });
}

/** Piste [other], au même instant de l'image. */
function switchTrack(other: TrackId) {
  if (!presenter || !episode || halted) return;
  const at = map.toVideo(presenter.position);
  log(`piste ${labelOf(episode, other)} à ${clock(at)}`);
  write("track", preference(episode, other)); play(episode, at, other);
}

// Sous-titres : calés sur l'image montrée, quelle que soit la piste son
let subs = new Map<Lang, Cue[] | null>(), subsOf = 0;            // répliques reçues (null : illisibles) et leur titre
let imageAt = 0;                                                 // milieu de l'image montrée (90 kHz) : une réplique change sur l'image la plus proche
const upper = (l: string) => l.toUpperCase();
const langsOf = (ep: Playable) => LANGS.filter((l) => ep.subtitles[l]);
/** Langues encore proposées ; celle qui s'affiche : la dernière choisie, si l'épisode l'a. */
const offered = () => (episode ? langsOf(episode).filter((l) => subs.get(l) !== null) : []);
const chosenLang = () => offered().find((l) => l === read<Lang>("subtitles")) ?? null;

function loadSubtitles(ep: Playable) {
  if (subsOf !== ep.title) { subs = new Map(); subsOf = ep.title; send({ type: "subtitles", title: ep.title, files: ep.subtitles }); }
  $("panel").hidden = true; labelSubtitles();
}
function received(title: number, lang: Lang, cues: Cue[] | null) {
  if (title !== subsOf || !episode) return;
  const waited = chosenLang() === lang;
  subs.set(lang, cues);
  if (!cues && waited) caption(`Sous-titres ${upper(lang)} illisibles.`);
  labelSubtitles(); if (opened() === "subtitles") panel();
  subtitle();
}
function labelSubtitles() { const l = chosenLang(); $("subtitles").textContent = `ST : ${l ? upper(l) : "Aucun"}`; }
/** Réplique de l'image montrée ; toujours du texte, jamais du HTML. */
function subtitle() {
  const box = $("subtitle"), l = chosenLang(), text = l && !countdown ? textAt(subs.get(l) ?? [], imageAt / 90) : "";
  if (box.textContent !== text) box.textContent = text;
}
/** Taille et place : dans l'image, au-dessus de la barre quand elle est là. */
function placeSubtitle() {
  const image = $("video").getBoundingClientRect(), box = $("subtitle"), h = image.height;
  const bar = $("controls").classList.contains("off") ? innerHeight : $("bar").getBoundingClientRect().top;
  box.style.fontSize = `${h * SIZES[size()][1]}px`; box.style.width = `${image.width * (1 - 2 * MARGIN)}px`;
  box.style.bottom = `${innerHeight - Math.min(image.bottom - h * MARGIN, bar - 6)}px`;
}
const size = (): Size => { const s = read<Size>("subtitle-size"); return s && s in SIZES ? s : "medium"; };

// Panneau des choix, ouvert par « Piste » ou par « ST »
type Panel = "track" | "subtitles";
const opened = () => ($("panel").hidden ? null : $("panel").dataset.of as Panel);
type Item = [label: string, on: boolean, action: () => void];
function row(...items: Item[]) {
  const d = document.createElement("div");
  for (const [label, on, action] of items) { const b = document.createElement("button"); b.textContent = label; b.onclick = action; b.ariaPressed = String(on); if (on) b.className = "primary"; d.append(b); }
  $("panel").append(d);
}
function say(text: string) { const p = document.createElement("p"); p.textContent = text; $("panel").append(p); }
function unfold(of: Panel) { $("panel").replaceChildren(); $("panel").dataset.of = of; $("panel").hidden = false; }
/** Pistes de l'épisode ; celle du DVD y est toujours. */
function trackPanel() {
  const ep = episode!, all = tracksOf(ep), mute = ep.sounds.filter((s) => s.stream === null);
  unfold("track");
  row(...all.map((t): Item => [labelOf(ep, t), t === track, () => { $("panel").hidden = true; if (t === track) controls(true); else switchTrack(t); }]));
  if (mute.length) say(`Sur le DVD : ${mute.map((s) => s.label).join(", ")} (pas lisible ici).`);
  else if (all.length < 2) say(ep.kind === "title" ? "Pas d'autre piste pour ce titre." : "Pas d'autre piste pour cet épisode.");
}
/** Choix des sous-titres : langues trouvées, « Aucun », taille ; ceux du DVD sont dits, pas cachés. */
function panel() {
  const now = chosenLang(), langs = offered();
  const pick = (l: Lang | null) => () => {
    write("subtitles", l); log(`sous-titres ${l ? upper(l) : "aucun"}${l && !subs.has(l) ? " (fichier en cours de lecture)" : ""}`);
    $("panel").hidden = true; labelSubtitles(); subtitle(); controls(true);
  };
  unfold("subtitles");
  if (langs.length) {
    row(...langs.map((l): Item => [upper(l), l === now, pick(l)]), ["Aucun", now === null, pick(null)]);
    row(...(Object.keys(SIZES) as Size[]).map((s): Item => [SIZES[s][0], s === size(), () => { write("subtitle-size", s); placeSubtitle(); panel(); }]));
  } else say(episode?.kind === "title" ? "Aucun sous-titre pour ce titre." : "Aucun sous-titre pour cet épisode.");
  if (episode?.dvdSubtitles.length) say(`Sur le DVD : ${episode.dvdSubtitles.join(", ")} (pas encore lisible ici).`);
}

/** Ajoute les compteurs de la lecture en cours au total. */
function bank() {
  if (!presenter) return;
  total.shown += presenter.shown; total.lost += presenter.lost; total.rebuffers += presenter.rebuffers;
  presenter.shown = presenter.lost = presenter.rebuffers = 0;
}
function remember() {
  if (!presenter || !episode || !file) return;
  saved = presenter.position > 10 * 90_000 && presenter.state !== "ended" ? { file, episode, position: Math.round(map.toVideo(presenter.position)), track } : null;
  write("saved", saved);
}
function halt() { halted = true; sound.pause(); send({ type: "stop" }); presenter?.pause(); void awake(false); }

/** Bilan de l'épisode qu'on quitte. */
function finish() {
  if (!episode) return;
  remember(); bank();
  log(`BILAN ${logged(episode)} : ${total.shown} images affichées, ${total.lost} perdues (${percent(total.lost, total.shown + total.lost)}), ${total.rebuffers} mises en mémoire, filtre ${[...used].map((p) => LABELS[p]).join(" puis ")}${gaps(summary(drifts))}`);
  sound.pause(); presenter?.clear(); presenter = null; episode = null;
}
function closePlayer() {
  stopCountdown();
  finish();
  send({ type: "stop" });
  tell(null); run++;
  write("playing", null); void awake(false); journal.save();
  $("player").hidden = true;
  home();
}
/** Écarts image / son : médiane et p95 en valeur absolue. */
const gaps = (d: { median: number; p95: number; max: number }) => (d.max ? `, écart image/son méd ${d.median.toFixed(1)} p95 ${d.p95.toFixed(1)} max ${d.max.toFixed(0)} ms` : "");
const percent = (a: number, b: number) => `${b ? ((100 * a) / b).toFixed(2).replace(".", ",") : "0"} %`;

function screenRenderer() {
  const r = new Renderer($<HTMLCanvasElement>("video"));
  r.onRefused = (reason) => { log(`ERREUR filtre Anime 90s refusé : ${reason}`); choose("puriste", false); (episode ? caption : notice)("Anime 90s indisponible ici : image en Puriste."); };
  r.setProfile(profile);
  return r;
}
/** Filtre d'image, sans toucher au son ; [keep] : choix gardé pour la prochaine fois. */
function choose(p: Profile, keep: boolean) {
  profile = p; used.add(p);
  if (keep) write("profile", p);
  $("profile").textContent = `Filtre : ${LABELS[p]}`;
  log(`filtre ${LABELS[p]}`);
  if (renderer && renderer.profile !== p) renderer.setProfile(p);
}
let captionTimer: ReturnType<typeof setTimeout> | undefined;
/** Message bref, par-dessus la lecture. */
function caption(text: string) {
  $("caption").textContent = text; $("caption").hidden = false;
  clearTimeout(captionTimer); captionTimer = setTimeout(() => { $("caption").hidden = true; }, 5_000);
}

type Choice = [label: string, action: () => void];
let told = "";
/** Message au centre, avec ses boutons ; appelé à chaque image pendant une attente : ne refait que ce qui change. */
function tell(text: string | null, ...choices: Choice[]) {
  const key = JSON.stringify([text, choices.map((c) => c[0])]), box = $("message");
  if (key === told) return;
  told = key;
  box.hidden = text === null;
  box.querySelector("p")!.textContent = text ?? "";
  box.querySelector("div")!.replaceChildren(...choices.map(([label, action], i) => {
    const b = document.createElement("button");
    b.textContent = label; b.onclick = action; if (!i) b.className = "primary";
    return b;
  }));
}

let countdown: ReturnType<typeof setInterval> | undefined;
function stopCountdown() { clearInterval(countdown); countdown = undefined; }
/** Fin de l'épisode ou du titre : le suivant du disque avec la même piste, sinon retour à la liste (= Light). */
function ended() {
  wanted = false; halted = true; remember(); log(`fin : ${logged(episode!)}`); void awake(true);
  const next = episodes.find((e) => e.title === episode!.next), on = track;
  if (!next) { closePlayer(); return; }
  const at = performance.now() + COUNTDOWN * 1000;
  const go = () => { stopCountdown(); log(`enchaînement : ${logged(next)}`); finish(); play(next, 0, on); };
  const step = () => {
    const left = Math.ceil((at - performance.now()) / 1000);
    if (left <= 0) go(); else tell(`${labelEpisode(next)} dans ${left} s`, ["Lire maintenant", go], ["Annuler", () => { log("enchaînement annulé"); closePlayer(); }]);
  };
  controls(false); step(); countdown = setInterval(step, 250); subtitle();
}

function resize() { if (presenter) { renderer?.fit(innerWidth, innerHeight, aspect); placeSubtitle(); } }
addEventListener("resize", resize);

function jump(to: number) { if (presenter && !halted) { log(`saut vers ${clock(to)}`); begin(Math.min(Math.max(to, 0), Math.max(0, duration - 90_000))); } }
function pause() { if (presenter && !halted && wanted) { wanted = false; presenter.pause(); sound.pause(); remember(); journal.save(); controls(true); void awake(false); } }
function toggle() {
  if (!presenter || halted) return;
  sound.unlock();
  if (wanted) { pause(); return; }
  wanted = true; asked = performance.now(); presenter.buffer(); void awake(true); controls(true);
}

let hideAt = 0;
function controls(show: boolean) {
  $("controls").classList.toggle("off", !show);
  if (!show) $("panel").hidden = true;
  hideAt = show && $("panel").hidden ? performance.now() + 3_500 : Infinity;
  if (presenter) placeSubtitle();
  $("toggle").textContent = wanted ? "Pause" : "Lecture";
}

const fast = () => progress !== null && progress.activeMs > 0 && (progress.bytes * 8) / progress.activeMs / 1000 >= FAST;

let shownAt = 0;
function frame(now: number) {
  requestAnimationFrame(frame);
  if (lastFrame && !document.hidden) intervals.push(now - lastFrame);
  lastFrame = now;
  const p = presenter;
  if (!p) return;
  if (p.state === "buffering" && !halted) {
    const still = p.still();
    if (still) { renderer!.draw(still); imageAt = map.toVideo(still.pts) + still.duration / 2; subtitle(); }
    const enough = p.complete || (p.queued >= START_FRAMES && progress !== null && (progress.complete || progress.ahead >= (p.rebuffers ? REBUFFER_AHEAD : fast() ? FAST_AHEAD : START_AHEAD))) && sound.ahead(p.position) >= SOUND_AHEAD;
    if (enough && p.queued && !sound.running) {
      if (now - asked > 1_500) tell("iOS retient le son.", ["Lancer le son", () => { asked = performance.now(); sound.unlock(); }]);
    } else if (enough && p.queued) {
      p.start(); sound.play(); tell(null);
      if (asked) { log(`démarrage en ${Math.round(now - asked)} ms à ${clock(map.toVideo(p.position))}`); asked = 0; }
    } else tell(p.rebuffers ? "Mise en mémoire…" : "Chargement…");
  }
  // ce qui s'entendra quand l'image dessinée maintenant sera à l'écran, au rafraîchissement suivant
  const t = performance.now(), later = sound.playing ? (now + vsync - t) * 90 : 0;
  const f = p.tick(sound.position(t) + later, vsync * 45);
  if (f) {
    const before = performance.now();
    renderer!.draw(f);
    drawMs.push(performance.now() - before);
    imageAt = map.toVideo(f.pts) + f.duration / 2; subtitle();
    if (sound.playing) drift.push((f.pts - sound.raw(t) - later) / 90);
  }
  if (p.state !== "playing" && sound.playing) sound.pause();
  if (now - heardAt > 250) { heardAt = now; send({ type: "heard", run, sample: Math.round((p.position * 48) / 90) }); }
  if (p.state === "buffering" && !halted && !asked) { asked = now; log(`mise en mémoire à ${clock(map.toVideo(p.position))}, son ${Math.min(sound.ahead(p.position), 99).toFixed(1)} s d'avance`); }
  if (p.state === "ended" && wanted) ended();
  if (now - windowAt >= 10_000) report(now);
  if (wanted && now > hideAt && p.state === "playing" && !seeking) controls(false);
  if (now - shownAt >= 250) { shownAt = now; show(p); }
}

function show(p: Presenter<Frame>) {
  const at = map.toVideo(p.position);
  $("time").textContent = clock(at); $("length").textContent = clock(duration);
  if (!seeking && duration) $<HTMLInputElement>("seek").value = String((1000 * at) / duration);
  const lost = total.lost + p.lost, all = lost + total.shown + p.shown;
  $("stats").textContent =
    `images perdues ${lost} / ${all} (${percent(lost, all)})\nen attente     ${p.queued} images, ${(progress?.ahead ?? 0).toFixed(1)} s reçues\n` +
    `coupures       ${total.rebuffers + p.rebuffers}\n${line}`;
}

/** Bilan des 10 dernières secondes, à l'écran et au journal. */
function report(now: number) {
  const p = presenter!, d = summary(decodeMs), i = summary(intervals), g = summary(drawMs);
  if (i.median > 4) vsync = i.median;
  const bytes = (progress?.bytes ?? 0) - windowBytes, active = (progress?.activeMs ?? 0) - windowActive;
  const rate = active > 0 && bytes > 0 ? (bytes * 8) / active / 1000 : 0;
  const abs = drift.map(Math.abs), sync = summary(abs), signed = summary(drift).median;
  drifts.push(...abs);
  const long = intervals.filter((x) => x > 1.5 * i.median).length;
  line = `image / son    ${signed.toFixed(1)} ms (p95 ${sync.p95.toFixed(1)}, max ${sync.max.toFixed(0)}), réglage ${read<number>("trim") ?? 0}\n` +
    `décodage       ${d.median.toFixed(1)} ms (p95 ${d.p95.toFixed(1)}, max ${d.max.toFixed(0)})\n` +
    `filtre         ${LABELS[profile]}, dessin ${g.median.toFixed(1)} ms (p95 ${g.p95.toFixed(1)})\n` +
    `débit          ${rate.toFixed(0)} Mbit/s, ${progress?.retries ?? 0} nouveaux essais\n` +
    `écran          ${(1000 / (i.median || vsync)).toFixed(0)} Hz, ${long} retards, max ${i.max.toFixed(0)} ms\n` +
    `mémoire        ${((progress?.memory ?? 0) / 1e6).toFixed(0)} Mo`;
  if (p.state === "playing")
    log(`10 s à ${clock(map.toVideo(p.position))} : affichées ${p.shown - windowShown}, perdues ${p.lost - windowLost}, décodage méd ${d.median.toFixed(2)} p95 ${d.p95.toFixed(2)} max ${d.max.toFixed(1)} ms, ` +
      `filtre ${LABELS[profile]}, dessin méd ${g.median.toFixed(2)} p95 ${g.p95.toFixed(2)} max ${g.max.toFixed(1)} ms, ` +
      `débit ${rate.toFixed(1)} Mbit/s, avance ${(progress?.ahead ?? 0).toFixed(1)} s, écran méd ${i.median.toFixed(2)} max ${i.max.toFixed(0)} ms, retards ${long}, ` +
      `mémoire ${((progress?.memory ?? 0) / 1e6).toFixed(0)} Mo, essais ${progress?.retries ?? 0}, images illisibles ${progress?.decodeErrors ?? 0}, trames de son illisibles ${progress?.soundErrors ?? 0}` +
      `${gaps(sync)} signé ${signed.toFixed(1)}, son ${Math.min(sound.ahead(p.position), 99).toFixed(1)} s d'avance`);
  if (reports++ % 6 === 0) log(`horloge du son : ${sound.describe()}`);
  windowAt = now; windowBytes = progress?.bytes ?? 0; windowActive = progress?.activeMs ?? 0;
  windowShown = p.shown; windowLost = p.lost; decodeMs = []; drawMs = []; intervals = []; drift = [];
  if (p.state === "playing") remember();
}

// ---------------------------------------------------------------- Boutons et cycle de vie

$("signin").onclick = signIn;
$("filter").oninput = showFiles;
$("all-titles").onclick = () => showTitles(true);
$("back").onclick = () => { file = null; notice(null); home(); if (!files.length) send({ type: "list" }); };
$("resume-button").onclick = () => { if (saved) { sound.unlock(); autoplay = saved; open(saved.file); } };
$("share").onclick = () => void journal.share();
$("wipe").onclick = () => { if (confirm("Effacer le journal ?")) journal.clear(); };
$("forget").onclick = () => { write("client", null); write("token", null); token = null; file = null; home(); };
$("quit").onclick = closePlayer;
$("track").onclick = () => { if (opened() !== "track" && episode && !halted) trackPanel(); else $("panel").hidden = true; controls(true); };
$("subtitles").onclick = () => { if (opened() !== "subtitles") panel(); else $("panel").hidden = true; controls(true); };
$("toggle").onclick = toggle;
$("minus").onclick = () => jump(map.toVideo(presenter?.position ?? 0) - 900_000);
$("plus").onclick = () => jump(map.toVideo(presenter?.position ?? 0) + 900_000);
$("toggle-stats").onclick = () => { $("stats").hidden = !$("stats").hidden; controls(true); };
function trim(by: number) {
  const ms = Math.min(400, Math.max(-400, (read<number>("trim") ?? 0) + by));
  write("trim", ms); sound.setTrim(ms); log(`réglage du son : ${ms} ms`); $("trim").textContent = `${ms} ms`; controls(true);
}
$("profile").onclick = () => { choose(profile === "puriste" ? "anime90s" : "puriste", true); controls(true); };
$("profile").textContent = `Filtre : ${LABELS[profile]}`;
$("sooner").onclick = () => trim(-10);
$("later").onclick = () => trim(10);
$("trim").textContent = `${read<number>("trim") ?? 0} ms`;
$("seek").oninput = () => { seeking = true; hideAt = Infinity; };
$("seek").onchange = () => { seeking = false; jump((Number($<HTMLInputElement>("seek").value) / 1000) * duration); };
$("player").onclick = (e) => { if (!(e.target as HTMLElement).closest("button, input, #bar, #panel")) controls($("controls").classList.contains("off")); };
document.addEventListener("visibilitychange", () => {
  log(document.hidden ? "page en arrière-plan" : "page au premier plan");
  if (document.hidden) { if (countdown) { stopCountdown(); closePlayer(); } pause(); sound.sleep(); journal.save(); }
  lastFrame = 0;
});
addEventListener("pagehide", () => { remember(); write("playing", null); journal.save(); });
$("video").addEventListener("webglcontextlost", () => { log("ERREUR contexte WebGL perdu"); renderer = null; failed("content", "Safari a retiré la mémoire de l'image : ferme la page puis rouvre-la."); });
addEventListener("error", (e) => log(`ERREUR page : ${e.message}`));
addEventListener("unhandledrejection", (e) => log(`ERREUR page : ${String((e.reason as Error)?.message ?? e.reason)}`));

log(`--- page ouverte, version ${VERSION}, ${standalone ? "installée" : "dans Safari"}, écran ${screen.width}x${screen.height} @${devicePixelRatio}, ${navigator.userAgent}`);
const crashed = read<{ episode: string | number; since: number }>("playing");
if (crashed) { log(`RECHARGE pendant la lecture (${crashed.episode}), ${Math.round((Date.now() - crashed.since) / 60_000)} min après son lancement`); write("playing", null); notice("La page a été rechargée pendant la lecture : c'est noté dans le journal."); }
const back = parseReturn(location.hash, read<string>("state"), Date.now());
if (back !== null) {
  write("state", null); history.replaceState(null, "", location.pathname);
  if (typeof back === "string") { notice(back); log(`Google : ${back}`); }
  else { token = back; write("token", back); log(`Google : connecté pour ${Math.round((back.expiresAt - Date.now()) / 60_000)} min`); }
}
if (connected()) { send({ type: "token", token: token!.value }); send({ type: "list" }); }
home();
requestAnimationFrame(frame);
