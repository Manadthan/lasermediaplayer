#version 300 es
precision highp float;

// =============================================================================
// yuv_render.frag — FEAT-030e : conversion YUV 4:2:0 -> RVB + désentrelacement
// GPU adaptatif au mouvement (1 image en sortie, Q2).
// - uDeinterlace == 0 (image progressive, S2) : 1 lecture Y/U/V, 0 calcul en plus.
// - uDeinterlace == 1 (champ haut gardé) / 2 (champ bas gardé) : les lignes du
//   champ gardé restent intactes ; sur les lignes de l'autre champ, détection de
//   peigne sur la luminance et mélange doux avec la moyenne verticale du champ gardé.
//   Zones fixes intactes -> pas de scintillement sur drapeaux mélangés (S5).
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uTexU;
uniform sampler2D uTexV;
uniform mat3 uColorMatrix;     // BT.601 ou BT.709 (plage limitée -> RVB)
uniform vec2 uSourceSize;      // (largeur, hauteur) de la source (ex. 720, 480)
uniform int uDeinterlace;      // 0 = aucun, 1 = champ haut, 2 = champ bas

in vec2 vTexCoord;
out vec4 fragColor;

vec3 yuvToRgb(float y, float u, float v) {
    vec3 yuv = vec3(y - (16.0 / 255.0), u - 0.5, v - 0.5);
    return clamp(uColorMatrix * yuv, 0.0, 1.0);
}

void main() {
    float y = texture(uTexY, vTexCoord).r;
    float u = texture(uTexU, vTexCoord).r;
    float v = texture(uTexV, vTexCoord).r;

    if (uDeinterlace != 0) {
        int line = int(floor(vTexCoord.y * uSourceSize.y));
        int keptParity = (uDeinterlace == 1) ? 0 : 1;
        if ((line & 1) != keptParity) {
            float dy = 1.0 / uSourceSize.y;
            vec2 tcUp = vec2(vTexCoord.x, clamp(vTexCoord.y - dy, 0.0, 1.0));
            vec2 tcDn = vec2(vTexCoord.x, clamp(vTexCoord.y + dy, 0.0, 1.0));
            float yUp = texture(uTexY, tcUp).r;
            float yDn = texture(uTexY, tcDn).r;
            // Métrique de peigne : écart au milieu vertical moins demi-gradient (nul sur les dégradés et contours lisses)
            float yAvg = 0.5 * (yUp + yDn);
            float comb = abs(y - yAvg) - 0.5 * abs(yUp - yDn);
            float w = smoothstep(0.02, 0.08, comb);
            if (w > 0.001) {
                float uAvg = 0.5 * (texture(uTexU, tcUp).r + texture(uTexU, tcDn).r);
                float vAvg = 0.5 * (texture(uTexV, tcUp).r + texture(uTexV, tcDn).r);
                y = mix(y, yAvg, w);
                u = mix(u, uAvg, w);
                v = mix(v, vAvg, w);
            }
        }
    }

    fragColor = vec4(yuvToRgb(y, u, v), 1.0);
}
