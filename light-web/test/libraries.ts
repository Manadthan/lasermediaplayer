/** Bibliothèques inventées de test/library/, lues par library.test.ts et home.test.ts. */
import { readFileSync } from "node:fs";
import type { IsoFile } from "../src/core/drive.ts";

/** Fichiers d'une bibliothèque d'essai, dans l'ordre de Light ; dossiers désignés par leur chemin. */
export function load(name: string) {
  const all = readFileSync(new URL(`library/${name}`, import.meta.url), "utf8").split("\n").filter(Boolean).map((l) => l.split("\t")).map(([path, md5]): IsoFile => ({ id: path!, name: path!.split("/").at(-1)!, size: 1000, folder: path!.split("/").slice(0, -1).join("/"), md5 }));
  const bare = (f: IsoFile) => f.id.toLowerCase().replace(/\.[^.]*$/, ""), by = [...all].sort((a, b) => (bare(a) < bare(b) ? -1 : 1));
  return { isos: by.filter((f) => /\.iso$/i.test(f.name)), images: by.filter((f) => !/\.iso$/i.test(f.name)), folders: new Map(all.filter((f) => f.folder).map((f) => [f.folder!, f.folder!])) };
}
