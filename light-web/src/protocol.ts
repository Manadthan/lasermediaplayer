/** FEAT-070 — messages entre la page et le fil de lecture. */
import type { Cd } from "./core/cd.ts";
import type { DriveKind, FlacId, IsoFile } from "./core/drive.ts";
import type { Seen } from "./core/fields.ts";
import type { Field, SoundBlock } from "./core/decoder.ts";
import type { Episode } from "./core/disc.ts";
import type { Cue, Lang } from "./core/subtitles.ts";
import type { SpuImage, SpuPacket } from "./core/spu.ts";
import type { MenuButton } from "./core/menu.ts";
import type { DvdSubtitle, Sound, TrackId } from "./core/tracks.ts";
import type { PackInfo } from "./core/packs.ts";
import type { Steps } from "./core/timemap.ts";

/**
 * Épisode ou titre du disque ; [flacs] : ses pistes FLAC et leurs paliers ([film] : la VF se tait là où elle manque) ; [sounds] : celles du DVD ; [aspect] : largeur / hauteur de l'image.
 * [subtitles] : SRT de Drive ; [dvdSubtitles] : ceux du DVD, leur [palette], et le nombre de [lines] de son image. */
export interface Playable extends Episode { flacs: Partial<Record<FlacId, { file: IsoFile; steps: Steps; film?: boolean }>>; sounds: Sound[]; aspect: number; subtitles: Partial<Record<Lang, IsoFile>>; dvdSubtitles: DvdSubtitle[]; palette: number[]; lines: number }

/** Dossiers de Drive choisis (FEAT-084) ; [path] : où il est, pour l'afficher. */
export interface Root { id: string; name: string; path: string }
export interface Roots { dvd: Root; cd: Root | null }

export type ToWorker =
  | { type: "token"; token: string }
  | { type: "list"; roots: Roots }
  | { type: "open"; file: IsoFile; kept: boolean }                                // kept : sans Drive, les seuls épisodes gardés sur l'appareil
  | { type: "keep"; file: IsoFile; disc: PackInfo["disc"]; episode: Playable }
  | { type: "pack"; act: "resume" | "stop" | "remove"; key: string }
  | { type: "hold"; on: boolean }                                                 // lecteur ouvert ou page cachée : pas de téléchargement
  | { type: "image"; file: IsoFile; side: number }
  | { type: "play"; run: number; episode: Playable; track: TrackId; from: number } // from : instant de l'image
  | { type: "subtitles"; title: number; files: Partial<Record<Lang, IsoFile>> }
  | { type: "heard"; run: number; sample: number }                                // le son en est là : décoder la suite
  | { type: "menu"; run: number }                                                 // menu du DVD ouvert (FEAT-088)
  | ({ type: "menu-act"; run: number } & ({ act: "press"; button: number } | { act: "root" } | { act: "pause"; on: boolean } | { act: "heard"; zero: number | null }))      // zero : heure (epoch, ms) où s'entend l'échantillon 0
  | { type: "menu-back"; buffer: ArrayBuffer }                                    // image du menu dessinée
  | { type: "stop" }
  | { type: "recycle"; buffer: ArrayBuffer };

/** [pts] : instant du FLAC où montrer l'image (90 kHz) ; [quant] : ses quantificateurs suivent les plans dans [buffer] ; [seen] : mesures de cette image et de celles décodées avant elle sans être montrées. */
export interface Frame { buffer: ArrayBuffer; width: number; height: number; pts: number; duration: number; bt709: boolean; field: Field; quant?: boolean; seen?: Seen[] }
export interface Progress {
  /** Avance reçue mais pas encore décodée, en secondes de vidéo ; tout est-il reçu ? */
  ahead: number; complete: boolean;
  bytes: number; activeMs: number; retries: number; decodeErrors: number; soundErrors: number; memory: number;
}
export type FromWorker =
  | { type: "ready" }
  | { type: "isos"; files: IsoFile[]; images: IsoFile[]; folders: [id: string, path: string][] }
  | { type: "cds"; cds: Cd[] }
  | { type: "listed" }                                                              // « list » finie, réussie ou non
  | { type: "image"; id: string; side: number; blob: Blob | null }
  | { type: "disc"; name: string; id: string; label: string; episodes: Playable[]; kept: boolean; menu: boolean }
  | { type: "packs"; packs: PackInfo[]; free: number | null }
  | { type: "unkept"; message: string }                                           // téléchargement refusé d'avance
  | { type: "subtitles"; title: number; lang: Lang; cues: Cue[] | null }           // null : illisible
  | { type: "start"; run: number; duration: number; aspect: number; chapters: number[]; detail: string } // chapters : débuts (90 kHz)
  | { type: "sound"; run: number; block: SoundBlock }
  | { type: "sound-end"; run: number }
  | { type: "spu"; run: number; packet: SpuPacket }
  | { type: "frame"; run: number; frame: Frame; decodeMs: number }
  | { type: "progress"; run: number; progress: Progress }
  | { type: "end"; run: number }
  | { type: "menu-image"; run: number; buffer: ArrayBuffer; width: number; height: number; aspect: number }
  | { type: "menu-drawing"; run: number; image: SpuImage | null }                 // boutons du DVD, celui en cours en surbrillance
  | { type: "menu-buttons"; run: number; buttons: MenuButton[] }
  | { type: "menu-title"; run: number; title: number; from: number | null }       // titre de la liste ; from : chapitre choisi (90 kHz), sinon la reprise
  | { type: "menu-sound"; run: number; block: SoundBlock | null }                // musique du menu (FEAT-089) ; null : oublier celle qui attend
  | { type: "menu-error"; run: number; kind: DriveKind | "content"; message: string }
  | { type: "error"; run: number | null; kind: DriveKind | "content"; message: string; track?: TrackId }   // track : la piste en cause
  | { type: "log"; line: string };

/** Vers le fil audio, et retour : l'échantillon [sample] tombe sur l'image de son [frame]. */
export type ToSound = { run: number } & ({ type: "reset"; sample: number; speed: number } | { type: "speed"; speed: number } | { type: "block"; block: SoundBlock } | { type: "end" } | { type: "drop" } | { type: "play" } | { type: "pause" });
export interface FromSound { run: number; frame: number; sample: number; playing: boolean; starved: boolean; speed: number }
