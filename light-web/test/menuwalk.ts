/** FEAT-088 A1 — parcours des menus d'un disque, bouton par bouton ; le même que `DvdMenuReferenceTest` de Light, qui en écrit le relevé. */
import { crc32 } from "node:zlib";
import type { ByteSource } from "../src/core/bytes.ts";
import { Demuxer } from "../src/core/demux.ts";
import { decodeSpu, highlight, SpuAssembler } from "../src/core/spu.ts";
import { EVENT, MenuReader, type Navigator } from "../src/core/menu.ts";

/** Secteurs lus au plus pour atteindre un menu, puis dans ce menu ; événements au plus sans secteur ; chemins au plus. */
const REACH = 12_000, LINGER = 500, EMPTY = 500, PATHS = 40, DEPTH = 3;
/** Une ligne par chemin : « 3.1 M 0 1[…] … crc dessin » (menu ; dessin : ses points, bouton courant en surbrillance) ou « 3.1.2 T titre chapitre crc ». */
export async function walk(nav: Navigator, source: ByteSource): Promise<string[]> {
  const out: string[] = [], seen = new Set<string>(), queue: number[][] = [[]];
  while (queue.length && out.length < PATHS) {
    const path = queue.shift()!, reader = new MenuReader(source, new AbortController().signal);
    if (!(await nav.open(reader))) { out.push("illisible"); break; }
    let crc = 0, jumped = false, end = "", drawing = "-";
    const run = async (rootIfNone: boolean): Promise<string> => {
      for (let blocks = 0, empty = 0; blocks < REACH && empty < EMPTY;) {
        const e = await nav.next(), s = nav.state;
        crc = crc32(Buffer.of(e), crc);
        if (e === EVENT.block || e === EVENT.nav) { if (e === EVENT.block) crc = crc32(nav.sector, crc); blocks++; empty = 0; } else empty++;
        if (e < 0 || e === EVENT.stop) return "S";
        const look = e === EVENT.nav || e === EVENT.highlight || e === EVENT.still, buttons = look ? nav.buttons : [];
        if (rootIfNone && !jumped && look && !buttons.length) { jumped = await nav.root(); continue; }
        if (s.inTitle && s.title > 0) { if (rootIfNone && !jumped) { jumped = await nav.root(); continue; } return `T ${s.title} ${s.chapter}`; }
        if (buttons.length && e !== EVENT.highlight) return `M ${s.button} ${buttons.map((b) => `${b.id}[${b.x1},${b.y1},${b.x2},${b.y2}]`).join(" ")}`;
        if (e === EVENT.still) nav.skipStill();
      }
      return "…";
    };
    end = await run(true);
    for (const b of path) { if (!end.startsWith("M")) break; end = (await nav.activate(b)) ? await run(false) : `refusé ${b}`; }
    if (end.startsWith("M")) {
      // le menu lui-même : son image, son dessin, jusqu'à l'image fixe
      crc = 0;
      const button = nav.buttons.find((b) => b.id === Math.max(1, nav.state.button)), demux = new Demuxer({ cellAt: () => 0, cells: [{ offset: 0 }] }, () => {}, undefined, new SpuAssembler((p) => {
        if (p.stream !== 0x20 || drawing !== "-") return;
        const image = decodeSpu(p.data, nav.palette); if (image) { const h = highlight(image, button, nav.palette); drawing = `${h.x},${h.y},${h.width},${h.height}:${crc32(h.pixels).toString(16)}`; }
      }));
      demux.resync(); demux.feed(0, nav.sector, 0);
      for (let i = 0; i < LINGER; i++) { const e = await nav.next(); crc = crc32(Buffer.of(e), crc); if (e === EVENT.block) { crc = crc32(nav.sector, crc); demux.feed(0, nav.sector, 0); } else if (e === EVENT.still || e < 0 || e === EVENT.stop) break; }
      const key = end.slice(2) + crc; if (path.length < DEPTH && !seen.has(key)) { seen.add(key); for (const b of end.matchAll(/(\d+)\[/g)) queue.push([...path, Number(b[1])]); }
    }
    out.push(`${path.join(".") || "-"} ${end} ${(crc >>> 0).toString(16)} ${drawing}`);
    nav.close();
  }
  return out;
}
