/** FEAT-070 — messages entre la page et le fil de lecture. */
import type { DriveKind, IsoFile } from "./core/drive.ts";
import type { SoundBlock } from "./core/decoder.ts";
import type { Episode } from "./core/disc.ts";
import type { Steps } from "./core/timemap.ts";

/** Épisode du disque ; [sound] : paliers de sa VF, null si son FLAC n'est pas sur Drive. */
export interface Playable extends Episode { sound: Steps | null }

export type ToWorker =
  | { type: "token"; token: string }
  | { type: "list" }
  | { type: "open"; file: IsoFile }
  | { type: "play"; run: number; episode: Playable; from: number }                 // from : instant de l'image
  | { type: "heard"; run: number; sample: number }                                // le son en est là : décoder la suite
  | { type: "stop" }
  | { type: "recycle"; buffer: ArrayBuffer };

/** [pts] : instant du FLAC où montrer l'image (90 kHz). */
export interface Frame { buffer: ArrayBuffer; width: number; height: number; pts: number; duration: number; bt709: boolean }
export interface Progress {
  /** Avance reçue mais pas encore décodée, en secondes de vidéo ; tout est-il reçu ? */
  ahead: number; complete: boolean;
  bytes: number; activeMs: number; retries: number; decodeErrors: number; soundErrors: number; memory: number;
}
export type FromWorker =
  | { type: "ready" }
  | { type: "isos"; files: IsoFile[] }
  | { type: "disc"; label: string; volume: number; episodes: Playable[] }
  | { type: "start"; run: number; duration: number; aspect: number; detail: string }
  | { type: "sound"; run: number; block: SoundBlock }
  | { type: "sound-end"; run: number }
  | { type: "frame"; run: number; frame: Frame; decodeMs: number }
  | { type: "progress"; run: number; progress: Progress }
  | { type: "end"; run: number }
  | { type: "error"; run: number | null; kind: DriveKind | "content"; message: string }
  | { type: "log"; line: string };

/** Vers le fil audio, et retour : l'échantillon [sample] tombe sur l'image de son [frame]. */
export type ToSound = { run: number } & ({ type: "reset"; sample: number } | { type: "block"; block: SoundBlock } | { type: "end" } | { type: "play" } | { type: "pause" });
export interface FromSound { run: number; frame: number; sample: number; playing: boolean; starved: boolean }
