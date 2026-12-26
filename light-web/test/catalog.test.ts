/** FEAT-071 A4, FEAT-073 A1 — VF, JP TV et paliers trouvés par la page = light-core (`LIGHT_WEB_REFERENCE`.catalogs), sur des catalogues inventés. */
import assert from "node:assert/strict";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { test } from "node:test";
import { isCatalog, merge, voiceOf } from "../src/core/catalog.ts";
import { FLACS } from "../src/core/tracks.ts";
import { TimeMap } from "../src/core/timemap.ts";

const dir = new URL("./catalogs/", import.meta.url), text = (f: string) => readFileSync(new URL(f, dir), "utf8");
const lines = (f: string) => text(f).trimEnd().split("\n");
const flacs = lines("files.txt").map((name, i) => ({ id: String(i), name, size: 1 }));
const plus = { name: "", text: readFileSync(new URL("../build/offsets.json", import.meta.url), "utf8"), embedded: true };
const catalog = merge([...readdirSync(dir).filter(isCatalog).sort().map((name) => ({ name, text: text(name) })), plus]);
const answer = (from: typeof catalog, files: typeof flacs) => (l: string) => FLACS.map((track) => {
  const [id, label, volume, episode] = l.split("\t") as [string, string, string, string];
  const v = voiceOf(from, { id, label, volume: Number(volume) }, Number(episode), files, track);
  return `${l}\t${track}\t${v ? `${v.file.name}\t${v.catalog ? 1 : 0}\t${v.steps.map(([a, b]) => `${a}:${b}`).join(" ")}` : "aucune"}`;
});
const answers = lines("questions.tsv").flatMap(answer(catalog, flacs));
/** Catalogue de Plus seul, avec ses propres noms de fichiers (publics) : la page n'en a que l'empreinte. */
const own = JSON.parse(readFileSync(new URL("../../plus/src/main/assets/default_catalog.json", import.meta.url), "utf8")).discs as { volume_number: number; episodes: { episode: number; external_audio_tracks: { audio_file: string }[] }[] }[];
const ownFiles = own.flatMap((d) => d.episodes.flatMap((e) => e.external_audio_tracks.map((t) => ({ id: "", name: t.audio_file, size: 1 }))));
const ownAnswers = own.flatMap((d) => [...new Set(d.episodes.map((e) => e.episode))].flatMap((e) => answer(merge([plus]), ownFiles)(`\t\t${d.volume_number}\t${e}`)));

const reference = `${process.env.LIGHT_WEB_REFERENCE ?? ""}.catalogs`;
test("A4, A1 : VF, JP TV et paliers = light-core", { skip: existsSync(reference) ? false : "référence light-core absente" }, () => {
  assert.deepEqual([...answers, ...ownAnswers], readFileSync(reference, "utf8").trimEnd().split("\n"));
  console.log(`A4, A1 : ${answers.length / 2} épisodes d'essai et ${ownAnswers.length / 2} du catalogue de Plus : ${FLACS.map((t) => `${t} ${[...answers, ...ownAnswers].filter((a) => a.includes(`\t${t}\t`) && !a.endsWith("aucune")).length}`).join(", ")}`);
});

test("catalogues : fichiers fautifs écartés et dits, à instant égal le premier palier compte", () => {
  assert.equal(catalog.loaded, 4); assert.equal(catalog.errors.length, 3);
  assert.ok(!/ESSAI|NEUF/.test(catalog.errors.join()), "aucun nom dans le journal");
  const steps = answers[0]!.split("\t").at(-1)!;
  assert.equal(steps, "0:-10 100000:-40 200000:-52 790456:-28 900000:30");
  assert.equal(new TimeMap(steps.split(" ").map((s) => s.split(":").map(Number) as [number, number])).toSound(790_456 * 90), (790_456 - 28) * 90);
});
