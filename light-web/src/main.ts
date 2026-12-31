/** FEAT-070 à FEAT-073 — la page : connexion Google, volumes et épisodes, image calée sur la piste choisie, sous-titres, enchaînement, filtre d'image, mesures. */
import { authorizeUrl, parseReturn, clientIdIn, type Token } from "./core/auth.ts";
import { pretty } from "./core/disc.ts";
import { EVERYTHING, HomeShelf, known, nextSort, offlineFilter, SORTS, STATUSES, toggle as toggled, TYPES, VIEWS, type HomeCase, type HomeFacts, type HomeFilter, type Sort, type View } from "./core/home.ts";
import { arrange, boxImage, coverIn, entries, keyOf as seriesKey, KINDS, OTHER, type Entry, type ImageKind, type Series } from "./core/library.ts";
import { chapterName, following, indexAt, previous, skipAt, SLEEP, Sleep, speedLabel, SPEEDS, Taps } from "./core/comfort.ts";
import { US_NAME } from "./core/us.ts";
import { keyOf, keysOf, Progress as Advance, seenAt, sum, type Summary } from "./core/progress.ts";
import { SpuTrack, type SpuImage } from "./core/spu.ts";
import { forgetImages } from "./images.ts";
import { ArrangeView } from "./arrangeview.ts";
import { FolderView } from "./folderview.ts";
import { SyncView } from "./syncview.ts";
import { OfflineView } from "./offlineview.ts";
import { MenuView } from "./menuview.ts";
import { localOf } from "./core/sync.ts";
import { Choices, type Kept } from "./core/choices.ts";
import { CdPlayer } from "./cdplayer.ts";
import { CdView } from "./cdview.ts";
import { Drive, type IsoFile } from "./core/drive.ts";
import { Governor } from "./core/fields.ts";
import { firstRung, firstLevel, LABELS, LEVELS, lower, PROFILES, rungName, SIDE_COLUMNS, splitAt, type Level, type Profile, type Rung } from "./core/image.ts";
import { Presenter, summary } from "./core/presenter.ts";
import { LANGS, textAt, type Cue, type Lang } from "./core/subtitles.ts";
import { TimeMap } from "./core/timemap.ts";
import * as journal from "./journal.ts";
import { Pull } from "./pull.ts";
import { Renderer } from "./render.ts";
import { Sound } from "./sound.ts";
import { chooseSubtitles, subPreference, type SubId, choose as pick, isFlac, labelOf, preference, tracksOf, type TrackId } from "./core/tracks.ts";
import type { Frame, FromWorker, Playable, Progress, Roots, ToWorker } from "./protocol.ts";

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
interface Saved { file: IsoFile; episode: Playable; position: number; track?: string; duration?: number }
/** Attente avant l'épisode suivant (s), comme Light. */
const COUNTDOWN = 5;

/** Taille des sous-titres : hauteur d'une ligne, en part de la hauteur de l'image (= `SubtitleSize`) ; marge du bas et des côtés. */
const SIZES = { small: ["Petite", 0.045], medium: ["Moyenne", 0.058], large: ["Grande", 0.075] } as const, MARGIN = 0.06;
type Size = keyof typeof SIZES;

// ---------------------------------------------------------------- Accueil et connexion

const standalone = matchMedia("(display-mode: standalone)").matches || (navigator as { standalone?: boolean }).standalone === true;
let token = read<Token>("token");
/** Dernière liste de Drive, montrée tout de suite à l'ouverture. */
interface Library { files: IsoFile[]; images: IsoFile[]; folders: [string, string][] }
let library = read<Library>("library") ?? { files: [], images: [], folders: [] };
/** Dossiers choisis (FEAT-084) ; sans eux, la liste gardée d'avant venait de tout le Drive : oubliée. */
const roots = () => read<Roots>("roots");
if (!roots()) library = { files: [], images: [], folders: [] };
/** Lectures de Drive demandées et pas encore finies. */
let listing = 0;
const list = () => { const r = roots(); if (r) { listing++; send({ type: "list", roots: r }); } };
const same = (a: Library, b: Library) => JSON.stringify([a.files, a.images, a.folders]) === JSON.stringify([b.files, b.images, b.folders]);
let shelves: Series[] = [];
/** Ce que montre l'accueil : tout, une série, ou les disques d'un coffret. */
let place: { series?: string; box?: string } = {}, scrolled = 0, sought = "";
/** FEAT-110 : vue et tri gardés sur l'appareil ; filtre jusqu'à la fermeture de la page. */
let view: View = known<View>(VIEWS, read("view"), "grid"), sort: Sort = known<Sort>(SORTS, read("sort"), "name"), filter = EVERYTHING;
let file: IsoFile | null = null;
let episodes: Playable[] = [];     // du disque ouvert
let saved = read<Saved>("saved");
let unkept = false;
/** Où j'en suis, par disque et par épisode. */
const advance = new Advance({ read, write: (key, v) => { try { write(key, v); } catch { if (!unkept) { unkept = true; log("ERREUR avancement non gardé : mémoire de la page pleine"); (episode ? caption : notice)("L'avancement n'est plus gardé : la mémoire de la page est pleine."); } } } });
let discId = "", allTitles = false, discNow = { name: "", id: "", label: "" };
/** Épisodes gardés sur l'appareil (FEAT-086). */
const offline = new OfflineView({
  element, send: (m) => send(m), log, notice, label: (e) => (e.kind === "title" ? labelEpisode(e) : `${labelEpisode(e)}${e.kind === "us" ? ` (${US_NAME})` : ""}`), connected: () => connected(),
  changed: () => { if (offline.active) notice(null); if (busy()) return; if (file && episodes.length) showTitles(allTitles); else if (!file) showFiles(); home(); vigil(); },
  retry: () => { offline.lost = false; notice("Lecture des dossiers…"); showFiles(); home(); list(); },
});
/** Disques à montrer : ceux de Drive, plus ceux qui ne sont plus qu'ici ; sans Drive, ceux d'ici seulement. */
const stock = () => { const here = offline.files(); return offline.away ? here : [...library.files, ...here.filter((f) => !library.files.some((x) => x.id === f.id))]; };
/** Lecteur ou menu du DVD à l'écran. */
const busy = () => !$("player").hidden || dvdMenu.opened;
/** Téléchargement en cours : écran allumé, sinon l'appareil endort la page. */
function vigil() { if (!busy()) void awake(offline.active && !document.hidden); }
/** Pas de téléchargement pendant une lecture, ni page cachée : il attend. */
function hold() { send({ type: "hold", on: busy() || document.hidden }); }
/** « Épisode 5 », nom du film, « Titre 3 » ; un point de reprise d'avant FEAT-074 n'a que le n° d'épisode. */
const labelEpisode = (e: Playable) => (e.kind === "title" ? e.name || `Titre ${e.title}` : `Épisode ${e.number}`);
const logged = (e: Playable) => (e.kind === "title" ? `titre ${e.title}` : `épisode ${e.number}`);
function resumeText({ episode: e, file: f }: Saved) {
  if (e.kind === "us") return `Reprendre l'épisode ${e.number} de la ${US_NAME} à`;
  if (e.kind === "gt") return `Reprendre l'épisode ${e.number} de Dragon Ball GT à`;
  if (e.detail) return `Reprendre ${pretty(f.name)}, ${e.name[0]!.toLowerCase()}${e.name.slice(1)}, à`;             // « Épisode 2 » ne dit pas de quelle série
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
  location.assign(authorizeUrl(id, new URL(".", location.href).href.split(/[?#]/)[0]!, state, sharing.wanted));
}

/** « Reprendre » ; son ISO n'est plus sur Drive : rien à reprendre, mais tout reste gardé. */
function offer() {
  $("resume").hidden = (!connected() && !offline.away) || !saved || folders.opened || (offline.away ? !offline.held(saved.file, saved.episode) : library.files.length > 0 && !stock().some((f) => f.id === saved!.file.id));
  if (saved) $("resume-button").textContent = `${resumeText(saved)} ${clock(saved.position)}`;
}
function home() {
  $("home").hidden = false;
  $("connect").hidden = connected();
  $("install").hidden = standalone;
  $("forget").hidden = !read<string>("client");
  $<HTMLInputElement>("client").value ||= read<string>("client") ?? "";                // jamais par-dessus une saisie
  offer();
  const busy = (!connected() && !offline.away) || ranger.opened || folders.opened;
  offline.show(); if ((!connected() && !offline.away) || ranger.opened || folders.opened || cds.opened) $("offline").hidden = true;
  $("isos").hidden = busy || file !== null || cds.opened;
  $("disc").hidden = busy || file === null || cds.opened;
  $("album").hidden = busy || !cds.opened;
  $("arrange").hidden = !ranger.opened || folders.opened;
  $("folders").hidden = !connected() || !folders.opened;
  $("sharing").hidden = $("isos").hidden || !roots() || !connected(); sharing.show();
  $("choose-folders").hidden = !connected() || folders.opened;
}

/** Images reçues, ou demandées (null) ; [SMALL] : côté d'une vignette, [LARGE] : en plein écran (pixels). */
const SMALL = 480, LARGE = 2400, pictures = new Map<string, string | null>(), waiting = new Map<string, HTMLImageElement[]>();
const near = new IntersectionObserver((all) => { for (const e of all) if (e.isIntersecting) { near.unobserve(e.target); (e.target as HTMLElement).dispatchEvent(new Event("near")); } }, { rootMargin: "300px" });
function picture(f: IsoFile, side: number): HTMLImageElement {
  const img = document.createElement("img"), key = `${f.id} ${side}`; img.alt = "";
  const put = () => {
    const url = pictures.get(key);
    if (url) { img.src = url; return; }
    waiting.set(key, [...(waiting.get(key) ?? []), img]);
    if (url === undefined) { pictures.set(key, null); send({ type: "image", file: f, side }); }
  };
  if (pictures.get(key)) put(); else { img.addEventListener("near", put, { once: true }); near.observe(img); }
  return img;
}
function pictured(id: string, side: number, blob: Blob | null) {
  const key = `${id} ${side}`;
  if (!blob) { pictures.delete(key); waiting.delete(key); return; }                 // illisible : la case garde son nom, un autre affichage réessaiera
  const url = URL.createObjectURL(blob); pictures.set(key, url);
  for (const img of waiting.get(key) ?? []) img.src = url;
  waiting.delete(key);
}

function element(tag: string, name: string, text = "", ...inside: Node[]) { const e = document.createElement(tag); e.className = name; if (text) e.textContent = text; e.append(...inside); return e; }
const progressOf = ({ seen, total }: Summary) => (seen ? (seen === total ? "✓" : `${seen}/${total}`) : "");
/** Jaquette d'une case ; [name] : écrit tant que l'image manque ; [pile] : dessinée en pile de disques. */
function face(s: Series, { discs }: Entry, name: string, pile: boolean) {
  const d = discs[0]!, image = pile ? discs.map((x) => x.cover).find(Boolean) ?? coverIn(s, d) : coverIn(s, d), out = element("span", pile ? "cover pile" : "cover", "", element("span", "name", name));
  if (image) {
    const img = picture(image, SMALL); out.append(img);
    if (pile) img.addEventListener("load", () => out.classList.toggle("square", Math.abs(img.naturalWidth / img.naturalHeight - 1) < 0.1));       // boîte carrée : la pile suit l'image
  }
  return out;
}
/** Avancement d'une case, et ce que dit le lecteur d'écran, pareil dans toutes les vues. */
function stateOf(s: Series, { box, discs }: Entry) {
  const d = discs[0]!, pile = box !== null, state = sum(discs.map((x) => advance.of(x.file.id))), done = progressOf(state), last = !pile && state.resume ? advance.known(d.file.id)?.last : undefined, detail = pile ? `${discs.length} disques` : d.detail;
  return { done, detail, here: discs.some((x) => offline.has(x.file.id)), bar: last ? advanced(last.ms / last.of) : null,
    said: `${pile ? "Coffret " : ""}${s.name}, ${box?.name ?? d.label}, ${detail}${done ? `, ${state.seen === state.total ? "tout vu" : `${state.seen} vus sur ${state.total}`}` : ""}` };
}
function advanced(part: number) { const bar = element("i", "advance"); bar.style.width = `${Math.min(100, 100 * part)}%`; return bar; }
const enter = ({ box, discs }: Entry) => { if (box) go({ ...place, box: box.key }); else open(discs[0]!.file); };
function pressable(name: string, said: string, act: () => void, ...inside: Node[]) { const b = element("button", name, "", ...inside); b.setAttribute("aria-label", said); b.onclick = act; return b; }
/** Case d'un disque ou d'un coffret ; [badge] : n° du disque dans son coffret ; [home] : case de la grille (FEAT-110), qui a ses propres textes et compte ses disques. */
function card(s: Series, e: Entry, badge: boolean, home?: HomeCase) {
  const d = e.discs[0]!, pile = e.box !== null, st = stateOf(s, e), name = e.box?.name ?? d.label, label = home?.title ?? name, cover = face(s, e, name, pile), number = home ? (pile ? e.discs.length : null) : badge ? d.box?.number : null;
  if (number) cover.append(element("b", "badge", String(number)));
  if (st.done) cover.append(element("b", "done", st.done));
  if (st.here) cover.append(element("b", "here", "Hors ligne"));
  if (st.bar) cover.append(st.bar);
  return pressable("card", st.said, () => enter(e), cover, element("span", "label", label), element("span", "detail", home?.subtitle ?? st.detail));
}
/** FEAT-110 S3 — ligne : petite jaquette, nom, ce qui le précise, état. */
const lineCase = (said: string, act: () => void, cover: Node, title: string, detail: string, state = "", bar: Node | null = null) =>
  pressable("line", said, act, cover, element("span", "text", "", element("span", "label", title), element("span", "detail", detail), ...(bar ? [bar] : [])), ...(state ? [element("span", "state", state)] : []));
function lineOf(c: HomeCase) {
  const more = c.count > 1 ? ` · ${c.count} disques` : "";
  if (c.kind === "cd") return lineCase(cds.said(c.entry), () => cds.open(c.entry), cds.face(c.entry, false), c.title, c.subtitle + more, c.going ? "En cours" : "");
  const st = stateOf(c.series, c.entry);
  return lineCase(st.said, () => enter(c.entry), face(c.series, c.entry, "", false), c.title, `${c.subtitle}${more}${st.here ? " · Hors ligne" : ""}`, st.done === "✓" ? "Vu" : st.done || (c.going && !st.bar ? "En cours" : ""), st.bar);
}
const cardOf = (c: HomeCase) => (c.kind === "cd" ? cds.card(c.entry, c) : card(c.series, c.entry, false, c));

const atRoot = () => !place.series && !place.box;
/** Une série, un coffret, ou l'accueil : on y revient avec la recherche et à la hauteur où on l'a quitté. */
function go(to: typeof place) {
  const field = $<HTMLInputElement>("filter");
  if (atRoot()) { scrolled = scrollY; sought = field.value; }
  place = to; field.value = atRoot() ? sought : ""; showFiles();
  scrollTo(0, atRoot() ? scrolled : 0);
}
const homeFacts = (played: Record<string, number>): HomeFacts => ({
  seen: (d) => { const s = advance.of(d.file.id); return s.total > 0 && s.seen >= s.total; }, touched: (d) => !advance.matches(d.file.id, "unseen"), kept: (d) => offline.has(d.file.id),
  playedAt: (d) => played[d.file.id] ?? 0, openedId: (d) => advance.known(d.file.id)?.id ?? null, cdStarted: (d) => cds.started(d), cdPlayedAt: (d) => cds.playedAt(d),
});
/** Vue ou tri choisi ; la mémoire de la page peut être pleine (S12) : il vaut alors jusqu'à la fermeture. */
function keepChoice(key: "view" | "sort", v: string) { try { write(key, v); } catch { log(`ERREUR ${key} non gardé : mémoire de la page pleine`); } }
const chip = (text: string, on: boolean | null, act: () => void) => { const b = element("button", on ? "on" : "", text); if (on !== null) b.ariaPressed = String(on); b.onclick = act; return b; };
const several = (n: number, one: string) => `${n} ${one}${n > 1 ? "s" : ""}`;
/** S5, S6 — types, états et tri : une ligne qui défile, laissée où elle est quand on la refait. */
function showChips(all: HomeShelf, now: HomeFilter, q: string) {
  const bar = $("filters"), at = bar.scrollLeft, some = <K extends string>(names: Record<K, string>) => Object.entries(names) as [K, string][];
  const put = (label: string, on: boolean, wanted: HomeFilter) => chip(`${label} (${all.count(wanted, q)})`, on, () => { filter = wanted; showFiles(); });
  bar.replaceChildren(...some(TYPES).filter(([k]) => k === "all" || !offline.away).map(([k, label]) => (offline.away ? put(label, now.status === null, EVERYTHING) : put(label, now.kind === k, { ...now, kind: k }))),
    ...some(STATUSES).filter(([k]) => k !== "kept" || (!offline.away && offline.files().length > 0)).map(([k, label]) => { const b = put(label, now.status === k, { ...now, status: k }); b.onclick = () => { filter = toggled(now, k); showFiles(); }; return b; }),
    chip(`Tri : ${SORTS[sort]}`, null, () => { sort = nextSort(sort); keepChoice("sort", sort); showFiles(); }));
  bar.scrollLeft = at;
}
/** L'accueil : rangées par série, grille ou liste de toutes les cases, ou ce que trouve la recherche ; une série ou un coffret, en grille. */
function showFiles() {
  const list = $("iso-list"), field = $<HTMLInputElement>("filter"), q = field.value.trim(), played = read<Record<string, number>>("played") ?? {}, files = stock(), grid = (name: string, ...cards: Node[]) => element("div", name, "", ...cards);
  shelves = arrange(files, library.images, new Map(library.folders), (f) => played[f.id] ?? 0, kept());
  if (view !== "rows" && place.series) place = place.box ? { box: place.box } : {};                      // après un rangement : la grille et la liste n'ont pas de page de série
  near.disconnect(); list.replaceChildren();
  const series = shelves.find((s) => s.key === place.series), boxed = place.box ? shelves.flatMap((s) => entries(s).filter((e) => e.box?.key === place.box).map((e) => ({ s, e })))[0] : undefined;
  if ((place.series && !series) || (place.box && !boxed)) { place = {}; return showFiles(); }              // disparus de Drive
  const rows = view === "rows" && !q, albums = offline.away ? [] : cds.entries(), some = files.length > 0 || albums.length > 0;
  $("views").hidden = boxed !== undefined || !some;
  $("views").replaceChildren(...(Object.keys(VIEWS) as View[]).map((v) => chip(VIEWS[v], v === view, () => { place = {}; view = v; keepChoice("view", v); showFiles(); })));
  $("chips").replaceChildren(); $("chips").hidden = !rows || shelves.length < 2 || boxed !== undefined;
  for (const s of [null, ...shelves]) $("chips").append(chip(s?.name ?? "Toutes", (s?.key ?? undefined) === place.series, () => go(s ? { series: s.key } : {})));
  $("filters").hidden = boxed !== undefined || rows || !some;
  if (boxed) {
    const b = element("button", "up", series ? `‹ ${series.name}` : "‹ Accueil"); b.onclick = () => go(series ? { series: series.key } : {});
    const { s, e } = boxed, title = e.box!.name === s.name ? s.name : `${s.name} · ${e.box!.name}`;
    const apart = element("button", "", "Séparer les disques"); apart.onclick = () => ranger.box("box_disc|", title, e.discs.map((d) => d.file.id));
    list.append(b, element("h2", "", title), grid("grid", ...e.discs.map((d) => card(s, { box: null, discs: [d] }, true))), apart);
  } else if (!rows) {
    const all = new HomeShelf(shelves, albums, homeFacts(played)), now = offline.away ? offlineFilter(filter) : filter.status === "kept" && !offline.files().length ? { ...filter, status: null } : filter, found = all.show(now, sort, q);
    showChips(all, now, q);
    const part = (title: string, l: HomeCase[]) => (l.length ? [element("div", "head", "", element("h2", "", title), element("span", "count", `${several(l.length, "case")}, ${several(l.reduce((n, c) => n + c.count, 0), "disque")}`)), view === "list" ? grid("lines", ...l.map(lineOf)) : grid("grid tiles", ...l.map(cardOf))] : []);
    list.append(...part("DVD", found.dvds), ...part("CD audio", found.cds));
    if (found.episodes.length) list.append(element("div", "head", "", element("h2", "", "Épisodes et films"), element("span", "count", several(found.episodes.length, "résultat"))),
      grid("lines episodes", ...found.episodes.map((x) => lineCase(`${x.title}, ${x.place}`, () => open(x.disc.file), face(x.series, { box: null, discs: [x.disc] }, "", false), x.title, x.place))));
    if (!list.firstChild && (q || now.kind !== "all" || now.status)) list.append(element("p", "", "Rien ne correspond à cette recherche ou à ce filtre."), chip("Tout afficher", null, () => { filter = EVERYTHING; field.value = ""; showFiles(); scrollTo(0, 0); }));
  } else {
    for (const s of series ? [series] : shelves) {
      const alone = series !== undefined || shelves.length === 1, h = element("div", "head", "", element("h2", "", s.name)), n = several(s.discs.length, "disque");
      if (alone) h.append(element("span", "count", n)); else { const b = element("button", "count", `${n} ›`); b.setAttribute("aria-label", `${s.name} : voir les ${n}`); b.onclick = () => go({ series: s.key }); h.append(b); }
      list.append(h, grid(alone ? "grid" : "row", ...entries(s).map((e) => card(s, e, false))));
      if (alone && s.name !== OTHER) { const b = element("button", "", "Renommer ou ranger"); b.onclick = () => ranger.series(s); list.append(b); }
    }
    if (!series && !offline.away) list.append(...cds.row());
  }
}
/** Chercher se fait dans toute la bibliothèque : on quitte la série ou le coffret ouvert. */
function seek() { if ($<HTMLInputElement>("filter").value.trim()) place = {}; showFiles(); }
const enlarge = (f: IsoFile) => { $("viewer").replaceChildren(picture(f, LARGE)); $("viewer").classList.remove("zoom"); $("viewer").hidden = $("viewer-close").hidden = false; };
// Rangement à la main : gardé sur l'appareil, rien n'est modifié sur Drive
const kept = () => read<Kept>("order") ?? {};
const ranger = new ArrangeView({
  element, choices: (k = kept()) => new Choices(k, seriesKey), save: (c, what) => { write("order", c.kept); log(`rangement : ${what}`); }, preview: (k) => arrange(stock(), library.images, new Map(library.folders), () => 0, k),
  shown: (open, to) => { if (!open && to !== undefined) place = to === null ? {} : { series: to }; if (!open) { cds.leave(); file = null; showFiles(); } home(); },
});
// CD audio : lus par la page elle-même, le fil de lecture peut dormir écran éteint
const cdDrive = new Drive(() => token?.value ?? "", { fetch: (...a) => fetch(...a), now: () => performance.now(), log, sleep: (ms) => new Promise((r) => setTimeout(r, ms)) });
/** Avancement partagé avec les autres appareils, Light et Plus (FEAT-085). */
const sharing = new SyncView({
  element, read, write, log, folder: () => (connected() && !offline.away ? roots()?.dvd.id ?? null : null), granted: () => (connected() ? token!.write ?? null : null), signIn, playing: () => busy(),
  local: () => advance.all(),
  apply: (doc) => {
    if (!advance.replace(localOf(doc))) return;
    const id = saved && advance.known(saved.file.id)?.id, at = id ? advance.point(id, keyOf(saved!.episode)) : null;
    if (id) { saved = at ? { ...saved!, position: at.ms * 90, track: at.track || saved!.track } : null; write("saved", saved); offer(); }
    if (file) { if (episodes.length) showTitles(allTitles); } else showFiles();
  },
}, cdDrive);
const cds = new CdView(new CdPlayer((f, signal) => cdDrive.source(f, signal), () => token?.expiresAt ?? 0, log), {
  kept, arrange: (all, e) => { if (e.discs) ranger.box("box_cd|", e.title, e.discs.map((d) => d.cd.id)); else ranger.cd(all, e.cd); },
  element, picture, enlarge, read, write, log, connected, signIn, shown: (open) => { if (open && !place.series && !place.box) scrolled = scrollY; if (!open) showFiles(); home(); if (!open) requestAnimationFrame(() => scrollTo(0, scrolled)); },
});
/** Jaquette, dos de la boîte et image du disque ouvert ; un toucher les montre en grand. */
function showImages(id: string, label: string) {
  const f = file!, d = shelves.flatMap((s) => s.discs).find((x) => x.file.id === f.id), all: [string, IsoFile | null][] = [["Jaquette", d?.cover ?? null], ...(Object.keys(KINDS) as ImageKind[]).map((k): [string, IsoFile | null] => [KINDS[k][0], boxImage(library.images, f, label, id, k)])];
  $("disc-images").replaceChildren(...all.flatMap(([name, i]) => { if (!i) return []; const b = element("button", "", "", picture(i, SMALL)); b.setAttribute("aria-label", `${name} en grand`); b.onclick = () => enlarge(i); return [b]; }));
}
/** Épisodes ou titres du disque ouvert ; [all] : les courts et les jumeaux aussi. */
function showTitles(all: boolean) {
  allTitles = all;
  $("episodes").replaceChildren();
  for (const ep of episodes) if (all || !ep.minor) {
    const name = ep.kind === "gt" ? ep.name : ep.detail, parts = [labelEpisode(ep) + (name ? ` — ${name}` : "")];
    if (ep.kind === "title") parts.push(ep.ms < 60_000 ? `${Math.round(ep.ms / 1000)} s` : `${Math.round(ep.ms / 60_000)} min`);
    const tracks = tracksOf(ep).map((t) => labelOf(ep, t)), langs = [...langsOf(ep).map(upper), ...ep.dvdSubtitles.map((s) => s.label)];
    parts.push(...(tracks.length ? tracks : ["aucun son lisible ici"]), ...(langs.length ? [`ST ${langs.join(", ")}`] : []));
    const key = keyOf(ep), at = advance.point(discId, key), seen = advance.seen(discId, key);
    if (at) parts.push(`Reprise ${clock(at.ms * 90)}`); else if (seen) parts.push("Vu");
    const here = offline.row(file!, ep, discNow); if (here.state) parts.push(here.state);
    const go = element("button", "go", parts.join(" · ")), more = element("button", "more", "⋯"), menu = element("div", "menu"), li = element("li", seen ? "seen" : "", "", go, more, menu); menu.hidden = true;
    go.onclick = () => play(ep, at ? at.ms * 90 : 0, at?.track);
    more.setAttribute("aria-label", `Autres actions : ${labelEpisode(ep)}`); more.onclick = () => { const was = menu.hidden; for (const m of document.querySelectorAll<HTMLElement>("#episodes .menu")) m.hidden = true; menu.hidden = !was; };
    const act = (text: string, action: () => void) => { const b = element("button", "", text); b.onclick = action; menu.append(b); }, change = (action: () => void) => () => { action(); showTitles(allTitles); };
    act("Lire depuis le début", () => play(ep, 0));
    act(seen ? "Marquer comme non vu" : "Marquer comme vu", change(() => { advance.mark(discId, key, !seen); sharing.soon(); }));
    if (at) act("Effacer la reprise", change(() => { advance.clear(file!.id, key); if (saved?.file.id === file!.id && saved.episode.title === ep.title) { saved = null; write("saved", null); } sharing.soon(); }));
    for (const [text, go] of here.acts) act(text, () => { menu.hidden = true; go(); });
    $("episodes").append(li);
  }
  $("all-titles").hidden = all || !episodes.some((ep) => ep.minor);
}
function open(f: IsoFile) {
  sound.unlock();
  if (!file && !place.series && !place.box) scrolled = scrollY;
  file = f;
  scrollTo(0, 0); $("disc-images").replaceChildren(); $("disc-name").textContent = "Lecture du disque…"; $("open-menu").hidden = true; $("episodes").replaceChildren(); $("all-titles").hidden = true;
  hasMenu = false; notice(null); home();
  send({ type: "open", file: f, kept: offline.away || (offline.has(f.id) && !library.files.some((x) => x.id === f.id)) });
}

// ---------------------------------------------------------------- Menu du DVD (FEAT-088)

let hasMenu = false, fromMenu = false;
const dvdMenu = new MenuView({
  $, send: (m, transfer) => send(m, transfer), log, side: () => (smpte ? SIDE_COLUMNS : 0),
  read, write,
  // la musique d'un menu ne manque jamais : là où il n'y en a pas, silence, et l'heure continue
  tune: () => { const pace = sound.speed; sound.speed = 1; sound.reset(run, 0); sound.speed = pace; sound.finish(); sound.play(); },
  zero: () => { const now = performance.now(); return sound.running && sound.playing ? performance.timeOrigin + now - sound.position(now) / 90 : null; },
  play: (block) => (block ? sound.push(block) : sound.drop()),
  left: () => { log("menu quitté"); leaveMenu(); showTitles(allTitles); home(); hold(); vigil(); sharing.now(); },
});
function leaveMenu() { dvdMenu.close(); sound.pause(); write("playing", null); journal.save(); }
/** Les menus se lisent sur Drive : sans réseau, pas de bouton. */
function offerMenu() { $("open-menu").hidden = !hasMenu || !navigator.onLine; }
function openMenu() {
  if (!file || !hasMenu) return;
  if (!connected()) { token = null; notice("Ton accès Google a expiré."); home(); return; }
  cds.stop(); sound.unlock(); notice(null);
  log(`MENU de ${discNow.label}`); write("playing", { episode: "menu du DVD", since: Date.now() });
  $("home").hidden = true; dvdMenu.open(++run); hold(); void awake(true);
}
/** Titre choisi dans le menu : le lecteur habituel, à la reprise ou au chapitre voulu. */
function menuTitle(title: number, from: number | null) {
  const ep = episodes.find((e) => e.title === title); if (!ep) return;
  const at = advance.point(discId, keyOf(ep));
  leaveMenu(); $("home").hidden = false; fromMenu = true;
  play(ep, from ?? (at ? at.ms * 90 : 0), at?.track);
  if ($("player").hidden) { fromMenu = false; home(); hold(); vigil(); }
}

const folders = new FolderView({
  element, roots, log, shown: () => home(),
  expired: () => { token = null; write("token", null); notice("Ton accès Google a expiré. Reconnecte-toi."); home(); },
  save: (r) => {
    log(`dossiers choisis : DVD${r.cd ? " et CD" : ""}`); write("roots", r); write("library", null); library = { files: [], images: [], folders: [] }; if (!r.cd) cds.clear();
    file = null; place = {}; showFiles(); home(); notice("Lecture des dossiers…"); scrollTo(0, 0); list();
  },
}, cdDrive);
$("choose-folders").onclick = () => { notice(null); folders.open(); };

// ---------------------------------------------------------------- Fil de lecture

const worker = new Worker(`worker.js?v=${VERSION}`);
const send = (m: ToWorker, transfer: Transferable[] = []) => worker.postMessage(m, transfer);
const recycle = (f: Frame) => send({ type: "recycle", buffer: f.buffer }, [f.buffer]);
let autoplay: Saved | null = null;
/** Tirer l'accueil vers le bas (FEAT-090) : disques, images, CD et avancement partagé relus ; une lecture déjà en cours suffit. */
const pull = new Pull($("home"), $("pull"), {
  ready: () => !$("home").hidden && !$("isos").hidden && $("viewer").hidden,
  refresh: () => {
    log("accueil tiré vers le bas : liste relue");
    if (!connected()) { token = null; write("token", null); notice("Ton accès Google a expiré. Reconnecte-toi."); if (offline.away) showFiles(); home(); return; }
    pull.busy(); if (!listing) list(); sharing.now();
  },
});

worker.onerror = (e) => { log(`erreur du fil de lecture : ${e.message}`); notice("La page n'a pas pu démarrer sa partie lecture."); };
worker.onmessage = (e: MessageEvent<FromWorker>) => {
  const m = e.data;
  if (m.type.startsWith("menu-") && (!dvdMenu.opened || ("run" in m && m.run !== dvdMenu.number))) { if (m.type === "menu-image") send({ type: "menu-back", buffer: m.buffer }, [m.buffer]); return; }
  if ("run" in m && m.run !== null && m.run !== run && !m.type.startsWith("menu-")) { if (m.type === "frame") recycle(m.frame); return; }   // lecture déjà quittée
  switch (m.type) {
    case "ready": log("décodeur prêt"); break;
    case "log": log(m.line); break;
    case "packs": offline.receive(m.packs, m.free); break;
    case "unkept": notice(m.message); break;
    case "isos":
      if (offline.lost) { offline.lost = false; showFiles(); home(); }
      if (!same(library, { files: m.files, images: m.images, folders: m.folders })) {      // sinon l'accueil déjà affiché ne bouge pas
        library = { files: m.files, images: m.images, folders: m.folders }; try { write("library", library); } catch { /* trop grande pour être gardée */ }
        showFiles(); offer();
      }
      notice(m.files.length ? null : "Aucun fichier .iso dans le dossier des DVD.");
      break;
    case "cds": if (cds.receive(m.cds) && !file && !cds.opened) showFiles(); break;
    case "listed": if (--listing === 0) pull.done(); break;
    case "image": pictured(m.id, m.side, m.blob); break;
    case "disc":
      episodes = m.episodes; subsOf = 0; discId = m.id; discNow = { name: m.name, id: m.id, label: m.label }; showImages(m.id, m.label);
      if (!m.kept || !advance.known(file!.id)) advance.learn(file!.id, m.id, keysOf(m.episodes));      // hors ligne : pas tout le disque
      if (saved?.file.id === file!.id) { const old = saved, ep = m.episodes.find((x) => x.title === old.episode.title); if (ep && old.duration === undefined) advance.adopt(m.id, keyOf(ep), { ms: Math.round(old.position / 90), track: old.track ?? "" }); }      // gardé avant FEAT-078
      $("disc-name").textContent = m.name; hasMenu = m.menu; offerMenu(); fromMenu = false;
      showTitles(false);
      if (!renderer) try { renderer = screenRenderer(); renderer.prepare(); log(`filtres préparés, image suivante ${renderer.affordsNext ? "" : "non "}utilisée (${renderer.nextMs.toFixed(0)} ms)`); } catch (e) { log(`filtres non préparés : ${(e as Error).message}`); }
      if (autoplay) { const s = autoplay, ep = m.episodes.find((x) => x.title === s.episode.title); autoplay = null; if (ep) play(ep, s.position, s.track); }
      break;
    case "subtitles": received(m.title, m.lang, m.cues); break;
    case "start":
      duration = m.duration; aspect = m.aspect; starts = m.chapters; for (const id of ["chapters", "before", "after"]) $(id).hidden = starts.length < 2;
      log(`début du flux : ${m.detail}`);
      resize(); break;
    case "spu": drawn.add(m.packet); break;
    case "frame": decodeMs.push(m.decodeMs); if (m.frame.seen) renderer?.seen(m.frame.seen); presenter?.push(m.frame); break;
    case "sound": sound.push(m.block); break;
    case "sound-end": sound.finish(); break;
    case "progress": progress = m.progress; break;
    case "menu-image": dvdMenu.image(m); break;
    case "menu-drawing": dvdMenu.drawing(m.image); break;
    case "menu-buttons": dvdMenu.receive(m.buttons); break;
    case "menu-title": menuTitle(m.title, m.from); break;
    case "menu-sound": dvdMenu.sound(m.block); break;
    case "menu-error":
      if (m.kind === "auth") { token = null; write("token", null); leaveMenu(); showTitles(allTitles); notice("Ton accès Google a expiré. Reconnecte-toi."); home(); hold(); vigil(); }
      else dvdMenu.fail(m.kind === "network" ? `Réseau perdu (${m.message}).` : m.kind === "content" ? m.message : `Menu indisponible : ${m.message}`, m.kind !== "content");
      break;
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
    else { notice(`${message}. Reconnecte-toi.`); if (offline.away) { file = null; showFiles(); } home(); }
    return;
  }
  const text = kind === "network" ? `Réseau perdu (${message}).` : message;
  if (presenter && episode) { remember(); const at = map.toVideo(presenter.position), ep = episode; halt();
    // un fichier illisible le restera : les autres pistes d'abord
    const retry: Choice = ["Réessayer", () => play(ep, at, track)], swap = culprit ? tracksOf(ep).filter((t) => t !== culprit).map((t): Choice => [`Écouter : ${labelOf(ep, t)}`, () => play(ep, at, t)]) : [];
    tell(culprit && isFlac(culprit) ? `${labelOf(ep, culprit)} : ${text}` : text, ...(kind === "network" ? [retry, ...swap] : [...swap, retry]));
  }
  else { if (kind === "network") offline.lost = true; notice(offline.away ? null : text); file = null; if (offline.away) showFiles(); home(); }
}

// ---------------------------------------------------------------- Lecteur

let renderer: Renderer | null = null;
const savedProfile = (): Profile => { const p = read<Profile>("profile"); return p && PROFILES.includes(p) ? p : "puriste"; };
/** FEAT-098 S5 : cran d'`Anime4K` qui tient sur cet appareil ; null : pas encore essayé, ou choisi de nouveau. */
let held = read<Rung>("anime4k");
/** Réglage « Niveau » d'Anime4K, moyen par défaut. Le complet est gardé même s'il est trop lent ; seul un refus du navigateur l'enlève. */
let level4k: Level = (() => { const l = read<Level>("anime4k-level"); return l && LEVELS.includes(l) ? l : read<boolean>("anime4k-full") === true ? "complet" : "moyen"; })();   // anime4k-full : page d'avant
/** Sa lenteur a été annoncée : une fois suffit. */
let warned = false;
const start4k = (): Rung => firstRung(savedProfile(), held, level4k);
let { profile, level } = start4k();
let askedFilter = 0;               // Anime4K demandé, pas encore à l'écran
let smpte = read<boolean>("smpte") !== false, split: number | null = null;
const governor = new Governor();
let used = new Set<string>();      // filtres vus pendant l'épisode
let presenter: Presenter<Frame> | null = null;
let episode: Playable | null = null;
let track: TrackId = "fr_vf";
let map = new TimeMap(null);
const sound = new Sound(log);
sound.setTrim(read<number>("trim") ?? 0);
sound.onError = (m) => failed("content", m);
sound.onInterrupted = () => pause();
sound.onStarved = () => { if (presenter?.state === "playing") { presenter.rebuffers++; presenter.buffer(); } };
let run = 0;
let duration = 0, aspect = 4 / 3;
let starts: number[] = [];         // débuts des chapitres (90 kHz)
let progress: Progress | null = null;
let wanted = true;                 // lecture demandée (false : pause)
let halted = false;                // arrêt sur erreur : plus rien n'arrive
let asked = 0;                     // instant du toucher, tant que l'image ne bouge pas encore
let seeking = false;
let lock: { released: boolean; release(): Promise<void> } | null = null;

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
    if (lock && !lock.released) return;
    lock = await navigator.wakeLock.request("screen");
  } catch (e) { log(`écran allumé non garanti : ${(e as Error).message}`); }
}

/** Accès Google expiré : la page garde l'endroit et la piste, « Reprendre » y revient. */
function expired() { token = null; write("token", null); tell("Ton accès Google a expiré.", ["Se reconnecter", signIn]); }

/** [on] : piste voulue, sinon la dernière choisie, sinon la première de l'épisode (voir `choose`). */
function play(ep: Playable, from: number, on?: string) {
  cds.stop();
  sound.unlock();
  const chosen = pick(ep, on, read<string>("track") ?? "fr_vf");
  if (!chosen) { closePlayer(); notice(`${labelEpisode(ep)} : aucun FLAC sur ton Drive, et le son du DVD n'est pas dans un format que la page sait lire.`); return; }
  const flac = isFlac(chosen) ? ep.flacs[chosen]! : null;
  if (!connected() && !offline.held(file, ep)) {
    if (file) { saved = { file, episode: ep, position: from, track: chosen }; write("saved", saved); }
    if (!$("player").hidden) expired(); else { token = null; notice("Ton accès Google a expiré."); home(); }
    return;
  }
  try { renderer ??= screenRenderer(); } catch (e) { failed("content", (e as Error).message); return; }
  if (episode !== ep) { renderer.forget(); const r = start4k(); if (profile !== r.profile || level !== r.level) choose(r.profile, false, r.level); }   // repli de l'épisode d'avant : réessayé
  if (!episode) {
    total = { shown: 0, lost: 0, rebuffers: 0 }; line = ""; drifts = []; reports = 0; used = new Set(renderer.preparing ? [] : [rungName({ profile, level })]);
    log(`LECTURE ${logged(ep)} depuis ${clock(from)}, piste ${labelOf(ep, chosen)}${flac ? `, ${flac.steps.length} paliers` : ""}, filtre ${rungName({ profile, level })}`);
    write("playing", { episode: logged(ep), since: Date.now() });
    if (file) write("played", { ...read<Record<string, number>>("played"), [file.id]: Date.now() });
  }
  if (episode !== ep) { duration = 0; starts = []; }
  episode = ep; track = chosen; map = new TimeMap(flac?.steps ?? null, flac?.film);
  $("track").textContent = `Piste : ${labelOf(ep, chosen)}`; $("title").textContent = labelEpisode(ep);
  $("home").hidden = true; $("player").hidden = false; $("to-menu").hidden = !fromMenu; hold();
  loadSubtitles(ep); announce(ep);
  begin(from);
  void awake(true);
}

/** (Re)lance le flux à la position [from] : début, saut, nouvel essai. */
function begin(from: number) {
  bank();
  run++; halted = false; wanted = true; asked = performance.now(); progress = null;
  presenter?.clear(); drawn.clear(); renderer?.seek(); governor.reset();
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
  if (!Object.values(episode.flacs).some((f) => f.film)) write("track", preference(episode, other));     // film : choix gardé pour lui seul, comme Light
  play(episode, at, other);
}

// Sous-titres : calés sur l'image montrée, quelle que soit la piste son
let subs = new Map<Lang, Cue[] | null>(), subsOf = 0;            // répliques reçues (null : illisibles) et leur titre
let imageAt = 0;                                                 // milieu de l'image montrée (90 kHz) : une réplique change sur l'image la plus proche
const upper = (l: string) => l.toUpperCase();
const langsOf = (ep: Playable) => LANGS.filter((l) => ep.subtitles[l]);
/** Fichiers encore proposés ; ce qui s'affiche, fichier ou piste du DVD : le dernier choix, si l'épisode l'a. Jamais les deux. */
const offered = () => (episode ? langsOf(episode).filter((l) => subs.get(l) !== null) : []);
const chosenSub = (): SubId | null => (episode ? chooseSubtitles(offered(), episode.dvdSubtitles, read<string>("subtitles")) : null);
const nameSub = (id: SubId) => (typeof id === "number" ? episode!.dvdSubtitles[id]!.label : upper(id));
/** Sous-titres dessinés du DVD, reçus avec l'image. */
const drawn = new SpuTrack();
let painted: SpuImage | null = null;

function loadSubtitles(ep: Playable) {
  if (subsOf !== ep.title) { subs = new Map(); subsOf = ep.title; send({ type: "subtitles", title: ep.title, files: ep.subtitles }); }
  $("panel").hidden = true; labelSubtitles();
}
function received(title: number, lang: Lang, cues: Cue[] | null) {
  if (title !== subsOf || !episode) return;
  const waited = chosenSub() === lang;
  subs.set(lang, cues);
  if (!cues && waited) caption(`Sous-titres ${upper(lang)} illisibles.`);
  labelSubtitles(); if (opened() === "subtitles") panel();
  subtitle();
}
function labelSubtitles() { const l = chosenSub(); $("subtitles").textContent = `ST : ${l === null ? "Aucun" : nameSub(l)}`; }
/** Réplique de l'image montrée ; toujours du texte, jamais du HTML. */
function subtitle() {
  const box = $("subtitle"), l = countdown ? null : chosenSub(), text = typeof l === "string" ? textAt(subs.get(l) ?? [], imageAt / 90) : "";
  if (box.textContent !== text) box.textContent = text;
  paint(typeof l === "number" ? drawn.at(episode!.dvdSubtitles[l]!.stream, imageAt, episode!.palette) : null);
}
/** Dessin du DVD, à sa place sur l'image, comme le disque l'a prévu. */
function paint(image: SpuImage | null) {
  if (image === painted) return;
  painted = image;
  const c = $<HTMLCanvasElement>("dvd-subtitle"), g = c.getContext("2d")!;
  c.hidden = image === null;
  if (!image) return;
  c.width = 720; c.height = episode!.lines;                                             // efface aussi
  g.putImageData(new ImageData(image.pixels as Uint8ClampedArray<ArrayBuffer>, image.width, image.height), image.x, image.y);
}
/** Taille et place : dans l'image, au-dessus de la barre quand elle est là. */
function placeSubtitle() {
  const image = $("video").getBoundingClientRect(), box = $("subtitle"), h = image.height;
  const bar = $("controls").classList.contains("off") ? innerHeight : $("bar").getBoundingClientRect().top;
  box.style.fontSize = `${h * SIZES[size()][1]}px`; box.style.width = `${image.width * (1 - 2 * MARGIN)}px`;
  $("skip").style.bottom = `${innerHeight - $("bar").getBoundingClientRect().top + 10}px`;
  box.style.bottom = `${innerHeight - Math.min(image.bottom - h * MARGIN, bar - 6)}px`;
  const side = smpte ? image.width / (720 / SIDE_COLUMNS - 2) : 0;                            // mêmes colonnes rognées que l'image
  Object.assign($("dvd-subtitle").style, { left: `${image.left - side}px`, top: `${image.top}px`, width: `${image.width + 2 * side}px`, height: `${h}px` });
  placeSplit();
}
const size = (): Size => { const s = read<Size>("subtitle-size"); return s && s in SIZES ? s : "medium"; };

// Panneau des choix, ouvert par « Piste » ou par « ST »
type Panel = "image" | "track" | "subtitles" | "chapters" | "speed" | "sleep";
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
/** Chapitres et leur heure ; celui en cours est marqué. */
function chapterPanel() {
  const now = indexAt(starts, map.toVideo(presenter!.position));
  unfold("chapters");
  row(...starts.map((s, i): Item => [`${episode?.chapterNames?.[i + 1] ?? chapterName(starts, i)} · ${clock(s)}`, i === now, () => { $("panel").hidden = true; jump(s); }]));
}
const sleep = new Sleep();
function sleepPanel() {
  unfold("sleep");
  row(...SLEEP.map(([minutes, label]): Item => [label, minutes === sleep.minutes, () => { sleep.set(minutes, Date.now()); log(`minuteur : ${label}`); $("panel").hidden = true; labelSleep(); controls(true); }]));
}
function labelSleep() { const l = sleep.label(Date.now()) ?? "Minuteur"; if ($("sleep").textContent !== l) $("sleep").textContent = l; }
function speedPanel() { unfold("speed"); row(...SPEEDS.map((v): Item => [speedLabel(v), v === sound.speed, () => { $("panel").hidden = true; pace(v); controls(true); }])); }
function pace(v: number) { if (v !== sound.speed) log(`vitesse ${speedLabel(v)}`); sound.setSpeed(v); $("speed").textContent = speedLabel(v); }
/** Un panneau par bouton ; le rappuyer le ferme. */
function press(of: Panel, show: () => void) { if (opened() !== of && episode && !halted) show(); else $("panel").hidden = true; controls(true); }
/** Choix des sous-titres : fichiers de Drive avec leur taille, puis pistes du DVD, « Aucun ». */
function panel() {
  const now = chosenSub(), files = offered(), own = episode?.dvdSubtitles ?? [];
  const pick = (l: SubId | null) => () => {
    write("subtitles", l === null ? null : subPreference(own, l)); log(`sous-titres ${l === null ? "aucun" : nameSub(l)}${typeof l === "string" && !subs.has(l) ? " (fichier en cours de lecture)" : ""}`);
    $("panel").hidden = true; labelSubtitles(); subtitle(); controls(true);
  };
  unfold("subtitles");
  if (files.length || own.length) row(...[...files, ...own.keys()].map((l): Item => [nameSub(l), l === now, pick(l)]), ["Aucun", now === null, pick(null)]);
  else say(episode?.kind === "title" ? "Aucun sous-titre pour ce titre." : "Aucun sous-titre pour cet épisode.");
  if (files.length) row(...(Object.keys(SIZES) as Size[]).map((s): Item => [SIZES[s][0], s === size(), () => { write("subtitle-size", s); placeSubtitle(); panel(); }]));
}

/** Ajoute les compteurs de la lecture en cours au total. */
function bank() {
  if (!presenter) return;
  total.shown += presenter.shown; total.lost += presenter.lost; total.rebuffers += presenter.rebuffers;
  presenter.shown = presenter.lost = presenter.rebuffers = 0;
}
function remember() {
  if (!presenter || !episode || !file) return;
  const at = presenter.state === "ended" ? duration : map.toVideo(presenter.position), end = duration ? seenAt(episode.kind, starts, duration) : Infinity, key = keyOf(episode);
  if (duration) advance.update(file.id, key, at / 90, duration / 90, end / 90, track);
  saved = at >= 10 * 90_000 && at < end ? { file, episode, position: Math.round(at), track, duration } : null;
  write("saved", saved);
}
function halt() { halted = true; sound.pause(); send({ type: "stop" }); presenter?.pause(); void awake(false); }

/** Bilan de l'épisode qu'on quitte. */
function finish() {
  if (!episode) return;
  remember(); bank();
  const c = renderer?.counts; if (c && (c.fields || c.whole || c.sharp)) log(`images : ${c.fields} désentrelacées (${c.bottom} trame basse, ${c.alone} sans précédente${c.weave ? `, ${c.weave} tissées` : ""}, ${c.next} avec image suivante), ${c.whole} entières malgré leur marque, ${c.sharp} accentuées`);
  if (renderer) renderer.counts = { fields: 0, whole: 0, bottom: 0, alone: 0, sharp: 0, weave: 0, next: 0 };
  log(`BILAN ${logged(episode)} : ${total.shown} images affichées, ${total.lost} perdues (${percent(total.lost, total.shown + total.lost)}), ${total.rebuffers} mises en mémoire, filtre ${[...used].join(" puis ")}${gaps(summary(drifts))}`);
  sound.pause(); presenter?.clear(); presenter = null; episode = null;
}
function closePlayer(menu = false) {
  fromMenu = false;
  const was = !$("player").hidden;
  stopCountdown();
  finish();
  send({ type: "stop" });
  tell(null); run++;
  write("playing", null); void awake(false); journal.save();
  $("player").hidden = true; pace(1); bolt(false); compare(null); $("skip").hidden = true; clearTimeout(tapTimer); tapTimer = undefined; $("tapped").hidden = true;
  if (menu) { openMenu(); if (dvdMenu.opened) return; }
  if (file) showTitles(allTitles);
  home();
  if (was) { hold(); vigil(); }
  if (was) sharing.now();
}
/** Écarts image / son : médiane et p95 en valeur absolue. */
const gaps = (d: { median: number; p95: number; max: number }) => (d.max ? `, écart image/son méd ${d.median.toFixed(1)} p95 ${d.p95.toFixed(1)} max ${d.max.toFixed(0)} ms` : "");
const percent = (a: number, b: number) => `${b ? ((100 * a) / b).toFixed(2).replace(".", ",") : "0"} %`;

function screenRenderer() {
  const r = new Renderer($<HTMLCanvasElement>("video"));
  r.onRefused = (reason, now, refused) => { log(`ERREUR filtre refusé : ${reason}`); if (refused === profile || (profile === "anime4k" && refused === "anime90s")) { const was = profile; if (was === "anime4k") { set4k("moyen"); hold4k({ profile: now, level: "complet" }); } choose(now, false); (episode ? caption : notice)(`${LABELS[was]} indisponible ici : image en ${LABELS[now]}.`); } };
  r.onLevel = (reason, to) => { log(`ERREUR niveau refusé : ${reason}`); if (to.profile === "film" && profile !== "film") return; const was = rungName({ profile, level }); if (to.profile === "anime4k") { set4k("moyen"); hold4k(to); } level = to.level; (episode ? caption : notice)(`${was} indisponible ici : ${rungName(to)}.`); };
  r.onReady = (now) => { used.add(rungName({ profile: "anime4k", level: now })); governor.reset(); log(`filtre ${rungName({ profile: "anime4k", level: now })} à l'écran${askedFilter ? ` après ${Math.round(performance.now() - askedFilter)} ms` : ""}`); askedFilter = 0; };
  r.onReduced = (what) => log(`filtre sans un complément, refusé par le navigateur : ${what}`);
  r.setSmpte(smpte); r.setProfile(profile, level);
  return r;
}
/** Filtre d'image, sans toucher au son ; [keep] : choix gardé pour la prochaine fois. */
function choose(p: Profile, keep: boolean, at: Level = firstLevel(p, level4k)) {
  const same = p === profile && at === level;
  profile = p; level = at;
  if (keep) { write("profile", p); if (p === "anime4k") hold4k(null); }
  $("profile").textContent = `Filtre : ${LABELS[p]}`;
  if (renderer && (!same || renderer.profile !== p)) { askedFilter = performance.now(); renderer.setProfile(p, at); }
  const later = renderer?.preparing === true; if (!later) { askedFilter = 0; used.add(rungName({ profile, level })); }
  log(`filtre ${rungName({ profile, level })}${later ? ", en préparation" : ""}`);
  if (p === "puriste") compare(null);
  if (opened() === "image") imagePanel();
}
function hold4k(r: Rung | null) { held = r; write("anime4k", r); }
function set4k(l: Level) { level4k = l; warned = false; write("anime4k-level", l); }
/** « Avant / Après » : part de l'image d'origine, à gauche ; null : éteint. */
function compare(at: number | null) { split = at === null ? null : splitAt(at); renderer?.setSplit(split); placeSplit(); }
function placeSplit() {
  const line = $("split"), r = $("video").getBoundingClientRect(); line.hidden = split === null;
  if (split !== null) { Object.assign(line.style, { left: `${r.left + r.width * split}px`, top: `${r.top}px`, height: `${r.height}px` }); line.ariaValueNow = String(Math.round(100 * split)); }
}
function imagePanel() {
  unfold("image");
  row(...PROFILES.map((p): Item => [LABELS[p], p === profile, () => { choose(p, true); controls(true); }]));
  if (profile === "anime4k") row(...([["Allégé", "allege"], ["Moyen", "moyen"], ["Complet", "complet"]] as const).map(([l, at]): Item => [`Niveau : ${l}`, at === level, () => { set4k(at); log(`Anime4K : niveau ${l.toLowerCase()}${at === "complet" ? " forcé" : ""}`); choose("anime4k", true); controls(true); }]));
  if (profile !== "puriste") {
    row(["Avant / Après", split !== null, () => { compare(split === null ? 0.5 : null); log(`avant / après ${split === null ? "éteint" : "allumé"}`); imagePanel(); }], ["Maintenir : Original", false, () => {}]);
    const hold = $("panel").lastElementChild!.lastElementChild as HTMLButtonElement, show = (on: boolean) => () => { renderer?.setOriginal(on); $("split").hidden = on || split === null; };
    hold.onpointerdown = (e) => { hold.setPointerCapture(e.pointerId); show(true)(); }; hold.onpointerup = hold.onpointercancel = hold.onlostpointercapture = show(false);
  }
  row(...([["SMPTE", true], ["Brutes", false]] as const).map(([l, on]): Item => [`Proportions : ${l}`, on === smpte, () => { smpte = on; write("smpte", on); log(`proportions ${l}`); renderer?.setSmpte(on); placeSubtitle(); imagePanel(); }]));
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
  if (sleep.minutes === 0) { log("minuteur : fin de l'épisode"); sleep.set(null, 0); labelSleep(); closePlayer(); return; }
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

/** Gestes : deux touchers sur un côté, puis chacun des suivants, ±10 s ; un seul saut, quand le doigt s'arrête. */
const taps = new Taps();
let tapTimer: ReturnType<typeof setTimeout> | undefined;
function tapped(x: number) {
  const total = taps.tap(x / innerWidth, performance.now());
  if (total === null || !presenter || halted) { if (total === null) controls($("controls").classList.contains("off")); return; }
  $("tapped").textContent = `${total > 0 ? "+" : "−"}${Math.abs(total)} s`; $("tapped").className = total > 0 ? "right" : ""; $("tapped").hidden = false;
  clearTimeout(tapTimer); tapTimer = setTimeout(() => { tapTimer = undefined; $("tapped").hidden = true; if (presenter) jump(map.toVideo(presenter.position) + total * 90_000); }, 700);
}
/** Verrou : plus rien ne répond, sauf « Déverrouiller », montré 3 s par un toucher. */
let locked = false, unlockTimer: ReturnType<typeof setTimeout> | undefined;
function bolt(on: boolean) { locked = on; $("unlock").hidden = !on; if (on) { controls(false); hint(); } }
function hint() { $("unlock").hidden = false; clearTimeout(unlockTimer); unlockTimer = setTimeout(() => { $("unlock").hidden = true; }, 3_000); }
const chapter = (to: number | null) => { if (to !== null) jump(to); };
const videoAt = () => map.toVideo(presenter?.position ?? 0);

/** Écouteurs et écran verrouillé : commandes du système, quand Safari les donne. */
function announce(ep: Playable) {
  const m = navigator.mediaSession as MediaSession | undefined;
  if (!m) return;
  try {
    m.metadata = new MediaMetadata({ title: labelEpisode(ep), artist: $("disc-name").textContent ?? "" });
    const on = (action: MediaSessionAction, f: (d: MediaSessionActionDetails) => void) => m.setActionHandler(action, (d) => { if (!locked) f(d); });
    on("play", () => { if (!wanted) toggle(); }); on("pause", pause); on("seekbackward", () => jump(videoAt() - 900_000)); on("seekforward", () => jump(videoAt() + 900_000));
    on("previoustrack", () => { if (starts.length) chapter(previous(starts.map((s) => s / 90), videoAt() / 90) * 90); }); on("nexttrack", () => chapter(following(starts, videoAt())));
    on("seekto", (d) => { if (d.seekTime !== undefined) jump(d.seekTime * 90_000); });
  } catch (e) { log(`commandes du système indisponibles : ${(e as Error).message}`); }
}
addEventListener("keydown", (e) => {
  if (!presenter || locked || (e.target as HTMLElement).closest("input, button")) return;
  const act = ({ " ": toggle, ArrowLeft: () => jump(videoAt() - 900_000), ArrowRight: () => jump(videoAt() + 900_000) } as Record<string, () => void>)[e.key];
  if (act) { e.preventDefault(); act(); }
});

let hideAt = 0;
function controls(show: boolean) {
  if (locked) show = false;
  $("controls").classList.toggle("off", !show);
  if (!show) $("panel").hidden = true;
  hideAt = show && $("panel").hidden ? performance.now() + 3_500 : Infinity;
  if (presenter) placeSubtitle();
  $("toggle").textContent = wanted ? "Pause" : "Lecture";
  if (navigator.mediaSession) navigator.mediaSession.playbackState = wanted ? "playing" : "paused";
}

const fast = () => progress !== null && progress.activeMs > 0 && (progress.bytes * 8) / progress.activeMs / 1000 >= FAST;

let shownAt = 0;
function frame(now: number) {
  requestAnimationFrame(frame);
  if (lastFrame && !document.hidden) intervals.push(now - lastFrame);
  lastFrame = now;
  const p = presenter;
  if (!p) return;
  if (sleep.over(Date.now())) { log("minuteur : pause"); sleep.set(null, 0); labelSleep(); bolt(false); if (countdown) { closePlayer(); return; } pause(); caption("Minuteur : lecture en pause."); }
  if (p.state === "buffering" && !halted) {
    const still = p.still();
    if (still) { renderer!.draw(still, renderer!.affordsNext ? p.following : null); imageAt = map.toVideo(still.pts) + still.duration / 2; subtitle(); } else if (p.following && renderer!.affordsNext) renderer!.expect(p.following);
    const enough = p.complete || (p.queued >= START_FRAMES && progress !== null && (progress.complete || progress.ahead >= (p.rebuffers ? REBUFFER_AHEAD : fast() ? FAST_AHEAD : START_AHEAD))) && sound.ahead(p.position) >= SOUND_AHEAD;
    if (enough && p.queued && !sound.running) {
      if (now - asked > 1_500) tell("iOS retient le son.", ["Lancer le son", () => { asked = performance.now(); sound.unlock(); }]);
    } else if (enough && p.queued) {
      p.start(); sound.play(); tell(null);
      if (asked) { log(`démarrage en ${Math.round(now - asked)} ms à ${clock(map.toVideo(p.position))}`); asked = 0; }
    } else tell(p.rebuffers ? "Mise en mémoire…" : "Chargement…");
  }
  // ce qui s'entendra quand l'image dessinée maintenant sera à l'écran, au rafraîchissement suivant
  const t = performance.now(), later = sound.playing ? (now + vsync - t) * 90 * sound.speed : 0;
  const f = p.tick(sound.position(t) + later, vsync * 45 * sound.speed);
  if (f) {
    const before = performance.now();
    renderer!.draw(f, renderer!.affordsNext ? p.following : null);
    drawMs.push(performance.now() - before);
    imageAt = map.toVideo(f.pts) + f.duration / 2; subtitle();
    if (sound.playing) drift.push((f.pts - sound.raw(t) - later) / 90 / sound.speed);
  }
  if (p.state !== "playing" && sound.playing) sound.pause();
  if (now - heardAt > 250) { heardAt = now; send({ type: "heard", run, sample: Math.round((p.position * 48) / 90) }); }
  if (p.state === "buffering" && !halted && !asked) { asked = now; log(`mise en mémoire à ${clock(map.toVideo(p.position))}, son ${Math.min(sound.ahead(p.position), 99).toFixed(1)} s d'avance`); }
  if (f || p.state !== "playing") renderer!.advance();
  if (renderer!.preparing) governor.reset();
  const slow = governor.tick(now, p.state === "playing" && !document.hidden, p.lost, p.shown), was: Rung = { profile, level }, down = slow === null ? null : lower(was);
  if (slow !== null && profile === "anime4k" && level4k === "complet") {
    if (!warned) { log(`filtre ${rungName(was)} trop lent (${slow.toFixed(1)} % d'images perdues en 25 s), gardé : niveau forcé`); caption(`${rungName(was)} trop lent ici. Pour une image fluide : « Filtre », « Niveau : Moyen ».`); }
    warned = true;
  } else if (slow !== null && down) {
    log(`filtre ${rungName(was)} trop lent (${slow.toFixed(1)} % d'images perdues en 25 s)`); caption(`${rungName(was)} trop lent ici : image en ${rungName(down)}.`);
    if (savedProfile() === "anime4k") hold4k(down);
    choose(down.profile, false, down.level);
  }
  if (p.state === "ended" && wanted) ended();
  if (now - windowAt >= 10_000) report(now);
  if (wanted && now > hideAt && p.state === "playing" && !seeking) controls(false);
  if (now - shownAt >= 250) { shownAt = now; show(p); }
}

function show(p: Presenter<Frame>) {
  const at = map.toVideo(p.position);
  const skip = locked || countdown || p.state === "ended" ? null : skipAt(starts.map((s) => s / 90), at / 90), b = $("skip");
  b.hidden = skip === null; if (skip) { if (b.textContent !== skip.label) b.textContent = skip.label; b.onclick = () => { log(skip.label); jump(skip.to * 90); }; }
  labelSleep();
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
    `filtre         ${rungName({ profile, level })}, dessin ${g.median.toFixed(1)} ms (p95 ${g.p95.toFixed(1)})\n` +
    `débit          ${rate.toFixed(0)} Mbit/s, ${progress?.retries ?? 0} nouveaux essais\n` +
    `écran          ${(1000 / (i.median || vsync)).toFixed(0)} Hz, ${long} retards, max ${i.max.toFixed(0)} ms\n` +
    `mémoire        ${((progress?.memory ?? 0) / 1e6).toFixed(0)} Mo`;
  if (p.state === "playing")
    log(`10 s à ${clock(map.toVideo(p.position))} : affichées ${p.shown - windowShown}, perdues ${p.lost - windowLost}, décodage méd ${d.median.toFixed(2)} p95 ${d.p95.toFixed(2)} max ${d.max.toFixed(1)} ms, ` +
      `filtre ${rungName({ profile, level })}, dessin méd ${g.median.toFixed(2)} p95 ${g.p95.toFixed(2)} max ${g.max.toFixed(1)} ms, ` +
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
$("filter").oninput = seek;
$("filter").onkeydown = (e) => { if (e.key === "Enter") $("filter").blur(); };          // range le clavier de l'iPhone
$("viewer").onclick = () => { const v = $("viewer"); v.classList.toggle("zoom"); v.scrollTo((v.scrollWidth - v.clientWidth) / 2, 0); };
$("viewer-close").onclick = () => { $("viewer").hidden = $("viewer-close").hidden = true; $("viewer").replaceChildren(); };
$("all-titles").onclick = () => showTitles(true);
$("arrange-disc").onclick = () => { const s = shelves.find((x) => x.discs.some((d) => d.file.id === file?.id)), d = s?.discs.find((x) => x.file.id === file?.id); if (s && d) ranger.disc(shelves, s, d); };
$("back").onclick = () => { file = null; notice(null); showFiles(); home(); scrollTo(0, place.series || place.box ? 0 : scrolled); if (!library.files.length) list(); };
$("resume-button").onclick = () => { if (saved) { sound.unlock(); autoplay = saved; open(saved.file); } };
$("share").onclick = () => void journal.share();
$("wipe").onclick = () => { if (confirm("Effacer le journal ?")) journal.clear(); };
$("forget").onclick = () => { write("client", null); $<HTMLInputElement>("client").value = ""; write("token", null); write("library", null); write("roots", null); cds.clear(); void forgetImages(); library = { files: [], images: [], folders: [] }; token = null; file = null; home(); };
$("quit").onclick = () => closePlayer();
$("to-menu").onclick = () => closePlayer(true);
$("open-menu").onclick = openMenu;
$("menu").addEventListener("click", () => sound.unlock());
$("track").onclick = () => press("track", trackPanel);
$("chapters").onclick = () => press("chapters", chapterPanel);
$("speed").onclick = () => press("speed", speedPanel);
$("sleep").onclick = () => press("sleep", sleepPanel);
$("lock").onclick = () => bolt(true);
$("unlock").onclick = () => { bolt(false); controls(true); };
$("before").onclick = () => chapter(previous(starts.map((s) => s / 90), videoAt() / 90) * 90);
$("after").onclick = () => chapter(following(starts, videoAt()));
$("subtitles").onclick = () => { if (opened() !== "subtitles") panel(); else $("panel").hidden = true; controls(true); };
$("toggle").onclick = toggle;
$("minus").onclick = () => jump(map.toVideo(presenter?.position ?? 0) - 900_000);
$("plus").onclick = () => jump(map.toVideo(presenter?.position ?? 0) + 900_000);
$("more").onclick = () => { $("shift").hidden = !$("shift").hidden; controls(true); };
$("toggle-stats").onclick = () => { $("stats").hidden = !$("stats").hidden; controls(true); };
function trim(by: number) {
  const ms = Math.min(400, Math.max(-400, (read<number>("trim") ?? 0) + by));
  write("trim", ms); sound.setTrim(ms); log(`réglage du son : ${ms} ms`); $("trim").textContent = `${ms} ms`; controls(true);
}
$("profile").onclick = () => press("image", imagePanel);
$("split").onpointerdown = (e) => $("split").setPointerCapture(e.pointerId);
$("split").onpointermove = (e) => { if ($("split").hasPointerCapture(e.pointerId)) { const r = $("video").getBoundingClientRect(); compare((e.clientX - r.left) / r.width); } };
$("profile").textContent = `Filtre : ${LABELS[profile]}`;
$("sooner").onclick = () => trim(-10);
$("later").onclick = () => trim(10);
$("trim").textContent = `${read<number>("trim") ?? 0} ms`;
$("seek").oninput = () => { seeking = true; hideAt = Infinity; };
$("seek").onchange = () => { seeking = false; jump((Number($<HTMLInputElement>("seek").value) / 1000) * duration); };
$("player").onclick = (e) => { if ((e.target as HTMLElement).closest("button, input, #bar, #panel, #split")) return; if (locked) hint(); else tapped(e.clientX); };
document.addEventListener("visibilitychange", () => {
  log(document.hidden ? "page en arrière-plan" : "page au premier plan"); if (!document.hidden) sharing.home();
  if (document.hidden) { if (countdown) { stopCountdown(); closePlayer(); } pause(); sound.sleep(); journal.save(); }
  lastFrame = 0; hold(); vigil(); dvdMenu.pause(document.hidden); if (dvdMenu.opened && !document.hidden) { sound.unlock(); void awake(true); }
});
// le réseau part ou revient : l'accueil suit, une lecture en cours continue
for (const e of ["online", "offline"]) addEventListener(e, () => { log(e === "online" ? "réseau revenu" : "réseau coupé"); offerMenu(); offline.lost = false; if (busy() || !offline.files().length) return; if (!file) showFiles(); home(); if (e === "online" && connected()) list(); });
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
if (connected()) { send({ type: "token", token: token!.value }); showFiles(); if (roots()) { if (navigator.onLine) { list(); sharing.home(); } } else { cds.clear(); folders.open(); } }
home();
navigator.serviceWorker?.register("sw.js").catch((e: Error) => log(`page non gardée pour le hors-ligne : ${e.message}`));
requestAnimationFrame(frame);
