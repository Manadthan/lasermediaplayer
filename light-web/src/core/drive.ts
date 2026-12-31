/** FEAT-070 — Google Drive : dossiers choisis et lecture par plages. Rien n'y est écrit, sauf le fichier d'avancement (FEAT-085). */
import type { ByteSource } from "./bytes.ts";
import { WriteDenied } from "./auth.ts";
import { isCatalog } from "./catalog.ts";
import { gtEpisodeOf, ownedByGt } from "./series.ts";

export type DriveKind = "auth" | "quota" | "network" | "missing" | "other";
export class DriveError extends Error {
  readonly kind: DriveKind;
  constructor(kind: DriveKind, message: string) { super(message); this.kind = kind; }
}
/** Fichier de Drive ; [modified] : date de Drive, comparable telle quelle ; [folder] : son dossier ; [md5] : son contenu ; [picture] : une image ; [added] : arrivée sur Drive (ms) ;
 *  [discId] : identifiant du disque écrit par le copieur (FEAT-110). Absents d'une liste gardée par une version d'avant. */
export interface IsoFile { id: string; name: string; size: number; modified?: string; folder?: string; md5?: string; picture?: true; added?: number; discId?: string }
export interface Folder { id: string; name: string }
/** Contenu d'un dossier choisi ; [folders] : nom de chaque sous-dossier, sans [root] ; [paths] : son chemin depuis [root] ; [full] : trop de dossiers, liste coupée. */
export interface Tree { root: string; files: IsoFile[]; folders: Map<string, string>; paths: Map<string, string>; full: boolean }
interface Row { id: string; name: string; mimeType?: string; size?: string; modifiedTime?: string; parents?: string[]; md5Checksum?: string; createdTime?: string; properties?: Record<string, unknown> }
export interface Net { fetch: typeof fetch; sleep(ms: number): Promise<void>; now(): number; log(line: string): void }

const API = "https://www.googleapis.com/drive/v3/files", UPLOAD = "https://www.googleapis.com/upload/drive/v3/files";
const FOLDER = "application/vnd.google-apps.folder", MAX_FOLDERS = 500, MAX_DEPTH = 8, BATCH = 20;
const inside = (id: string) => `'${id.replace(/[\\']/g, "")}' in parents`;
const fileOf = (f: Row): IsoFile => ({ id: f.id, name: f.name, size: Number(f.size ?? 0), modified: f.modifiedTime, folder: f.parents?.[0], md5: f.md5Checksum, ...(f.mimeType?.startsWith("image/") ? { picture: true as const } : {}),
  ...(Date.parse(f.createdTime ?? "") > 0 ? { added: Date.parse(f.createdTime!) } : {}), ...(typeof f.properties?.discId === "string" ? { discId: f.properties.discId } : {}) });
const QUOTA = /rateLimitExceeded|userRateLimitExceeded|downloadQuotaExceeded|quotaExceeded|dailyLimitExceeded/i;
/** Attente des en-têtes, puis du corps ; durée totale des nouveaux essais (S7 de FEAT-030 : 30 s). */
const HEADERS_MS = 6_000, BODY_MS = 20_000, GIVE_UP_MS = 30_000;

export class Drive {
  /** Octets reçus et temps passé avec au moins une lecture en cours : débit mesuré. */
  bytes = 0;
  retries = 0;
  private busySince = 0;
  private busyMs = 0;
  private active = 0;
  private token: () => string;
  private net: Net;

  constructor(token: () => string, net: Net) { this.token = token; this.net = net; }

  get activeMs() { return this.busyMs + (this.active ? this.net.now() - this.busySince : 0); }

  /**
   * Fichiers de [root] et de ses sous-dossiers (FEAT-084), niveau par niveau, dans l'ordre des noms ; rien d'autre du Drive n'est demandé.
   * [skip] : sous-dossier laissé de côté. Mêmes bornes que Light (`DriveClient.MAX_FOLDERS`, `MAX_DEPTH`).
   */
  async walk(root: string, skip: string | null = null): Promise<Tree> {
    const files: IsoFile[] = [], folders = new Map<string, string>(), paths = new Map<string, string>(), seen = new Set([root]);
    let level = [root], full = false;
    for (let depth = 0; level.length; depth++) {
      const groups = Array.from({ length: Math.ceil(level.length / BATCH) }, (_, k) => level.slice(k * BATCH, (k + 1) * BATCH));
      const rows = (await Promise.all(groups.map((g) => this.query(`(${g.map(inside).join(" or ")})`)))).flat(), next: string[] = [];
      for (const f of rows) {
        if (f.mimeType !== FOLDER) { files.push(fileOf(f)); continue; }
        if (f.id === skip || seen.has(f.id)) continue;
        if (seen.size >= MAX_FOLDERS || depth >= MAX_DEPTH) { full = true; continue; }
        const above = paths.get(f.parents?.[0] ?? ""), name = f.name.replaceAll("/", "∕");       // « AC/DC » : un seul dossier
        paths.set(f.id, above === undefined ? name : `${above}/${name}`);
        seen.add(f.id); folders.set(f.id, f.name); next.push(f.id);
      }
      level = next;
    }
    const key = new Map(files.map((f) => [f, f.name.toLowerCase()]));
    return { root, files: files.sort((a, b) => (key.get(a)! < key.get(b)! ? -1 : key.get(a)! > key.get(b)! ? 1 : 0)), folders, paths, full };
  }

  /** Pour choisir : sous-dossiers de [parent] (« root » : Mon Drive), ou dossiers nommés [name], avec le nom de leur parent. */
  async subfolders(parent: string): Promise<Folder[]> { return (await this.query(`${inside(parent)} and mimeType = '${FOLDER}'`)).map((f) => ({ id: f.id, name: f.name })); }
  async foldersNamed(name: string): Promise<(Folder & { parent: string })[]> {
    const found = (await this.query(`name = '${name}' and mimeType = '${FOLDER}' and 'me' in owners`)).filter((f) => f.name === name).slice(0, 5);
    return Promise.all(found.map(async (f) => ({ id: f.id, name: f.name, parent: f.parents?.[0] ? await this.folderName(f.parents[0]) : "" })));
  }
  private async folderName(id: string): Promise<string> { return (JSON.parse(new TextDecoder().decode(await this.request(`${API}/${encodeURIComponent(id)}?fields=name`))) as { name: string }).name; }

  /** Catalogues (`*.catalog.json`) lus ; un même fichier rangé deux fois n'est lu qu'une fois. */
  async catalogs(all: IsoFile[]): Promise<{ name: string; text: string }[]> {
    const files = all.filter((f, i) => isCatalog(f.name) && f.size > 0 && f.size < 4e6 && all.findIndex((x) => x.name === f.name && x.size === f.size) === i);
    return Promise.all(files.map(async (f) => ({ name: f.name, text: new TextDecoder().decode(await this.source(f).read(0, f.size)) })));
  }

  /** CD copiés : dossiers de [tree] où il y a un `album.json`, avec leurs fichiers et son texte (null : illisible). */
  async cds(tree: Tree): Promise<{ id: string; name: string; files: IsoFile[]; json: string | null }[]> {
    const albums = tree.files.filter((f) => f.name === "album.json" && f.folder && tree.folders.has(f.folder));
    const found = await Promise.all(albums.map(async (f) => ({
      id: f.folder!, name: tree.folders.get(f.folder!)!, files: tree.files.filter((x) => x.folder === f.folder),
      json: f.size > 0 && f.size <= 1024 * 1024 ? await this.source(f).read(0, f.size).then((b) => new TextDecoder().decode(b), (e: unknown) => { if (e instanceof DriveError && e.kind === "auth") throw e; return null; }) : null,
    })));
    return found.sort((a, b) => (a.name.toLowerCase() < b.name.toLowerCase() ? -1 : 1));
  }

  /** Avancement partagé (FEAT-085) : fichiers à soi nommés [name], où qu'ils soient ; leur texte ; les remplacer, ou en créer un. */
  async named(name: string): Promise<string[]> { return (await this.query(`name = '${name}' and mimeType != '${FOLDER}' and 'me' in owners`)).slice(0, 5).map((f) => f.id); }
  async text(id: string): Promise<string> { return new TextDecoder().decode(await this.request(`${API}/${encodeURIComponent(id)}?alt=media`)); }
  async replace(id: string, text: string): Promise<void> { await this.send("PATCH", `${UPLOAD}/${encodeURIComponent(id)}?uploadType=media&fields=id`, "application/json", text); }
  async create(folder: string, name: string, text: string): Promise<string> {
    const cut = `lmp-${crypto.randomUUID()}`, part = (body: string) => `--${cut}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${body}\r\n`;
    return (await this.send("POST", `${UPLOAD}?uploadType=multipart&fields=id`, `multipart/related; boundary=${cut}`, `${part(JSON.stringify({ name, parents: [folder], mimeType: "application/json" }))}${part(text)}--${cut}--`)).id;
  }
  /** Un seul essai : la synchronisation suivante refera ce qui a raté. */
  private async send(method: string, url: string, type: string, body: string): Promise<{ id: string }> {
    let r: Response, back: string;
    try { r = await this.net.fetch(url, { method, headers: { Authorization: `Bearer ${this.token()}`, "Content-Type": type }, body, cache: "no-store", signal: AbortSignal.timeout(BODY_MS) }); back = await r.text(); }
    catch { throw new DriveError("network", "envoi impossible"); }
    if ((r.status === 403 && !QUOTA.test(back)) || r.status === 404) throw new WriteDenied("écriture refusée par Google");         // 404 : fichier d'une autre appli, lu mais pas à nous
    if (!r.ok) throw failure(r.status, back);
    return JSON.parse(back) as { id: string };
  }

  private async query(what: string): Promise<Row[]> {
    const out: Row[] = [];
    let page = "";
    do {
      const q = new URLSearchParams({ q: `${what} and trashed = false`, pageSize: "1000", spaces: "drive", orderBy: "name", fields: "nextPageToken,files(id,name,mimeType,size,modifiedTime,parents,md5Checksum,createdTime,properties)" });
      if (page) q.set("pageToken", page);
      const j = JSON.parse(new TextDecoder().decode(await this.request(`${API}?${q}`))) as { nextPageToken?: string; files: Row[] };
      out.push(...j.files);
      page = j.nextPageToken ?? "";
    } while (page);
    return out;
  }

  source(file: { id: string; size: number }, signal?: AbortSignal, priority: "auto" | "high" = "auto"): ByteSource {
    const url = `${API}/${encodeURIComponent(file.id)}?alt=media`;
    return {
      size: file.size,
      read: (position, length) => this.request(url, { from: position, length: Math.min(length, file.size - position) }, signal, priority),
    };
  }

  /** Une requête, avec nouveaux essais sur les pannes réseau et les erreurs passagères de Google. */
  private async request(url: string, range?: { from: number; length: number }, signal?: AbortSignal, priority: "auto" | "high" = "auto"): Promise<Uint8Array> {
    const t0 = this.net.now();
    for (let n = 1; ; n++) {
      try {
        return await this.once(url, range, signal, priority);
      } catch (e) {
        if (signal?.aborted || !(e instanceof DriveError) || e.kind !== "network") throw e;
        const wait = Math.min(250 * 2 ** (n - 1), 4_000);
        if (this.net.now() - t0 + wait > GIVE_UP_MS) throw e;
        this.retries++;
        this.net.log(`réseau : essai ${n} raté (${e.message}), nouvel essai dans ${wait} ms`);
        await this.net.sleep(wait);
        signal?.throwIfAborted();
      }
    }
  }

  private async once(url: string, range?: { from: number; length: number }, signal?: AbortSignal, priority: "auto" | "high" = "auto"): Promise<Uint8Array> {
    const ctl = new AbortController(), stop = () => ctl.abort();
    signal?.throwIfAborted();
    signal?.addEventListener("abort", stop);
    let phase = "connexion";
    let timer = setTimeout(stop, HEADERS_MS);
    if (this.active++ === 0) this.busySince = this.net.now();
    try {
      const headers: Record<string, string> = { Authorization: `Bearer ${this.token()}` };
      if (range) headers.Range = `bytes=${range.from}-${range.from + range.length - 1}`;
      const r = await this.net.fetch(url, { headers, signal: ctl.signal, cache: "no-store", priority });
      clearTimeout(timer);
      phase = "lecture";
      timer = setTimeout(stop, BODY_MS);
      const body = new Uint8Array(await r.arrayBuffer());
      if (!r.ok) throw failure(r.status, new TextDecoder().decode(body.subarray(0, 4096)));
      if (range && (r.status !== 206 || body.length !== range.length)) throw new DriveError("network", `plage incomplète (${r.status}, ${body.length}/${range.length} octets)`);
      this.bytes += body.length;
      return body;
    } catch (e) {
      if (e instanceof DriveError) throw e;
      signal?.throwIfAborted();
      throw new DriveError("network", ctl.signal.aborted ? `${phase} trop longue` : `${phase} impossible`);
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener("abort", stop);
      if (--this.active === 0) this.busyMs += this.net.now() - this.busySince;
    }
  }
}

/** Pistes FLAC, avec les noms de Light : VF, son japonais de la télévision. */
export type FlacId = "fr_vf" | "jp_broadcast_tv";
const JAPAN = ["jp", "jap", "japanese", "japonais", "broadcast", "r2j"], FRANCE = ["fr", "vf", "french", "francais"], CHANNELS = ["fuji", "hkb", "tv", "ishikawa", "tokai", "nbs"];
/** VF gardée à côté de sa version calée sur le disque : jamais proposée. */
const UNTIMED = /non[\s_.-]*recal/i;
/** Piste d'un FLAC d'après son nom (= `TrackRules.classifyTrack`) : les marques japonaises d'abord, une JP TV porte aussi le nom de l'équipe de la VF. */
function trackOf(name: string): FlacId | null {
  const words = new Set(name.toLowerCase().split(/[^a-z0-9]+/)), has = (list: string[]) => list.some((w) => words.has(w));
  return has(["movie", "film"]) || UNTIMED.test(name) ? null
    : has(JAPAN) ? "jp_broadcast_tv" : has(FRANCE) || (words.has("dragon") && words.has("box")) ? "fr_vf" : has(CHANNELS) ? "jp_broadcast_tv" : null;
}
/**
 * Série, épisode et piste d'un FLAC d'après son nom. null : autre série (son dossier ne dit rien : « DBZ » ou « DBGT » est exigé),
 * film ou inconnu.
 */
export function flacOf(name: string): { episode: number; id: FlacId; gt: boolean } | null {
  const gt = ownedByGt(name), n = gt ? gtEpisodeOf(name) ?? 0 : Number(/^DBZ[ _-]*0*(\d{1,3})(?!\d)/i.exec(name)?.[1] ?? 0), id = trackOf(name);
  return id && n >= 1 && n <= (gt ? 64 : 291) ? { episode: n, id, gt } : null;
}

function failure(status: number, body: string): DriveError {
  if (status === 401) return new DriveError("auth", "accès Google expiré");
  if (status === 404) return new DriveError("missing", "fichier introuvable sur Drive");
  if (QUOTA.test(body)) return new DriveError("quota", "limite de téléchargement de Google Drive atteinte pour ce fichier : réessayer plus tard");
  if (status === 429 || status >= 500) return new DriveError("network", `erreur ${status} de Google`);
  if (status === 403) return new DriveError("auth", "Google refuse l'accès (autorisation de lecture de Drive non accordée ?)");
  return new DriveError("other", `erreur ${status} de Google`);
}
