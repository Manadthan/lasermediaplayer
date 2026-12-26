/** FEAT-076 — images des disques : lues sur Drive hors lecture, réduites, gardées dans le navigateur. Tourne dans le fil de lecture. */
import type { Drive, IsoFile } from "./core/drive.ts";

const CACHE = "lmp-images", keyOf = (f: IsoFile, side: number) => new URL(`image/${encodeURIComponent(f.id)}?${new URLSearchParams({ v: f.md5 ?? f.modified ?? "", s: String(side) })}`, location.href).href;
export type Done = (f: IsoFile, side: number, image: Blob | null) => void;

/** File des images demandées, deux à la fois ; [busy] : une lecture est en cours, les images attendent. */
export class Images {
  private wanted: { f: IsoFile; side: number }[] = [];
  private active = 0;
  private drive: Drive; private busy: () => boolean; private done: Done; private log: (line: string) => void;
  constructor(drive: Drive, busy: () => boolean, done: Done, log: (line: string) => void) { this.drive = drive; this.busy = busy; this.done = done; this.log = log; }

  ask(f: IsoFile, side: number) { this.wanted.push({ f, side }); this.pump(); }
  pump() {
    while (this.active < 2 && this.wanted.length && !this.busy()) {
      const { f, side } = this.wanted.shift()!; this.active++;
      this.get(f, side).catch((e) => { this.log(`image illisible : ${(e as Error).message}`); return null; }).then((b) => { this.active--; this.done(f, side, b); this.pump(); });
    }
  }
  private async get(f: IsoFile, side: number): Promise<Blob> {
    const key = keyOf(f, side), store = await caches.open(CACHE).catch(() => null), kept = await store?.match(key).catch(() => undefined);
    if (kept) return kept.blob();
    const whole = await createImageBitmap(new Blob([(await this.drive.source(f).read(0, f.size)) as BlobPart]));
    const k = Math.min(1, side / Math.max(whole.width, whole.height)), canvas = new OffscreenCanvas(Math.max(1, Math.round(whole.width * k)), Math.max(1, Math.round(whole.height * k))), g = canvas.getContext("2d")!;
    g.imageSmoothingQuality = "high"; g.drawImage(whole, 0, 0, canvas.width, canvas.height); whole.close();
    // un disque détouré garde son fond transparent
    const out = await canvas.convertToBlob(/\.png$/i.test(f.name) ? { type: "image/png" } : { type: "image/jpeg", quality: 0.85 });
    await store?.put(key, new Response(out)).catch(() => {});
    return out;
  }
  /** Oublie les images de fichiers qui ne sont plus sur Drive, ou remplacés. */
  async tidy(all: IsoFile[]) {
    const known = new Set(all.map((f) => keyOf(f, 0).replace(/s=0$/, ""))), store = await caches.open(CACHE);
    for (const r of await store.keys()) if (!known.has(r.url.replace(/s=\d+$/, ""))) await store.delete(r);
  }
}
export const forgetImages = () => caches.delete(CACHE);
