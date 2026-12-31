/** FEAT-076 — accueil rangé, coffrets et images contre light-core (LIGHT_WEB_REFERENCE), sur des bibliothèques inventées (test/library/). */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import type { IsoFile } from "../src/core/drive.ts";
import { arrange, boxImage, coverIn, entries, keyOf, natural, search, titleOf } from "../src/core/library.ts";
import { Drive } from "../src/core/drive.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.library`, skip = existsSync(reference) ? false : "référence light-core absente";
/** Fichiers d'une bibliothèque d'essai, dans l'ordre de Light ; dossiers désignés par leur chemin. */
export function load(name: string) {
  const all = readFileSync(new URL(`library/${name}`, import.meta.url), "utf8").split("\n").filter(Boolean).map((l) => l.split("\t")).map(([path, md5]): IsoFile => ({ id: path!, name: path!.split("/").at(-1)!, size: 1000, folder: path!.split("/").slice(0, -1).join("/"), md5 }));
  const bare = (f: IsoFile) => f.id.toLowerCase().replace(/\.[^.]*$/, ""), by = [...all].sort((a, b) => (bare(a) < bare(b) ? -1 : 1));
  return { isos: by.filter((f) => /\.iso$/i.test(f.name)), images: by.filter((f) => !/\.iso$/i.test(f.name)), folders: new Map(all.filter((f) => f.folder).map((f) => [f.folder!, f.folder!])) };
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

/** Faux Drive : [id, nom, parent, type, taille] ; répond aux seules questions que la page a le droit de poser. */
function fake(rows: [string, string, string, string?, number?][], pageSize = 1000) {
  const asked: string[] = [], FOLDER = "application/vnd.google-apps.folder";
  const drive = new Drive(() => "t", { now: () => 0, sleep: async () => {}, log: () => {}, fetch: (async (u: string) => {
    const url = new URL(u), q = url.searchParams.get("q"); asked.push(q ?? url.pathname.split("/").at(-1)!);
    if (q === null) return new Response(JSON.stringify({ name: rows.find((r) => r[0] === asked.at(-1))?.[1] ?? "Mon Drive" }));
    const parents = [...q.matchAll(/'([^']*)' in parents/g)].map((m) => m[1]), name = /name = '([^']*)'/.exec(q)?.[1]; assert.match(q, /trashed = false/); assert.ok(parents.length || name, q);
    const found = rows.filter((r) => (name === undefined ? parents.includes(r[2]) : r[1] === name) && (!q.includes("mimeType =") || r[3] === FOLDER)), from = Number(url.searchParams.get("pageToken") ?? 0);
    return new Response(JSON.stringify({ files: found.slice(from, from + pageSize).map(([id, name, parent, mimeType = "application/octet-stream", size = 5]) => ({ id, name, mimeType, size: String(size), parents: [parent] })), ...(from + pageSize < found.length ? { nextPageToken: String(from + pageSize) } : {}) }));
  }) as typeof fetch });
  return { drive, asked, FOLDER };
}
const D = "application/vnd.google-apps.folder";

test("FEAT-084 A2 : seuls le dossier choisi et ses sous-dossiers sont lus", async () => {
  const f = fake([["dvd", "DVD", "root", D], ["iso", "ISO", "dvd", D], ["s", "Ma série", "iso", D], ["cd", "CD", "dvd", D], ["photos", "Vacances", "root", D],
    ["1", "b.iso", "s"], ["2", "a.jpg", "s", "image/jpeg"], ["3", "A.ISO", "dvd"], ["4", "x.flac", "cd"], ["5", "prive.jpg", "photos", "image/jpeg"], ["6", "autre.iso", "root"], ["7", "c.iso", "iso"]], 2);
  const t = await f.drive.walk("dvd", "cd");
  assert.deepEqual(t.files.map((x) => [x.name, x.folder, x.picture ?? false]), [["A.ISO", "dvd", false], ["a.jpg", "s", true], ["b.iso", "s", false], ["c.iso", "iso", false]]);
  assert.deepEqual([...t.folders], [["iso", "ISO"], ["s", "Ma série"]]); assert.deepEqual([...t.paths], [["iso", "ISO"], ["s", "ISO/Ma série"]]); assert.equal(t.full, false); assert.ok(!f.asked.some((q) => /photos|'root'|'cd'|name/.test(q)), f.asked.join("\n"));
  // 45 dossiers : 3 demandes, pas 45 ; bornes de Light : 500 dossiers, 8 niveaux
  const wide = fake([...Array.from({ length: 45 }, (_, i): [string, string, string, string] => [`d${i}`, `D${i}`, "r", D]), ["z", "z.iso", "d44"]]); assert.deepEqual((await wide.drive.walk("r")).files.map((x) => x.id), ["z"]); assert.equal(wide.asked.length, 4);
  const many = await fake(Array.from({ length: 600 }, (_, i): [string, string, string, string] => [`d${i}`, `D${i}`, "r", D])).drive.walk("r"); assert.equal(many.full, true); assert.equal(many.folders.size, 499);
  const deep = await fake(Array.from({ length: 12 }, (_, i): [string, string, string, string] => [`d${i}`, `D${i}`, i ? `d${i - 1}` : "r", D])).drive.walk("r"); assert.equal(deep.folders.size, 8); assert.equal(deep.full, true);
});

test("FEAT-084 A2 : dossiers à choisir ; CD du seul dossier choisi", async () => {
  const f = fake([["a", "DVD", "m", D], ["m", "MEDIA", "root", D], ["b", "DVD", "root", D], ["c", "Dvd", "root", D], ["x", "film.iso", "root"], ["d1", "Artiste - Album", "cd", D], ["j", "album.json", "d1", undefined, 0], ["p", "01.flac", "d1"], ["v", "vide", "cd", D], ["k", "album.json", "cd"]]);
  assert.deepEqual(await f.drive.subfolders("root"), [{ id: "m", name: "MEDIA" }, { id: "b", name: "DVD" }, { id: "c", name: "Dvd" }]);
  assert.deepEqual(await f.drive.foldersNamed("DVD"), [{ id: "a", name: "DVD", parent: "MEDIA" }, { id: "b", name: "DVD", parent: "Mon Drive" }]);
  const cds = await f.drive.cds(await f.drive.walk("cd")); assert.deepEqual(cds.map((c) => [c.id, c.name, c.files.map((x) => x.name), c.json]), [["d1", "Artiste - Album", ["01.flac", "album.json"], null]]);
});

test("FEAT-084 A1 : un disque copié à côté rejoint le dossier de sa série", () => {
  const { isos, images, folders } = load("isoles.txt"), at = (kept = {}) => Object.fromEntries(arrange(isos, images, folders, () => 0, kept).map((s) => [s.name, s.discs.map((d) => titleOf(d.file))]));
  const s = at(); assert.deepEqual(s["Chevaliers - Collector"], ["Bonus", "CHEVALIERS_DE_BRONZE_HADES_VOL_1", "CHEVALIERS_DE_BRONZE_SANCTUAIRE_VOL_1", "CHEVALIERS_DE_BRONZE_SANCTUAIRE_VOL_2", "CHEVALIERS_DE_BRONZE_SANCTUAIRE_VOL_7"]);
  assert.deepEqual(s["Coffrets Z"], ["DRAGON_BOX_S1_D1", "DRAGON_BOX_S1_D2", "DRAGON_BOX_S1_D5"]); assert.equal(s["Dragon Box US"], undefined); assert.deepEqual(s["Tour"], ["TOUR_DE_GARDE_DISC_1", "TOUR_DE_GARDE_DISC_3"]); assert.deepEqual(s["Courts"], ["Film 1", "Film 3"]);
  // deux dossiers possibles, ou un dossier où tout est mélangé : le disque garde sa série automatique
  assert.deepEqual(s["Dragon Ball GT"], ["DBGT_03"]); assert.deepEqual(s["Mélange"], ["DBZ_VOL_19", "MAIRIE_CITY_SEASON_1_DISC_1"]); assert.deepEqual(s["Mairie City"], ["MAIRIE_CITY_SEASON_2_DISC_1"]); assert.deepEqual(s["Dragon Ball Z"], ["DRAGONBALL_Z_18"]);
});

test("FEAT-087 A1 : série/coffret/ sur Drive ; un « / » dans un nom ne fait pas deux dossiers", async () => {
  const { isos, images, folders } = load("niveaux.txt"), all = arrange(isos, images, folders), boxes = (name: string) => entries(all.find((s) => s.name === name)!).map((e) => `${e.box?.name ?? e.discs[0]!.label} ${e.discs.map((d) => d.box?.number ?? "-").join(" ")}`);
  assert.deepEqual(boxes("Dragon Box (Japan)"), ["Dragon Box GT 1 2 3 12", "Dragon Box The Movies 1 2", "Livret -"]);
  assert.deepEqual(boxes("Dragon Box (North America)"), ["Dragon Box 1 1 2", "Dragon Box 10 1 2 5", "Coffret 3, disque 1 -"]);
  assert.deepEqual(boxes("Volumes"), ["Lot 18 21"]); assert.deepEqual(boxes("Mairie City").slice(0, 1), ["Intégrale 1 2 3 4"]);
  assert.equal(entries(all.find((s) => s.name === "Mairie City")!).length, 3);
  const t = await fake([["a", "Films/Séries", "r", D], ["b", "AC/DC", "a", D], ["1", "x.iso", "b"]]).drive.walk("r"); assert.deepEqual([...t.paths], [["a", "Films∕Séries"], ["b", "Films∕Séries/AC∕DC"]]);
  assert.deepEqual(arrange(t.files, [], t.paths).map((s) => s.name), ["Films∕Séries"]);
});

test("FEAT-109 A5 : sans rang choisi, les coffrets d'un dossier suivent le numéro porté par leurs disques", () => {
  const { isos, images, folders } = load("numeros.txt"), all = arrange(isos, images, folders);
  const order = (name: string) => [...new Set(all.find((s) => s.name === name)!.discs.map((d) => d.file.id.split("/")[1]!))];
  assert.deepEqual(order("Coffrets Z"), ["Dragon Box One", "Dragon Box Two", "Dragon Box Three", "Dragon Box Seven"]);
  assert.deepEqual(order("Chevaliers"), ["Pégase", "Dragon", "Cygne", "CHEVALIERS_FILM.iso"]);                       // disque hors dossier : à la fin
  assert.deepEqual(order("Sans numéro"), ["Alpha", "Zoulou"]); assert.deepEqual(order("Doublons"), ["Alpha", "Milieu", "Zoulou"]); // un numéro manque ou se répète : ordre des dossiers
});
