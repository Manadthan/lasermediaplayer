/** FEAT-072 A1, A2 — répliques et fichiers retenus par la page = light-core (`LIGHT_WEB_REFERENCE`.subtitles), sur des fichiers inventés. */
import assert from "node:assert/strict";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { declaredSubtitles } from "../src/core/disc.ts";
import { LANGS, parse, subtitlesOf, textAt } from "../src/core/subtitles.ts";

const dir = new URL("./subtitles/", import.meta.url), bytes = (f: string) => new Uint8Array(readFileSync(new URL(f, dir)));
const names = new TextDecoder().decode(bytes("names.txt")).trimEnd().split("\n"), reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.subtitles`;

test("A1, A2 : répliques, encodages, fichiers fautifs et choix du fichier = light-core", { skip: existsSync(reference) ? false : "référence light-core absente" }, () => {
  const mine: string[] = [];
  let cues = 0;
  for (const f of readdirSync(dir).filter((n) => /\.(srt|vtt)$/.test(n)).sort()) {
    const p = parse(bytes(f)); cues += p.cues.length;
    mine.push(`${f}\t${p.charset}\t${p.ignored}`, ...p.cues.map((c) => `${c.start}\t${c.end}\t${c.text.replaceAll("\n", "|")}`));
    mine.push(`à\t${Array.from({ length: 101 }, (_, i) => textAt(p.cues, i * 250).length).join(" ")}`);
  }
  const files = names.map((name) => ({ id: name, name, size: 1 }));
  for (let e = 1; e <= 291; e++) { const s = subtitlesOf({ kind: "dbz", number: e, title: 3 }, "DBZ_VOL_1.iso", files); for (const l of LANGS) if (s[l]) mine.push(`${e}\t${l}\t${s[l].name}`); }
  assert.deepEqual(mine, readFileSync(reference, "utf8").trimEnd().split("\n"));
  console.log(`A1 : ${cues} répliques ; A2 : ${mine.filter((l) => /^\d+\t(fr|en|ja)\t/.test(l)).length} fichiers retenus sur ${names.length}`);
});

test("même nom deux fois : le plus récent", () => {
  const f = (id: string, modified: string) => ({ id, name: "DBZ_103_FR.srt", size: 1, modified });
  for (const all of [[f("a", "2026-12-18T07:21:42.001Z"), f("b", "2026-12-18T08:16:56.635Z")], [f("b", "2026-12-18T08:16:56.635Z"), f("a", "2026-12-18T07:21:42.001Z")]])
    assert.equal(subtitlesOf({ kind: "dbz", number: 103, title: 3 }, "", all).fr!.id, "b");
});

test("S7 : sous-titres déclarés par l'IFO", () => {
  const b = new Uint8Array(0x400);
  assert.deepEqual(declaredSubtitles(b), []); assert.deepEqual(declaredSubtitles(b.subarray(0, 0x200)), []);
  b[0x255] = 3; b.set([1, 0, 0x66, 0x72], 0x256); b.set([0, 0, 0x65, 0x6e], 0x25c); b.set([1, 0, 0x65, 0x6e], 0x262);
  assert.deepEqual(declaredSubtitles(b), [{ stream: 32, lang: "fr" }, { stream: 33, lang: "" }, { stream: 34, lang: "en" }]);
});
