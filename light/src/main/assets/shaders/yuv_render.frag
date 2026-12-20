#version 300 es
precision mediump float;

// =============================================================================
// yuv_render.frag — FEAT-030e / FEAT-036 S3 : conversion YUV 4:2:0 -> RVB +
// désentrelacement GPU adaptatif au mouvement avec ELA léger (3 directions).
// - uDeinterlace == 0 (image progressive, S2) : 1 lecture Y/U/V, 0 calcul en plus.
// - uDeinterlace == 1 (champ haut gardé) / 2 (champ bas gardé) : les lignes du
//   champ gardé restent intactes ; sur les lignes de l'autre champ, détection de
//   peigne sur la luminance et interpolation ELA 3 directions (verticale + deux
//   diagonales ±1 px) pour réduire les escaliers sur les traits inclinés.
//   Zones fixes intactes -> pas de scintillement sur drapeaux mélangés (S5).
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uTexU;
uniform sampler2D uTexV;
uniform highp mat3 uColorMatrix; // BT.601 ou BT.709 (plage limitée -> RVB)
uniform highp vec2 uSourceSize;  // (largeur, hauteur) de la source (ex. 720, 480)
uniform int uDeinterlace;        // 0 = aucun, 1 = champ haut, 2 = champ bas

in highp vec2 vTexCoord;
out vec4 fragColor;

vec3 yuvToRgb(highp float y, highp float u, highp float v) {
    highp vec3 yuv = vec3(y - (16.0 / 255.0), u - 0.5, v - 0.5);
    return clamp(uColorMatrix * yuv, 0.0, 1.0);
}

void main() {
    highp float y = texture(uTexY, vTexCoord).r;
    highp float u = texture(uTexU, vTexCoord).r;
    highp float v = texture(uTexV, vTexCoord).r;

    if (uDeinterlace != 0) {
        int line = int(floor(vTexCoord.y * uSourceSize.y));
        int keptParity = (uDeinterlace == 1) ? 0 : 1;
        if ((line & 1) != keptParity) {
            highp float dx = 1.0 / uSourceSize.x;
            highp float dy = 1.0 / uSourceSize.y;
            highp vec2 tcUp = vec2(vTexCoord.x, clamp(vTexCoord.y - dy, 0.0, 1.0));
            highp vec2 tcDn = vec2(vTexCoord.x, clamp(vTexCoord.y + dy, 0.0, 1.0));
            float yUp = texture(uTexY, tcUp).r;
            float yDn = texture(uTexY, tcDn).r;
            // Métrique de peigne verticale : nulle sur les dégradés et contours fixes
            float yAvgV = 0.5 * (yUp + yDn);
            float d0 = abs(yUp - yDn);
            float combV = abs(float(y) - yAvgV) - 0.5 * d0;

            // FEAT-036 S3 — ELA léger 3 directions : verticale (d0) vs diagonales ±1 px (d1, d2)
            highp vec2 tcUR = vec2(clamp(vTexCoord.x + dx, 0.0, 1.0), tcUp.y);
            highp vec2 tcDL = vec2(clamp(vTexCoord.x - dx, 0.0, 1.0), tcDn.y);
            highp vec2 tcUL = vec2(clamp(vTexCoord.x - dx, 0.0, 1.0), tcUp.y);
            highp vec2 tcDR = vec2(clamp(vTexCoord.x + dx, 0.0, 1.0), tcDn.y);

            float yUR = texture(uTexY, tcUR).r;
            float yDL = texture(uTexY, tcDL).r;
            float yUL = texture(uTexY, tcUL).r;
            float yDR = texture(uTexY, tcDR).r;

            float d1Raw = abs(yUR - yDL);
            float d2Raw = abs(yUL - yDR);
            // Léger biais vertical (+0.02) pour éviter les faux positifs diagonaux dans les zones bruitées
            float d1 = d1Raw + 0.02;
            float d2 = d2Raw + 0.02;

            float yEla = yAvgV;
            float dBest = d0;
            highp vec2 bestA = tcUp;
            highp vec2 bestB = tcDn;
            if (d1 < d0 && d1 <= d2) {
                yEla = 0.5 * (yUR + yDL);
                dBest = d1Raw;
                bestA = tcUR;
                bestB = tcDL;
            } else if (d2 < d0 && d2 < d1) {
                yEla = 0.5 * (yUL + yDR);
                dBest = d2Raw;
                bestA = tcUL;
                bestB = tcDR;
            }

            float combEla = abs(float(y) - yEla) - 0.5 * dBest;
            float comb = max(combV, combEla);
            float w = smoothstep(0.02, 0.08, comb);
            if (w > 0.001) {
                float uAvg = 0.5 * (texture(uTexU, bestA).r + texture(uTexU, bestB).r);
                float vAvg = 0.5 * (texture(uTexV, bestA).r + texture(uTexV, bestB).r);
                y = mix(float(y), yEla, w);
                u = mix(float(u), uAvg, w);
                v = mix(float(v), vAvg, w);
            }
        }
    }

    fragColor = vec4(yuvToRgb(y, u, v), 1.0);
}
