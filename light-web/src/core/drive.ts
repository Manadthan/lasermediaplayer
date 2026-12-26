/** FEAT-070 — Google Drive en lecture seule : liste des ISO et lecture par plages. */
import type { ByteSource } from "./bytes.ts";
import { isCatalog } from "./catalog.ts";
import { gtEpisodeOf, ownedByGt } from "./series.ts";

export type DriveKind = "auth" | "quota" | "network" | "missing" | "other";
export class DriveError extends Error {
  readonly kind: DriveKind;
  constructor(kind: DriveKind, message: string) { super(message); this.kind = kind; }
}
/** Fichier de Drive ; [modified] : date de Drive, comparable telle quelle ; [folder] : son dossier ; [md5] : son contenu. */
export interface IsoFile { id: string; name: string; size: number; modified?: string; folder?: string; md5?: string }
interface Row { id: string; name: string; size?: string; modifiedTime?: string; parents?: string[]; md5Checksum?: string }
export interface Net { fetch: typeof fetch; sleep(ms: number): Promise<void>; now(): number; log(line: string): void }

const API = "https://www.googleapis.com/drive/v3/files";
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

  listIsos() { return this.list(".iso"); }

  listFlacs() { return this.list(".flac"); }

  async listSubtitles() { return (await Promise.all([this.list(".srt"), this.list(".vtt")])).flat(); }

  /** Catalogues de Drive (`*.catalog.json`), lus ; un même fichier rangé deux fois n'est lu qu'une fois. */
  async catalogs(): Promise<{ name: string; text: string }[]> {
    const files = (await this.list("catalog.json")).filter((f, i, all) => isCatalog(f.name) && f.size > 0 && f.size < 4e6 &&
      all.findIndex((x) => x.name === f.name && x.size === f.size) === i);
    return Promise.all(files.map(async (f) => ({ name: f.name, text: new TextDecoder().decode(await this.source(f).read(0, f.size)) })));
  }

  /** Images des seuls dossiers où il y a des ISO : les autres photos du Drive ne sont jamais listées. */
  async listImages(folders: string[]) { return (await Promise.all(folders.map((f) => this.query(`'${f.replace(/[\\']/g, "")}' in parents and mimeType contains 'image/'`, () => true)))).flat(); }
  async folderName(id: string): Promise<string> { return (JSON.parse(new TextDecoder().decode(await this.request(`${API}/${encodeURIComponent(id)}?fields=name`))) as { name: string }).name; }

  /** Dossiers des CD copiés (`CD/<dossier>/album.json`), avec leurs fichiers et le texte d'`album.json` (null : illisible). */
  async listCds(): Promise<{ id: string; name: string; files: IsoFile[]; json: string | null }[]> {
    const albums = (await this.list("album.json")).filter((f) => f.name === "album.json" && f.folder), parents = new Map<string, Promise<string>>();
    const about = async (id: string) => JSON.parse(new TextDecoder().decode(await this.request(`${API}/${encodeURIComponent(id)}?fields=name,parents`))) as { name: string; parents?: string[] };
    const parentName = (id: string) => { let p = parents.get(id); if (!p) parents.set(id, (p = about(id).then((x) => x.name))); return p; };
    const found = await Promise.all(albums.map(async (f) => {
      const folder = await about(f.folder!);
      if (!folder.parents?.[0] || (await parentName(folder.parents[0])) !== "CD") return [];
      const files = await this.query(`'${f.folder!.replace(/[\\']/g, "")}' in parents`, () => true);
      const json = f.size > 0 && f.size <= 1024 * 1024 ? await this.source(f).read(0, f.size).then((b) => new TextDecoder().decode(b), (e: unknown) => { if (e instanceof DriveError && e.kind === "auth") throw e; return null; }) : null;
      return [{ id: f.folder!, name: folder.name, files, json }];
    }));
    return found.flat().sort((a, b) => (a.name.toLowerCase() < b.name.toLowerCase() ? -1 : 1));
  }
  private list(extension: string) { return this.query(`name contains '${extension}'`, (name) => name.toLowerCase().endsWith(extension)); }
  private async query(what: string, keep: (name: string) => boolean): Promise<IsoFile[]> {
    const out: IsoFile[] = [];
    let page = "";
    do {
      const q = new URLSearchParams({
        q: `${what} and trashed = false and mimeType != 'application/vnd.google-apps.folder'`,
        pageSize: "1000", spaces: "drive", orderBy: "name", fields: "nextPageToken,files(id,name,size,modifiedTime,parents,md5Checksum)",
      });
      if (page) q.set("pageToken", page);
      const j = JSON.parse(new TextDecoder().decode(await this.request(`${API}?${q}`))) as { nextPageToken?: string; files: Row[] };
      for (const f of j.files) if (keep(f.name)) out.push({ id: f.id, name: f.name, size: Number(f.size ?? 0), modified: f.modifiedTime, folder: f.parents?.[0], md5: f.md5Checksum });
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
 * Série, épisode et piste d'un FLAC d'après son nom. null : autre série (Drive entier, sans dossier : « DBZ » ou « DBGT » est exigé),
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
