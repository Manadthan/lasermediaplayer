/** FEAT-082 A1 — rangement à la main = `SeriesStore`, `BoxStore` et `SeriesShelf`, après chaque choix de test/order/choix.txt. */
import assert from "node:assert/strict";
import { existsSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { cdOf, shelf } from "../src/core/cd.ts";
import { Choices, suggest, type Kept, type Naming } from "../src/core/choices.ts";
import { arrange, keyOf } from "../src/core/library.ts";
import type { IsoFile } from "../src/core/drive.ts";

const reference = `${process.env.LIGHT_WEB_REFERENCE}.order`;
function load(name: string) {
  const all = readFileSync(new URL(`library/${name}`, import.meta.url), "utf8").split("\n").filter(Boolean).map((l) => l.split("\t")).map(([path, md5]): IsoFile => ({ id: path!, name: path!.split("/").at(-1)!, size: 1000, md5: md5 || undefined, folder: path!.includes("/") ? path!.slice(0, path!.lastIndexOf("/")) : undefined }));
  const bare = (f: IsoFile) => f.id.toLowerCase().replace(/\.[^.]*$/, ""), by = [...all].sort((a, b) => (bare(a) < bare(b) ? -1 : 1));
  return { isos: by.filter((f) => /\.iso$/i.test(f.name)), images: by.filter((f) => !/\.iso$/i.test(f.name)), folders: new Map(all.filter((f) => f.folder).map((f) => [f.folder!, f.folder!.split("/").at(-1)!])) };
}
test("FEAT-082 A1 : séries, noms, coffrets et choix gardés = light-core", { skip: existsSync(reference) ? false : "référence absente" }, () => {
  let lib = load("cas.txt"), kept: Kept = {}, count = 0; const expected = readFileSync(reference, "utf8").replace(/\n$/, "").split(/\n(?=choix\t)/);
  readFileSync(new URL("order/choix.txt", import.meta.url), "utf8").split("\n").filter(Boolean).forEach((line, i) => {
    const o = line.split("\t"); if (o[0] === "L") { lib = load(o[1]!); kept = {}; }
    const home = () => arrange(lib.isos, lib.images, lib.folders, () => 0, kept), c = new Choices(kept, keyOf), series = (key: string) => home().find((s) => s.key === key)!;
    ({ L: () => {}, rename: () => c.rename(series(o[1]!), o[2]!, o[3] as Naming), reset: () => c.reset(series(o[1]!)), move: () => c.move(o[1]!, o[2] === "-" ? null : o[2]!), separate: () => c.separate("box_disc|", o[1]!.split(" ")), clear: () => c.clear("box_disc|", o[1]!.split(" ")),
      pair: () => c.pair("box_disc|", o[1]!, Number(o[2]), o[3]!, Number(o[4])), join: () => c.join("box_disc|", o[1]!, o[2]!, Number(o[3])) } as Record<string, () => void>)[o[0]!]!();
    const now = home(), out = [`choix\t${line.replaceAll("\t", "|")}`, ...Object.keys(kept).sort().map((k) => `garde\t${k}\t${kept[k]}`), ...now.flatMap((s) => [`series\t${s.key}\t${s.name}\t${s.naming}`, ...s.discs.map((d) => ["disc", d.file.id, d.label, d.detail, d.box?.key ?? "", d.box?.name ?? "", d.box?.number ?? ""].join("\t"))])];
    assert.deepEqual(out, expected[i]!.split("\n"), line); assert.equal(now.reduce((n, s) => n + s.discs.length, 0), lib.isos.length, "aucun disque perdu"); count++;
  });
  console.log(`A1 : ${count} choix, comme Light`);
});
test("FEAT-082 A1 : CD séparés, regroupés ; numéro proposé", () => {
  const cds = ["A (Disque 1)", "A (Disque 2)", "B", "C"].map((n) => cdOf({ id: n, name: n, files: [] }, JSON.stringify({ id: n, title: n, tracks: [{ number: 1 }] }))), kept: Kept = {}, c = new Choices(kept, keyOf), cases = () => shelf(cds, kept).map((e) => (e.discs ? e.discs.map((d) => `${d.number}:${d.cd.id}`).join("+") : e.cd.id));
  assert.deepEqual(cases(), ["1:A (Disque 1)+2:A (Disque 2)", "B", "C"]); c.separate("box_cd|", ["A (Disque 1)", "A (Disque 2)"]); assert.deepEqual(cases(), ["A (Disque 1)", "A (Disque 2)", "B", "C"]);
  c.pair("box_cd|", "C", 1, "B", 2); assert.deepEqual(cases(), ["A (Disque 1)", "A (Disque 2)", "1:C+2:B"]); c.join("box_cd|", "A (Disque 1)", "m:B", 2); assert.deepEqual(cases(), ["A (Disque 1)", "A (Disque 2)", "B", "C"], "numéro pris deux fois : tous seuls, aucun perdu");
  assert.equal(suggest(3, [1, 2]), 3); assert.equal(suggest(2, [1, 2]), 3); assert.equal(suggest(null, []), 1);
});
