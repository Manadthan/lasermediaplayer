/** FEAT-070 — messages entre la page et le fil de lecture. */
import type { DriveKind, IsoFile } from "./core/drive.ts";
import type { Episode } from "./core/disc.ts";

export type ToWorker =
  | { type: "token"; token: string }
  | { type: "list" }
  | { type: "open"; file: IsoFile }
  | { type: "play"; run: number; episode: Episode; from: number }
  | { type: "stop" }
  | { type: "recycle"; buffer: ArrayBuffer };

export interface Frame { buffer: ArrayBuffer; width: number; height: number; pts: number; duration: number; bt709: boolean }
export interface Progress {
  /** Avance reçue mais pas encore décodée, en secondes de vidéo ; tout est-il reçu ? */
  ahead: number; complete: boolean;
  bytes: number; activeMs: number; retries: number; decodeErrors: number; memory: number;
}
export type FromWorker =
  | { type: "ready" }
  | { type: "isos"; files: IsoFile[] }
  | { type: "disc"; label: string; volume: number; episodes: Episode[] }
  | { type: "start"; run: number; duration: number; aspect: number; seekMs: number; seekReads: number }
  | { type: "frame"; run: number; frame: Frame; decodeMs: number }
  | { type: "progress"; run: number; progress: Progress }
  | { type: "end"; run: number }
  | { type: "error"; run: number | null; kind: DriveKind | "content"; message: string }
  | { type: "log"; line: string };
