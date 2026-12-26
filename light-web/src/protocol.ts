/** FEAT-070 — messages entre la page et le fil de lecture. */
import type { DriveKind, FlacId, IsoFile } from "./core/drive.ts";
import type { Field, SoundBlock } from "./core/decoder.ts";
import type { Episode } from "./core/disc.ts";
import type { Cue, Lang } from "./core/subtitles.ts";
import type { Steps } from "./core/timemap.ts";

/** Pistes : FLAC de Drive, son du DVD. */
export type TrackId = FlacId | "dvd";
export const FLACS = ["fr_vf", "jp_broadcast_tv"] as const;
/**
 * Épisode du disque ; [flacs] : ses pistes FLAC et leurs paliers ; [dvd] : sous-flux AC-3, null s'il manque ou que la page ne le lit pas.
 * [subtitles] : SRT de Drive ; [dvdSubtitles] : ceux que le DVD déclare. */
export interface Playable extends Episode { flacs: Partial<Record<FlacId, { file: IsoFile; steps: Steps }>>; dvd: number | null; subtitles: Partial<Record<Lang, IsoFile>>; dvdSubtitles: string[] }

export type ToWorker =
  | { type: "token"; token: string }
  | { type: "list" }
  | { type: "open"; file: IsoFile }
  | { type: "play"; run: number; episode: Playable; track: TrackId; from: number } // from : instant de l'image
  | { type: "subtitles"; episode: number; files: Partial<Record<Lang, IsoFile>> }
  | { type: "heard"; run: number; sample: number }                                // le son en est là : décoder la suite
  | { type: "stop" }
  | { type: "recycle"; buffer: ArrayBuffer };

/** [pts] : instant du FLAC où montrer l'image (90 kHz). */
export interface Frame { buffer: ArrayBuffer; width: number; height: number; pts: number; duration: number; bt709: boolean; field: Field }
export interface Progress {
  /** Avance reçue mais pas encore décodée, en secondes de vidéo ; tout est-il reçu ? */
  ahead: number; complete: boolean;
  bytes: number; activeMs: number; retries: number; decodeErrors: number; soundErrors: number; memory: number;
}
export type FromWorker =
  | { type: "ready" }
  | { type: "isos"; files: IsoFile[] }
  | { type: "disc"; label: string; volume: number; episodes: Playable[] }
  | { type: "subtitles"; episode: number; lang: Lang; cues: Cue[] | null }           // null : illisible
  | { type: "start"; run: number; duration: number; aspect: number; detail: string }
  | { type: "sound"; run: number; block: SoundBlock }
  | { type: "sound-end"; run: number }
  | { type: "frame"; run: number; frame: Frame; decodeMs: number }
  | { type: "progress"; run: number; progress: Progress }
  | { type: "end"; run: number }
  | { type: "error"; run: number | null; kind: DriveKind | "content"; message: string; track?: TrackId }   // track : la piste en cause
  | { type: "log"; line: string };

/** Vers le fil audio, et retour : l'échantillon [sample] tombe sur l'image de son [frame]. */
export type ToSound = { run: number } & ({ type: "reset"; sample: number } | { type: "block"; block: SoundBlock } | { type: "end" } | { type: "play" } | { type: "pause" });
export interface FromSound { run: number; frame: number; sample: number; playing: boolean; starved: boolean }
