/** FEAT-070 — réglages d'image de LMP Light (`LightImage.kt`) ; égalité vérifiée par `test/unit.test.ts`. */
export type Profile = "puriste" | "leger" | "film" | "anime90s" | "anime4k";
/** Ordre du menu « Filtre » ; celui des replis est [BELOW]. */
export const PROFILES: Profile[] = ["puriste", "leger", "film", "anime90s", "anime4k"];
export const LABELS: Record<Profile, string> = { puriste: "Puriste", leger: "Léger", film: "Film / série", anime90s: "Anime 90s", anime4k: "Anime4K" };
/** Filtre qui remplace celui que l'appareil ne tient pas, ou refuse. */
export const BELOW: Record<Profile, Profile | null> = { puriste: null, leger: "puriste", film: "leger", anime90s: "leger", anime4k: "anime90s" };
/** FEAT-098 — niveaux d'`Anime4K`, du plus beau au plus léger. FEAT-108 : `Film / série` a le premier et le dernier (sans agrandissement FSR). */
export type Level = "complet" | "moyen" | "allege";
export const LEVELS: Level[] = ["complet", "moyen", "allege"];
const LEVEL_LABELS: Record<Level, string> = { complet: "complet", moyen: "moyen", allege: "allégé" };
/** Filtre et, pour `Anime4K` et `Film / série`, son niveau : un cran. */
export interface Rung { profile: Profile; level: Level }
export const rungName = (r: Rung) => (r.profile === "anime4k" ? `${LABELS.anime4k} (${LEVEL_LABELS[r.level]})` : r.profile === "film" && r.level !== "complet" ? `${LABELS.film} allégé` : LABELS[r.profile]);
/** Cran d'en dessous, quand l'appareil ne suit pas ; null : plus rien à alléger. */
export function lower(r: Rung): Rung | null {
  if (r.profile === "film" && r.level === "complet") return { profile: "film", level: "allege" };
  const level = LEVELS[LEVELS.indexOf(r.level) + 1], profile = BELOW[r.profile];
  return r.profile === "anime4k" && level ? { profile: "anime4k", level } : profile ? { profile, level: "complet" } : null;
}
/** Niveau d'un filtre qu'on choisit : `Anime4K` part du niveau réglé ([wanted]), moyen par défaut. L'iPhone 13 est deux fois trop lent pour le complet. */
export const firstLevel = (p: Profile, wanted: Level): Level => (p === "anime4k" ? wanted : "complet");
/** Cran où commence un épisode : le choix gardé ; pour `Anime4K`, le complet s'il est réglé, sinon le cran [held] qui a tenu sur cet appareil, sinon le niveau réglé. */
export function firstRung(chosen: Profile, held: Rung | null, wanted: Level): Rung {
  const kept = chosen === "anime4k" && wanted !== "complet" && held && PROFILES.includes(held.profile) && LEVELS.includes(held.level);
  return kept ? held : { profile: chosen, level: firstLevel(chosen, wanted) };
}

export const ANIME_90S = {
  DEBLOCK_STRENGTH: 0.5, DEBAND_STRENGTH: 0.65, CHROMA_SHARPEN: 0.75, BLACK_LIFT: -0.01, GAMMA: 1.02, SATURATION: 1.04,
  OVERSCAN_X: 0.02, OVERSCAN_Y: 0.02, GRAIN_STRENGTH: 0.6, GRAIN_STRENGTH_INTERLACED: 0.7, GRAIN_AHEAD: 0.5, VERTICAL_SHARPEN: 1.7,
};
export const LEGER = { SHARPEN: 0.4, BLACK_LIFT: -0.01, GAMMA: 1.02, SATURATION: 1.03, OVERSCAN_X: 0.02, OVERSCAN_Y: 0.02, DITHER: 0 };
/** FEAT-108 — `Film / série` (`FilmFilterParams`) : netteté au complet, puis au cran allégé, qui n'a ni FSR ni netteté finale. */
export const FILM = { GRAIN_STRENGTH: 0.6, SHARPEN: 0.6, SHARPEN_RADIUS: 1, SHARPEN_OVER: 0.02, SHARPEN_ALONE: 1.7, FINISH_SHARPEN: 0.4, OVERSCAN_X: 0.02, OVERSCAN_Y: 0.02 };
/** « Avant / Après » : la poignée reste dans l'image (`SplitCompare`). */
export const splitAt = (x: number) => Math.min(0.95, Math.max(0.05, x));
/** Couleurs du DVD (SMPTE-C ou EBU) vers l'écran, par colonnes. */
export const GAMUT_NTSC = [0.9395, 0.0178, -0.0016, 0.0502, 0.9658, -0.0044, 0.0103, 0.0164, 1.006];
export const GAMUT_PAL = [1.044, 0, 0, -0.044, 1, 0.0118, 0, 0, 0.9882];
/** SMPTE : colonnes rognées de chaque côté d'une image de 720 (`LightSmpteCrop`). */
export const SIDE_COLUMNS = 6;

export const IDENTITY = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1];

/** Recadrage de la passe écran, par colonnes : rognage SMPTE, puis bords retirés par le profil (`RenderGeometry`). */
export function screenMatrix(profile: Profile, width: number, smpte = true): number[] {
  const f = smpte && width === 720 ? SIDE_COLUMNS / 720 : 0, of = profile === "puriste" ? null : profile === "leger" ? LEGER : profile === "film" ? FILM : ANIME_90S, ox = of?.OVERSCAN_X ?? 0, oy = of?.OVERSCAN_Y ?? 0;
  const kx = 1 - 2 * ox, ky = 1 - 2 * oy;
  return [kx * (1 - 2 * f), 0, 0, 0, 0, ky, 0, 0, 0, 0, 1, 0, kx * f + ox, oy, 0, 1];
}

/** FEAT-093 S1 — zone utile du FBO 2× réellement échantillonnée par la passe écran (`RenderGeometry.upscaleScissorRect`). */
export function upscaleScissorRect(sw: number, sh: number, smpte = true, marginPx = 4, profile: Profile = "anime90s"): [number, number, number, number] {
  const w2 = sw * 2, h2 = sh * 2;
  if (w2 <= 0 || h2 <= 0) return [0, 0, 0, 0];
  const m = screenMatrix(profile, sw, smpte);
  const uMin = m[12]!, uMax = m[0]! + uMin, vMin = m[13]!, vMax = m[5]! + vMin;
  const x0 = Math.max(0, Math.min(w2, Math.floor(uMin * w2) - marginPx));
  const x1 = Math.max(x0, Math.min(w2, Math.ceil(uMax * w2) + marginPx));
  const y0 = Math.max(0, Math.min(h2, Math.floor(vMin * h2) - marginPx));
  const y1 = Math.max(y0, Math.min(h2, Math.ceil(vMax * h2) + marginPx));
  return [x0, y0, x1 - x0, y1 - y0];
}
