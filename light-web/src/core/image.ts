/** FEAT-070 — réglages d'image de LMP Light (`LightImage.kt`) ; égalité vérifiée par `test/unit.test.ts`. */
export type Profile = "puriste" | "anime90s";
export const LABELS: Record<Profile, string> = { puriste: "Puriste", anime90s: "Anime 90s" };

export const ANIME_90S = {
  DEBLOCK_STRENGTH: 0.5, DEBAND_STRENGTH: 0.65, CHROMA_SHARPEN: 0.75, BLACK_LIFT: -0.01, GAMMA: 1.02, SATURATION: 1.04,
  OVERSCAN_X: 0.02, OVERSCAN_Y: 0.02,
};
/** Couleurs du DVD (SMPTE-C ou EBU) vers l'écran, par colonnes. */
export const GAMUT_NTSC = [0.9395, 0.0178, -0.0016, 0.0502, 0.9658, -0.0044, 0.0103, 0.0164, 1.006];
export const GAMUT_PAL = [1.044, 0, 0, -0.044, 1, 0.0118, 0, 0, 0.9882];
/** SMPTE : colonnes rognées de chaque côté d'une image de 720 (`LightSmpteCrop`). */
export const SIDE_COLUMNS = 6;

export const IDENTITY = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1];

/** Recadrage de la passe écran, par colonnes : rognage SMPTE, puis bords retirés par le profil (`RenderGeometry`). */
export function screenMatrix(profile: Profile, width: number): number[] {
  const f = width === 720 ? SIDE_COLUMNS / 720 : 0, [ox, oy] = profile === "anime90s" ? [ANIME_90S.OVERSCAN_X, ANIME_90S.OVERSCAN_Y] : [0, 0];
  const kx = 1 - 2 * ox, ky = 1 - 2 * oy;
  return [kx * (1 - 2 * f), 0, 0, 0, 0, ky, 0, 0, 0, 0, 1, 0, kx * f + ox, oy, 0, 1];
}
