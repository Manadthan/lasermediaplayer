// FEAT-070 à FEAT-073 — catalogue de Plus réduit à ses VF et JP TV, noms de fichiers remplacés par leur empreinte : le dernier des catalogues fusionnés par la page.
import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
const print = (name) => "md5:" + createHash("md5").update(name.split("/").at(-1).toLowerCase()).digest("hex");
const [, , from, to] = process.argv, c = JSON.parse(readFileSync(from, "utf8"));
writeFileSync(to, JSON.stringify({ schema_version: c.schema_version, discs: c.discs.map((d) => ({
  disc_id: d.disc_id, volume_id: d.volume_id, volume_number: d.volume_number, layout: d.layout,
  episodes: d.episodes.map((e) => ({ episode: e.episode, dvd_title: e.dvd_title,
    external_audio_tracks: (e.external_audio_tracks ?? []).filter((t) => t.id === "fr_vf" || t.id === "jp_broadcast_tv").map(({ id, audio_file, offset_ms, rate_factor, segment_offsets }) =>
      ({ id, label: "", lang: "", audio_file: print(audio_file), offset_ms, rate_factor, segment_offsets })) })),
})) }));
