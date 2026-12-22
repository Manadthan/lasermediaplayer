#version 300 es
precision mediump float;

// =============================================================================
// yuv_render.frag — FEAT-030e / FEAT-036 S3 : conversion YUV 4:2:0 -> RVB +
// désentrelacement GPU ELA 3 directions (champ gardé intact, champ opposé
// reconstruit sur centres de texels exacts sans fuite bilinéaire GL_LINEAR).
// - uDeinterlace == 0 (image progressive, S2) : 1 lecture Y/U/V, 0 calcul en plus.
// - uDeinterlace == 1 (champ haut gardé) / 2 (champ bas gardé) : les lignes de
//   luminance du champ gardé sont lues sur leur centre exact ; celles de l'autre
//   champ sont reconstruites par ELA 3 directions (verticale + diagonales ±1 px).
//   FEAT-044 S3 : en 4:2:0 entrelacé, une ligne de couleur sur deux appartient à
//   chaque champ ; seules celles du champ gardé sont lues, interpolées à la
//   hauteur de la ligne affichée -> aucune couleur de l'autre instant.
// FEAT-045 S1 / S2 — 2e programme, même fichier compilé avec `#define HISTORY` : l'image
//   d'avant (uPrev*) dit quelles zones sont fixes. Les mêmes trames sont comparées entre
//   elles (haute avec haute, basse avec basse) ; si aucune n'a changé, les deux trames
//   sont affichées ensemble (tout le détail), sinon la zone est reconstruite comme
//   ci-dessus. L'image d'avant ne sert qu'à décider : rien d'elle n'est affiché.
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uTexU;
uniform sampler2D uTexV;
uniform highp mat3 uColorMatrix; // BT.601 ou BT.709 (plage limitée -> RVB)
uniform highp vec2 uSourceSize;  // (largeur, hauteur) de la source (ex. 720, 480 ou 720, 576)
uniform int uDeinterlace;        // 0 = aucun, 1 = champ haut, 2 = champ bas

#ifdef HISTORY
uniform sampler2D uPrevY;
uniform sampler2D uPrevU;
uniform sampler2D uPrevV;
uniform sampler2D uMotion;         // yuv_motion.frag et ses mipmaps
// Écart (0 à 1) sous lequel une zone est fixe, et au-dessus duquel elle est mobile ; mélange progressif entre les deux
const float LUMA_STILL = 3.0 / 255.0;
const float LUMA_MOVED = 8.0 / 255.0;
const float CHROMA_STILL = 2.0 / 255.0;
const float CHROMA_MOVED = 5.0 / 255.0;
// Zone d'environ 32 pixels : part du relief qui a changé
const float ZONE_LOD = 2.0;
const float ZONE_STILL = 0.45;
const float ZONE_MOVED = 0.75;
#endif

in highp vec2 vTexCoord;
out vec4 fragColor;

vec3 yuvToRgb(highp float y, highp float u, highp float v) {
    highp vec3 yuv = vec3(y - (16.0 / 255.0), u - 0.5, v - 0.5);
    return clamp(uColorMatrix * yuv, 0.0, 1.0);
}

// Couleur de la ligne de luminance `line`, d'après les seules lignes de couleur de parité `parity`.
// La ligne de couleur c est à la hauteur 2c + 0,5 (en lignes de luminance), quel que soit son champ.
highp vec2 fieldChroma(highp float x, int line, int parity) {
    highp float chromaLines = floor(uSourceSize.y * 0.5);
    highp float p = float(parity);
    highp float last = floor((chromaLines - 1.0 - p) * 0.5);
    highp float k = clamp(((float(line) - 0.5) * 0.5 - p) * 0.5, 0.0, last);
    highp float k0 = floor(k);
    highp vec2 a = vec2(x, (2.0 * k0 + p + 0.5) / chromaLines);
    highp vec2 b = vec2(x, (2.0 * min(k0 + 1.0, last) + p + 0.5) / chromaLines);
    highp float w = k - k0;
    return vec2(mix(texture(uTexU, a).r, texture(uTexU, b).r, w), mix(texture(uTexV, a).r, texture(uTexV, b).r, w));
}

#ifdef HISTORY
// Changement de la ligne de luminance à la hauteur `py`, autour de `x` : deux paires de pixels voisins (moins de bruit)
float lumaChange(vec2 cur, highp float x, highp float py, highp float dx) {
    vec2 prev = vec2(texture(uPrevY, vec2(x - 0.5 * dx, py)).r, texture(uPrevY, vec2(x + 0.5 * dx, py)).r);
    vec2 d = abs(cur - prev);
    return max(d.x, d.y);
}

// Couleur des deux trames ensemble (rg) et part mobile (b) : les deux lignes de couleur voisines, une par trame
highp vec3 frameChroma(highp float x, highp float py) {
    highp float chromaLines = floor(uSourceSize.y * 0.5);
    highp float k = clamp(py * chromaLines - 0.5, 0.0, chromaLines - 1.0);
    highp float k0 = floor(k);
    highp vec2 a = vec2(x, (k0 + 0.5) / chromaLines);
    highp vec2 b = vec2(x, (min(k0 + 1.0, chromaLines - 1.0) + 0.5) / chromaLines);
    vec4 cur = vec4(texture(uTexU, a).r, texture(uTexV, a).r, texture(uTexU, b).r, texture(uTexV, b).r);
    vec4 prev = vec4(texture(uPrevU, a).r, texture(uPrevV, a).r, texture(uPrevU, b).r, texture(uPrevV, b).r);
    vec4 d = abs(cur - prev);
    return vec3(mix(cur.xy, cur.zw, k - k0), smoothstep(CHROMA_STILL, CHROMA_MOVED, max(max(d.x, d.y), max(d.z, d.w))));
}
#endif

void main() {
    highp float y;
    highp float u;
    highp float v;

    if (uDeinterlace == 0) {
        y = texture(uTexY, vTexCoord).r;
        u = texture(uTexU, vTexCoord).r;
        v = texture(uTexV, vTexCoord).r;
    } else {
#ifdef HISTORY
        vec2 zone = textureLod(uMotion, vTexCoord, ZONE_LOD).rg;
        float zoneMoved = smoothstep(ZONE_STILL, ZONE_MOVED, zone.r / max(zone.g, 0.004));
#endif
        highp float dx = 1.0 / uSourceSize.x;
        highp float dy = 1.0 / uSourceSize.y;
        int line = int(floor(vTexCoord.y * uSourceSize.y));
        int keptParity = (uDeinterlace == 1) ? 0 : 1;

        if ((line & 1) == keptParity) {
            // Centre de texel exact du champ gardé : évite tout mélange GL_LINEAR avec l'autre trame
            highp vec2 tcKept = vec2(vTexCoord.x, clamp((float(line) + 0.5) * dy, 0.0, 1.0));
            y = texture(uTexY, tcKept).r;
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
            if (d1 < d0 && d1 <= d2) {
                yEla = 0.5 * (yUR + yDL);
            } else if (d2 < d0 && d2 < d1) {
                yEla = 0.5 * (yUL + yDR);
            }

            y = yEla;
#ifdef HISTORY
            if (zoneMoved < 1.0) {                                       // zone mobile : lectures inutiles
            highp float yPos = (float(line) + 0.5) * dy;
            vec2 mid = vec2(texture(uTexY, vec2(vTexCoord.x - 0.5 * dx, yPos)).r, texture(uTexY, vec2(vTexCoord.x + 0.5 * dx, yPos)).r);
            float change = lumaChange(mid, vTexCoord.x, yPos, dx);
            change = max(change, lumaChange(0.5 * vec2(yUL + yUp, yUp + yUR), vTexCoord.x, yUpPos, dx));
            change = max(change, lumaChange(0.5 * vec2(yDL + yDn, yDn + yDR), vTexCoord.x, yDnPos, dx));
            y = mix(texture(uTexY, vec2(vTexCoord.x, yPos)).r, yEla,
                    max(zoneMoved, smoothstep(LUMA_STILL, LUMA_MOVED, change)));
            }
#endif
        }
#ifdef HISTORY
        highp vec3 both = vec3(0.0, 0.0, 1.0);
        if (zoneMoved < 1.0) both = frameChroma(vTexCoord.x, (float(line) + 0.5) * dy);
        float colorMoved = max(zoneMoved, both.z);
        highp vec2 uv = both.xy;
        if (colorMoved > 0.0) uv = mix(uv, fieldChroma(vTexCoord.x, line, keptParity), colorMoved);
#else
        highp vec2 uv = fieldChroma(vTexCoord.x, line, keptParity);
#endif
        u = uv.x;
        v = uv.y;
    }

    fragColor = vec4(yuvToRgb(y, u, v), 1.0);
}
