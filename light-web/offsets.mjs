// FEAT-070 — décalages VF du catalogue de Plus, par épisode, sans les noms de fichiers : { "103": [[0, -30], [170150, -37], …] } (ms).
import { readFileSync, writeFileSync } from "node:fs";
const [, , from, to] = process.argv, out = {};
for (const disc of JSON.parse(readFileSync(from, "utf8")).discs)
  for (const e of disc.episodes)
    for (const t of e.external_audio_tracks ?? [])
      if (t.id === "fr_vf") {
        if ((t.rate_factor ?? 1) !== 1) throw new Error(`ép. ${e.episode} : rate_factor non pris en charge`);
        out[e.episode] = [[0, t.offset_ms ?? 0], ...(t.segment_offsets ?? []).map((s) => [s.from_video_ms, s.offset_ms]).sort((a, b) => a[0] - b[0])];
      }
writeFileSync(to, JSON.stringify(out));
