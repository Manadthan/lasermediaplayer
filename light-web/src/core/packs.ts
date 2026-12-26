/**
 * FEAT-086 — épisodes gardés sur l'appareil. Une copie = un fichier de données, où les morceaux s'ajoutent dans l'ordre d'arrivée, et un journal :
 * l'en-tête (JSON) puis le n° de chaque morceau écrit. Une coupure ne perd que le morceau en cours ; une fin de journal tronquée est ignorée.
 */
import { DiscError, SECTOR, type ByteSource } from "./bytes.ts";
import { Disc } from "./disc.ts";
import { DriveError, type IsoFile } from "./drive.ts";
import { Timeline } from "./timeline.ts";
import type { Playable } from "../protocol.ts";

export interface Writer { write(data: Uint8Array, at: number): void; truncate(size: number): void; flush(): void; close(): void }
export interface Disk { list(): Promise<string[]>; size(name: string): Promise<number>; read(name: string, at?: number, length?: number): Promise<Uint8Array>; open(name: string): Promise<Writer>; remove(name: string): Promise<void>; /** Octets libres ; null : inconnu. */ free(): Promise<number | null> }

interface Piece { file: string; pos: number; len: number }
interface Head { format: 1; key: string; file: IsoFile; disc: { name: string; id: string; label: string }; episode: Playable; sizes: Record<string, number>; plan: Piece[] }
export type PackState = "done" | "partial" | "active" | "waiting";
/** Ce que la page en montre. */
export interface PackInfo { key: string; file: IsoFile; disc: Head["disc"]; episode: Playable; got: number; total: number; state: PackState; error?: string }
interface Pack { head: Head; total: number; at: Map<number, number>; got: number; valid: number; state: PackState; error?: string }

/** Morceau demandé à Drive ; demandes simultanées ; place à laisser libre. */
const PIECE = 4 * 1024 * 1024, PARALLEL = 4, MARGIN = 200e6;
export const keyOf = (file: { id: string }, episode: { title: number }) => `${file.id}.${episode.title}`;
const DATA = ".bin", LOG = ".log", text = new TextEncoder();
const total = (plan: Piece[]) => plan.reduce((a, p) => a + p.len, 0);

/** Journal relu ; null : en-tête illisible. */
function parse(raw: Uint8Array, stored: number): Pack | null {
  const lines = new TextDecoder().decode(raw).split("\n"); let head: Head;
  try { head = JSON.parse(lines[0]!) as Head; if (head.format !== 1 || !Array.isArray(head.plan) || lines.length < 2) return null; } catch { return null; }
  const p: Pack = { head, total: total(head.plan), at: new Map(), got: 0, valid: text.encode(lines[0]!).length + 1, state: "partial" };
  for (const l of lines.slice(1, -1)) {                                                          // la dernière ligne n'est pas finie, ou vide
    const k = Number(l), piece = /^\d+$/.test(l) ? head.plan[k] : undefined;
    if (!piece || p.at.has(k) || p.got + piece.len > stored) break;
    p.at.set(k, p.got); p.got += piece.len; p.valid += l.length + 1;
  }
  if (p.at.size === head.plan.length) p.state = "done";
  return p;
}

export class Packs {
  private all = new Map<string, Pack>(); private queue: string[] = []; private current: { key: string; ctl: AbortController } | null = null; private paused = false;
  private disk: Disk; private drive: (file: { id: string; size: number }, signal?: AbortSignal) => ByteSource; private changed: () => void; private log: (line: string) => void;
  constructor(disk: Disk, drive: Packs["drive"], changed: () => void, log: (line: string) => void) { this.disk = disk; this.drive = drive; this.changed = changed; this.log = log; }

  async load() {
    const names = await this.disk.list();
    for (const name of names) if (name.endsWith(LOG)) {
      const key = name.slice(0, -LOG.length), stored = names.includes(key + DATA) ? await this.disk.size(key + DATA) : 0;
      const p = parse(await this.disk.read(name), stored);
      if (p) this.all.set(key, p); else await this.erase(key);
    }
    for (const name of names) if (name.endsWith(DATA) && !this.all.has(name.slice(0, -DATA.length))) await this.disk.remove(name).catch(() => {});        // données sans journal : place perdue
    if (this.all.size) this.log(`hors ligne : ${[...this.all.values()].filter((p) => p.state === "done").length} épisodes gardés sur ${this.all.size}`);
    this.changed();
  }
  private async erase(key: string) { for (const end of [LOG, DATA]) await this.disk.remove(key + end).catch(() => {}); }

  list(): PackInfo[] { return [...this.all.values()].map((p) => ({ key: p.head.key, file: p.head.file, disc: p.head.disc, episode: p.head.episode, got: p.got, total: p.total, state: p.state, ...(p.error ? { error: p.error } : {}) })); }
  /** Épisodes entiers gardés de cet ISO, dans l'ordre du disque. */
  of(file: { id: string }) { return [...this.all.values()].filter((p) => p.state === "done" && p.head.file.id === file.id).map((p) => p.head).sort((a, b) => a.episode.title - b.episode.title); }

  /** [file] lu dans les copies entières, sinon par [drive]. */
  over(file: { id: string; size: number }, drive: ByteSource): ByteSource {
    return { size: file.size, read: async (pos, len) => (await this.local(file, pos, len)) ?? drive.read(pos, len) };
  }
  private async local(file: { id: string; size: number }, pos: number, len: number): Promise<Uint8Array | null> {
    for (const p of this.all.values()) {
      if (p.state !== "done" || p.head.sizes[file.id] !== file.size) continue;
      const parts: [at: number, length: number][] = [];
      for (let o = pos; o < pos + len; ) {                                                       // le morceau qui va le plus loin à partir de là
        let best = -1, end = o;
        p.head.plan.forEach((x, k) => { if (x.file === file.id && x.pos <= o && x.pos + x.len > end) { best = k; end = x.pos + x.len; } });
        if (best < 0) { parts.length = 0; break; }
        end = Math.min(end, pos + len); parts.push([p.at.get(best)! + o - p.head.plan[best]!.pos, end - o]); o = end;
      }
      if (!parts.length) continue;
      try {
        const got = await Promise.all(parts.map(([at, n]) => this.disk.read(p.head.key + DATA, at, n)));
        if (got.some((b, i) => b.length !== parts[i]![1])) throw new Error("copie tronquée");
        if (got.length === 1) return got[0]!;
        const out = new Uint8Array(len); let o = 0; for (const b of got) { out.set(b, o); o += b.length; } return out;
      } catch (e) { this.log(`ERREUR hors ligne : copie illisible (${(e as Error).message})`); }
    }
    return null;
  }

  // ---------------------------------------------------------------- Téléchargement

  /** Garde [episode] ; ce qu'il faut pour ouvrir le disque est relevé en l'ouvrant. */
  async add(file: IsoFile, disc: Head["disc"], episode: Playable) {
    const key = keyOf(file, episode), old = this.all.get(key);
    if (old && old.head.sizes[file.id] === file.size) return this.resume(key);
    if (old) await this.remove(key);                                                             // remplacé sur Drive
    const iso = this.drive(file), seen: { pos: number; data: Uint8Array }[] = [];
    const spy: ByteSource = { size: file.size, read: async (pos, len) => {
      const known = seen.find((s) => s.pos <= pos && s.pos + s.data.length >= pos + len); if (known) return known.data.subarray(pos - known.pos, pos - known.pos + len);
      const data = await iso.read(pos, len); seen.push({ pos, data }); return data;
    } };
    const d = await Disc.open(spy, file.name), timeline = await Timeline.build(await d.cells(episode), (s) => spy.read(s * SECTOR, SECTOR));
    const plan: Piece[] = seen.map((s) => ({ file: file.id, pos: s.pos, len: s.data.length })), sizes: Record<string, number> = { [file.id]: file.size };
    const cut = (id: string, pos: number, len: number) => { for (let o = 0; o < len; o += PIECE) plan.push({ file: id, pos: pos + o, len: Math.min(PIECE, len - o) }); };
    for (const [start, count] of timeline.runsFrom(0)) cut(file.id, start * SECTOR, count * SECTOR);
    for (const f of [...Object.values(episode.flacs).map((x) => x.file), ...Object.values(episode.subtitles)]) if (f.size > 0 && !(f.id in sizes)) { sizes[f.id] = f.size; cut(f.id, 0, f.size); }
    const need = total(plan), free = await this.disk.free(), go = (n: number) => `${(n / 1e9).toFixed(1).replace(".", ",")} Go`;
    if (free !== null && free < need + MARGIN) throw new DiscError(`Pas assez de place : il faut ${go(need + MARGIN)}, il reste ${go(free)}.`);
    if (this.all.has(key)) return;                                                               // demandé deux fois
    const head: Head = { format: 1, key, file, disc, episode, sizes, plan }, first = text.encode(`${JSON.stringify(head)}\n`);
    await this.erase(key);
    const data = await this.disk.open(key + DATA); let at = 0; try { for (const s of seen) { data.write(s.data, at); at += s.data.length; } data.flush(); } finally { data.close(); }
    const log = await this.disk.open(key + LOG); try { log.write(first, 0); log.write(text.encode(seen.map((_, k) => `${k}\n`).join("")), first.length); log.flush(); } finally { log.close(); }
    this.all.set(key, parse(await this.disk.read(key + LOG), at)!);
    this.log(`téléchargement : ${go(need)}`); this.resume(key);
  }
  resume(key: string) { const p = this.all.get(key); if (p?.state !== "partial") return; p.state = "waiting"; delete p.error; this.queue.push(key); this.changed(); this.pump(); }
  stop(key: string) {
    const p = this.all.get(key); if (!p || p.state === "done") return;
    this.queue = this.queue.filter((k) => k !== key); if (this.current?.key === key) this.current.ctl.abort(); p.state = "partial"; this.changed();
  }
  async remove(key: string) { const own = this.current?.key === key; this.stop(key); this.all.delete(key); this.changed(); if (own) await this.running; await this.erase(key); this.changed(); }
  /** Une lecture commence, ou finit : le réseau est pour le film. */
  pause(on: boolean) { if (this.paused === on) return; this.paused = on; if (on) this.current?.ctl.abort(); else this.pump(); }

  private running: Promise<void> = Promise.resolve();
  private pump() {
    if (this.paused || this.current || !this.queue.length) return;
    const key = this.queue[0]!, p = this.all.get(key)!, ctl = new AbortController(); this.current = { key, ctl }; p.state = "active"; this.changed();
    this.running = this.fetch(p, ctl.signal).then(() => { p.state = "done"; this.log("téléchargement fini"); }, (e: unknown) => {
      if (ctl.signal.aborted) { if (p.state === "active") p.state = "waiting"; return; }           // arrêté par une lecture : garde sa place ; à la main : déjà « partial »
      p.state = "partial"; p.error = e instanceof DriveError || e instanceof DiscError ? e.message : (e as Error).name === "QuotaExceededError" ? "plus de place sur l'appareil" : (e as Error).message; this.log(`ERREUR téléchargement : ${p.error}`);
    }).then(() => { this.current = null; if (p.state !== "waiting") this.queue = this.queue.filter((k) => k !== key); this.changed(); this.pump(); });
  }
  private async fetch(p: Pack, outer: AbortSignal) {
    const { head } = p, stop = new AbortController(), signal = stop.signal, quit = () => stop.abort(); outer.addEventListener("abort", quit); outer.throwIfAborted();
    const data = await this.disk.open(head.key + DATA);
    try {
      const log = await this.disk.open(head.key + LOG);
      try {
        data.truncate(p.got); log.truncate(p.valid);
        const left = head.plan.map((_, k) => k).filter((k) => !p.at.has(k));
        const line = async () => {
          for (let k = left.shift(); k !== undefined; k = left.shift()) {
            const x = head.plan[k]!, b = await this.drive({ id: x.file, size: head.sizes[x.file]! }, signal).read(x.pos, x.len), row = text.encode(`${k}\n`);
            signal.throwIfAborted();
            data.write(b, p.got); data.flush(); log.write(row, p.valid); log.flush();              // les données d'abord : le journal ne promet que ce qui est là
            p.at.set(k, p.got); p.got += b.length; p.valid += row.length; this.changed();
          }
        };
        const lines = Array.from({ length: PARALLEL }, line);
        try { await Promise.all(lines); } finally { quit(); await Promise.allSettled(lines); }
      } finally { log.close(); }
    } finally { data.close(); outer.removeEventListener("abort", quit); }
    outer.throwIfAborted();
  }
}
