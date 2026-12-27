/** FEAT-086 — copies rangées dans la mémoire privée du navigateur (OPFS), hors de portée des autres sites. Dans le fil de lecture seulement. */
import type { Disk, Writer } from "./core/packs.ts";

interface Handle { read(b: Uint8Array, o: { at: number }): number; write(b: Uint8Array, o: { at: number }): number; truncate(n: number): void; flush(): void; close(): void }
const folder = async () => (await navigator.storage.getDirectory()).getDirectoryHandle("episodes", { create: true });
const file = async (name: string) => (await (await folder()).getFileHandle(name)).getFile();

export const disk: Disk = {
  async list() { const out: string[] = []; for await (const name of (await folder() as unknown as { keys(): AsyncIterable<string> }).keys()) out.push(name); return out; },
  async size(name) { return (await file(name)).size; },
  async read(name, at = 0, length) { const f = await file(name); return new Uint8Array(await f.slice(at, length === undefined ? f.size : at + length).arrayBuffer()); },
  async open(name): Promise<Writer> {
    const h = await (await (await folder()).getFileHandle(name, { create: true }) as unknown as { createSyncAccessHandle(): Promise<Handle> }).createSyncAccessHandle()
      .catch((e: Error) => { throw new Error(e.name === "NoModificationAllowedError" ? "téléchargement déjà ouvert dans un autre onglet" : e.message); });
    return {
      write(data, at) { for (let o = 0; o < data.length; ) { const n = h.write(data.subarray(o), { at: at + o }); if (!n) throw new DOMException("disque plein", "QuotaExceededError"); o += n; } },
      truncate: (n) => h.truncate(n), flush: () => h.flush(), close: () => h.close(),
    };
  },
  async remove(name) { await (await folder()).removeEntry(name).catch((e: Error) => { if (e.name !== "NotFoundError") throw e; }); },
  async free() { const { quota, usage } = await navigator.storage.estimate(); return quota === undefined || usage === undefined ? null : quota - usage; },
};
