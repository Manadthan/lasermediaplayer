#version 300 es
precision mediump float;

// =============================================================================
// yuv_render.frag — FEAT-030e / FEAT-036 S3 : conversion YUV 4:2:0 -> RVB +
// désentrelacement GPU ELA 3 directions (champ gardé intact, champ opposé
// reconstruit sur centres de texels exacts sans fuite bilinéaire GL_LINEAR).
// - uDeinterlace == 0 (image progressive, S2) : 1 lecture Y/U/V, 0 calcul en plus.
// - uDeinterlace == 1 (champ haut gardé) / 2 (champ bas gardé) : les lignes du
//   champ gardé sont échantillonnées sur leur centre exact (zéro fuite de l'autre
//   trame même en rendu direct) ; les lignes de l'autre champ sont reconstruites
//   par interpolation ELA 3 directions (verticale + diagonales ±1 px) sur Y, U, V
//   -> élimination totale de l'effet de peigne (luma + chroma) en Puriste, Léger
//   et Anime 90s.
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uTexU;
uniform sampler2D uTexV;
uniform highp mat3 uColorMatrix; // BT.601 ou BT.709 (plage limitée -> RVB)
uniform highp vec2 uSourceSize;  // (largeur, hauteur) de la source (ex. 720, 480 ou 720, 576)
uniform int uDeinterlace;        // 0 = aucun, 1 = champ haut, 2 = champ bas

in highp vec2 vTexCoord;
out vec4 fragColor;

vec3 yuvToRgb(highp float y, highp float u, highp float v) {
    highp vec3 yuv = vec3(y - (16.0 / 255.0), u - 0.5, v - 0.5);
    return clamp(uColorMatrix * yuv, 0.0, 1.0);
}

void main() {
    highp float y;
    highp float u;
    highp float v;

    if (uDeinterlace == 0) {
        y = texture(uTexY, vTexCoord).r;
        u = texture(uTexU, vTexCoord).r;
        v = texture(uTexV, vTexCoord).r;
    } else {
        highp float dx = 1.0 / uSourceSize.x;
        highp float dy = 1.0 / uSourceSize.y;
        int line = int(floor(vTexCoord.y * uSourceSize.y));
        int keptParity = (uDeinterlace == 1) ? 0 : 1;

        if ((line & 1) == keptParity) {
            // Centre de texel exact du champ gardé : évite tout mélange GL_LINEAR avec l'autre trame
            highp vec2 tcKept = vec2(vTexCoord.x, clamp((float(line) + 0.5) * dy, 0.0, 1.0));
            y = texture(uTexY, tcKept).r;
            u = texture(uTexU, tcKept).r;
            v = texture(uTexV, tcKept).r;
        } else {
            // Centres exacts des deux lignes voisines appartenant au champ gardé
            highp float yUpPos = clamp((float(line - 1) + 0.5) * dy, 0.0, 1.0);
            highp float yDnPos = clamp((float(line + 1) + 0.5) * dy, 0.0, 1.0);
            highp vec2 tcUp = vec2(vTexCoord.x, yUpPos);
            highp vec2 tcDn = vec2(vTexCoord.x, yDnPos);
            highp vec2 tcUR = vec2(clamp(vTexCoord.x + dx, 0.0, 1.0), yUpPos);
            highp vec2 tcDL = vec2(clamp(vTexCoord.x - dx, 0.0, 1.0), yDnPos);
            highp vec2 tcUL = vec2(clamp(vTexCoord.x - dx, 0.0, 1.0), yUpPos);
            highp vec2 tcDR = vec2(clamp(vTexCoord.x + dx, 0.0, 1.0), yDnPos);

            float yUp = texture(uTexY, tcUp).r;
            float yDn = texture(uTexY, tcDn).r;
            float yUR = texture(uTexY, tcUR).r;
            float yDL = texture(uTexY, tcDL).r;
            float yUL = texture(uTexY, tcUL).r;
            float yDR = texture(uTexY, tcDR).r;

            // ELA 3 directions : verticale (d0) vs diagonales ±1 px (d1, d2) avec léger biais vertical anti-bruit
            float d0 = abs(yUp - yDn);
            float d1 = abs(yUR - yDL) + 0.02;
            float d2 = abs(yUL - yDR) + 0.02;

            float yEla = 0.5 * (yUp + yDn);
            highp vec2 bestA = tcUp;
            highp vec2 bestB = tcDn;
            if (d1 < d0 && d1 <= d2) {
                yEla = 0.5 * (yUR + yDL);
                bestA = tcUR;
                bestB = tcDL;
            } else if (d2 < d0 && d2 < d1) {
                yEla = 0.5 * (yUL + yDR);
                bestA = tcUL;
                bestB = tcDR;
            }

            y = yEla;
            u = 0.5 * (texture(uTexU, bestA).r + texture(uTexU, bestB).r);
            v = 0.5 * (texture(uTexV, bestA).r + texture(uTexV, bestB).r);
        }
    }

    fragColor = vec4(yuvToRgb(y, u, v), 1.0);
}
