/** FEAT-076 — accueil rangé, coffrets et images contre light-core (LIGHT_WEB_REFERENCE), sur des bibliothèques inventées (test/library/). */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import type { IsoFile } from "../src/core/drive.ts";
import { arrange, boxImage, coverIn, entries, keyOf, natural, search, titleOf } from "../src/core/library.ts";
import { Drive } from "../src/core/drive.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.library`, skip = existsSync(reference) ? false : "référence light-core absente";
/** Fichiers d'une bibliothèque d'essai, dans l'ordre de Light ; dossiers nommés d'après leur chemin. */
export function load(name: string) {
  const all = readFileSync(new URL(`library/${name}`, import.meta.url), "utf8").split("\n").filter(Boolean).map((l) => l.split("\t")).map(([path, md5]): IsoFile => ({ id: path!, name: path!.split("/").at(-1)!, size: 1000, folder: path!.split("/").slice(0, -1).join("/"), md5 }));
  const bare = (f: IsoFile) => f.id.toLowerCase().replace(/\.[^.]*$/, ""), by = [...all].sort((a, b) => (bare(a) < bare(b) ? -1 : 1));
  return { isos: by.filter((f) => /\.iso$/i.test(f.name)), images: by.filter((f) => !/\.iso$/i.test(f.name)), folders: new Map(all.filter((f) => f.folder).map((f) => [f.folder!, f.folder!.split("/").at(-1)!])) };
}

test("FEAT-076 A1 : séries, noms, ordre, coffrets et images = light-core", { skip }, () => {
  let lib = load("cas.txt"), series: ReturnType<typeof arrange> = [], s = -1, d = 0, count = 0, sets = 0, pictures = 0, where = "";
  const over = () => { if (s >= 0) assert.equal(s, series.length - 1, where); };
  for (const [k, ...v] of readFileSync(reference, "utf8").split("\n").filter(Boolean).map((l) => l.split("\t"))) {
    if (k === "library") { over(); where = v[0]!; lib = load(where); series = arrange(lib.isos, lib.images, lib.folders); s = -1; assert.equal(series.reduce((n, x) => n + x.discs.length, 0), lib.isos.length); continue; }
    if (k === "series") { const x = series[++s]!; d = 0; assert.deepEqual([x?.key, x?.name, entries(x).map((e) => e.discs.length).join(" ")], v, where); sets += entries(x).filter((e) => e.box).length; continue; }
    const x = series[s]!.discs[d++]!, image = (kind: "back" | "disk") => boxImage(lib.images, x.file, "", "", kind)?.id ?? ""; count++;
    assert.deepEqual([x.file.id, x.label, x.detail, x.box?.key ?? "", x.box?.name ?? "", String(x.box?.number ?? ""), x.cover?.md5 ?? "", image("back"), image("disk")], v, `${where} : ${x.file.id}`); if (x.cover) pictures++;
  }
  over(); console.log(`A1 : ${count} disques, ${sets} coffrets, ${pictures} jaquettes, comme Light`); assert.ok(count > 80 && sets >= 8);
});

test("FEAT-076 S1, S5, S7 : série lue en dernier d'abord, jaquette prêtée, recherche", () => {
  const { isos, images } = load("reelle.txt"), names = (played?: string) => arrange(isos, images, new Map(), (f) => (f.name === played ? 5 : 0)).map((s) => s.name);
  assert.equal(names("DSSD10374.iso")[0], "Dragon Ball, les films"); assert.equal(names("Un film seul.iso")[0], names()[0]); assert.equal(names("Un film seul.iso").at(-1), "Autres DVD");
  const all = arrange(isos, images), find = (q: string) => search(all, q).map((x) => x.disc.file.name);
  assert.deepEqual(find("105"), ["DRAGONBALL_Z_18.iso"].concat(find("105").filter((n) => n !== "DRAGONBALL_Z_18.iso"))); assert.deepEqual(find("mairie season_2"), ["MAIRIE_CITY_SEASON_2_DISC_1.iso", "MAIRIE_CITY_SEASON_2_DISC_2.iso"]); assert.deepEqual(find("BRONZE vol 3"), ["CHEVALIERS_DE_BRONZE_VOL_3.iso"]);
  assert.deepEqual(find("broly"), ["DSSD10375.iso"]); assert.deepEqual(find("mairie_city_season_1_disc_4"), ["MAIRIE_CITY_SEASON_1_DISC_4.iso"]); assert.deepEqual(find("zzz"), []); assert.equal(find("").length, isos.length);
  const gt = all.find((s) => s.name === "Dragon Ball GT")!, films = all.find((s) => /films/.test(s.name))!, other = all.at(-1)!;
  assert.equal(coverIn(gt, gt.discs[4]!)!.name, "DBGT_01.jpg"); assert.equal(coverIn(films, films.discs[7]!)!.name, "DSSD10371.JPG"); assert.equal(coverIn(other, { ...other.discs[0]!, cover: null }), null);
  // une image trop lourde ou d'un autre type n'est pas une jaquette
  assert.equal(arrange([isos[0]!], [{ id: "x", name: `${titleOf(isos[0]!)}.jpg`, size: 6e6 }, { id: "y", name: `${titleOf(isos[0]!)}.gif`, size: 10 }])[0]!.discs[0]!.cover, null);
  assert.ok(natural("disque 10", "disque 2") > 0); assert.equal(keyOf(" L’Épée_du.roi "), "l epee du roi");
});

test("FEAT-076 S8 : seules les images des dossiers d'ISO sont demandées à Google", async () => {
  const asked: string[] = [], drive = new Drive(() => "t", { now: () => 0, sleep: async () => {}, log: () => {}, fetch: (async (u: string) => { asked.push(decodeURIComponent(u.replace(/\+/g, " "))); return new Response(JSON.stringify(u.includes("?q=") ? { files: [{ id: "1", name: "a.JPG", size: "5", parents: ["D1"], md5Checksum: "m" }] } : { name: "Ma série" })); }) as typeof fetch });
  assert.deepEqual(await drive.listImages(["D1"]), [{ id: "1", name: "a.JPG", size: 5, modified: undefined, folder: "D1", md5: "m" }]); assert.equal(asked.length, 1); assert.match(asked[0]!, /'D1' in parents and mimeType contains 'image\/'/);
  assert.equal(await drive.folderName("D2"), "Ma série"); assert.match(asked[1]!, /\/D2\?fields=name$/); assert.deepEqual(await drive.listImages([]), []);
});
