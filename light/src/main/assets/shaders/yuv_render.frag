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
// FEAT-093 S1/S2/S3 :
// - uDeinterlace == 3 (weave + chroma champ haut) / 4 (weave + chroma champ bas) :
//   luminance entière directe (1 lecture, 0 ELA, 0 passe mouvement), chrominance par champ.
// - En #ifdef HISTORY, le mouvement est testé avant les diagonales ELA : en zone fixe
//   (blend == 0), les 4 lectures diagonales ELA sont sautées.
// - En zone mobile, l'ELA 3 directions est pondéré en continu (sans branchement).
// FEAT-099 — 3e programme, `#define HISTORY` et `#define NEXT` : l'image suivante est connue aussi (uNext*). Une trame est prise
//   entre deux trames gardées : si la gardée est la même avant et après elle, elle porte le même dessin. La trame prise entre la
//   gardée et celle d'une image voisine vient donc de cette image-ci d'un côté, de la voisine de l'autre (uKeptFirst). Une ligne
//   ajoutée qui dépasse de ses deux voisines (dent de peigne) est refusée et reconstruite.
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uTexU;
uniform sampler2D uTexV;
uniform highp mat3 uColorMatrix; // BT.601 ou BT.709 (plage limitée -> RVB)
uniform highp vec2 uSourceSize;  // (largeur, hauteur) de la source (ex. 720, 480 ou 720, 576)
uniform int uDeinterlace;        // 0 = aucun, 1 = champ haut, 2 = champ bas, 3 = weave+haut, 4 = weave+bas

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
#ifdef NEXT
uniform sampler2D uNextY;
uniform sampler2D uNextU;
uniform sampler2D uNextV;
uniform int uKeptFirst;            // 1 : la trame gardée est la première des deux de l'image
// Dent de peigne : dépassement (0 à 1) d'une ligne ajoutée au-delà de ses deux voisines, admis puis refusé
const float TOOTH_OK = 4.0 / 255.0;
const float TOOTH_BAD = 8.0 / 255.0;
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

#ifdef NEXT
// Ligne reconstruite entre deux lignes de la même trame, en highp (poids hors de la plage garantie en mediump).
// FEAT-100 S5 — réservée au programme de l'image suivante : plus de lectures, trop pour un appareil qui se passe déjà d'elle.
//   Chaque direction (verticale, ±1 px) est jugée sur trois pixels voisins au lieu d'un ; la courbure des lignes à ±3 est prolongée (CURVE), avec un dépassement d'au plus OVERSHOOT. Les diagonales à ±2 px de FEAT-095 sont retirées : comparées à de
//   vraies images progressives, elles éloignaient du dessin (−0,2 dB).
const highp float CURVE = 0.125;
const highp float OVERSHOOT = 0.015;
const highp float SLANT = 0.04;
highp float weightOf(highp float cost) { return 1.0 / (0.00002 + cost * cost); }

// `up` et `dn` : pixels -1, 0 et +1 des lignes du dessus et du dessous
highp vec3 lineOf(highp float x, highp float py, highp float dx) {
    return vec3(texture(uTexY, vec2(clamp(x - dx, 0.0, 1.0), py)).r, texture(uTexY, vec2(x, py)).r, texture(uTexY, vec2(clamp(x + dx, 0.0, 1.0), py)).r);
}
float ela(highp vec3 up, highp vec3 dn, highp float x, highp float dx, highp float yUpPos, highp float yDnPos) {
    highp float yUp = up.y;
    highp float yDn = dn.y;
    highp float xl = clamp(x - 2.0 * dx, 0.0, 1.0);
    highp float xr = clamp(x + 2.0 * dx, 0.0, 1.0);
    highp float d0 = abs(yUp - yDn);
    highp float c0 = (d0 + abs(up.x - dn.x) + abs(up.z - dn.z)) / 3.0;
    highp float c1 = (abs(up.z - dn.x) + abs(yUp - texture(uTexY, vec2(xl, yDnPos)).r) + abs(texture(uTexY, vec2(xr, yUpPos)).r - yDn)) / 3.0 + SLANT;
    highp float c2 = (abs(up.x - dn.z) + abs(yUp - texture(uTexY, vec2(xr, yDnPos)).r) + abs(texture(uTexY, vec2(xl, yUpPos)).r - yDn)) / 3.0 + SLANT;
    highp float w0 = weightOf(c0);
    highp float w1 = weightOf(c1);
    highp float w2 = weightOf(c2);
    highp float num = w0 * (yUp + yDn) + w1 * (up.z + dn.x) + w2 * (up.x + dn.z);
    highp float den = w0 + w1 + w2;
    highp float gap = yDnPos - yUpPos;
    highp float far = texture(uTexY, vec2(x, yUpPos - gap)).r + texture(uTexY, vec2(x, yDnPos + gap)).r;
    highp float y = num * (0.5 / den) + CURVE * (yUp + yDn - far);
    return clamp(y, min(yUp, yDn) - OVERSHOOT, max(yUp, yDn) + OVERSHOOT);
}
#else
// FEAT-095 S2 — ELA 3/5 directions pondéré en continu et borné verticalement :
// les 4 lectures ±2 px (diagonales rasantes ~26°) ne sont faites que sur un vrai contour (d0 > 0.08).
// Écarts et poids en highp : 0.00002 est sous le minimum garanti en mediump (6e-5) et les sommes de poids dépassent son
// maximum (65504) ; arrondi à zéro par le GPU, un aplat mobile donnerait 0/0. Invisible au banc (calcul en 32 bits).
float ela(highp float x, highp float dx, highp float yUpPos, highp float yDnPos) {
    highp float xL = clamp(x - dx, 0.0, 1.0);
    highp float xR = clamp(x + dx, 0.0, 1.0);
    float yUp = texture(uTexY, vec2(x, yUpPos)).r;
    float yDn = texture(uTexY, vec2(x, yDnPos)).r;
    float yUR = texture(uTexY, vec2(xR, yUpPos)).r;
    float yDL = texture(uTexY, vec2(xL, yDnPos)).r;
    float yUL = texture(uTexY, vec2(xL, yUpPos)).r;
    float yDR = texture(uTexY, vec2(xR, yDnPos)).r;
    highp float d0 = abs(yUp - yDn);
    highp float d1 = abs(yUR - yDL) + 0.02;
    highp float d2 = abs(yUL - yDR) + 0.02;
    highp float w0 = 1.0 / (0.00002 + d0 * d0);
    highp float w1 = 1.0 / (0.00002 + d1 * d1);
    highp float w2 = 1.0 / (0.00002 + d2 * d2);
    highp float num = w0 * (yUp + yDn) + w1 * (yUR + yDL) + w2 * (yUL + yDR);
    highp float den = w0 + w1 + w2;
    if (d0 > 0.08) {
        highp float xL2 = clamp(x - 2.0 * dx, 0.0, 1.0);
        highp float xR2 = clamp(x + 2.0 * dx, 0.0, 1.0);
        float yUR2 = texture(uTexY, vec2(xR2, yUpPos)).r;
        float yDL2 = texture(uTexY, vec2(xL2, yDnPos)).r;
        float yUL2 = texture(uTexY, vec2(xL2, yUpPos)).r;
        float yDR2 = texture(uTexY, vec2(xR2, yDnPos)).r;
        highp float d3 = abs(yUR2 - yDL2) + 0.04;
        highp float d4 = abs(yUL2 - yDR2) + 0.04;
        highp float w3 = 1.0 / (0.00002 + d3 * d3);
        highp float w4 = 1.0 / (0.00002 + d4 * d4);
        num += w3 * (yUR2 + yDL2) + w4 * (yUL2 + yDR2);
        den += w3 + w4;
    }
    return clamp(num * (0.5 / den), min(yUp, yDn), max(yUp, yDn));
}
#endif

#ifdef HISTORY
// Changement de la ligne de luminance à la hauteur `py`, autour de `x` : deux paires de pixels voisins (moins de bruit)
float lumaChangeAt(highp float x, highp float py, highp float dx) {
    highp vec2 pL = vec2(x - 0.5 * dx, py);
    highp vec2 pR = vec2(x + 0.5 * dx, py);
    vec2 cur = vec2(texture(uTexY, pL).r, texture(uTexY, pR).r);
    vec2 prev = vec2(texture(uPrevY, pL).r, texture(uPrevY, pR).r);
    vec2 d = abs(cur - prev);
    return max(d.x, d.y);
}

// FEAT-093 S1 — couleur des deux trames ensemble (rg) et part mobile (b) en 4 lectures bilinéaires (au lieu de 8)
highp vec3 frameChroma(highp float x, highp float py) {
    highp vec2 tc = vec2(x, py);
    vec2 cur = vec2(texture(uTexU, tc).r, texture(uTexV, tc).r);
    vec2 prev = vec2(texture(uPrevU, tc).r, texture(uPrevV, tc).r);
    vec2 d = abs(cur - prev);
    return vec3(cur, smoothstep(CHROMA_STILL, CHROMA_MOVED, max(d.x, d.y)));
}
#endif

#ifdef NEXT
// Trois pixels de la ligne `py`, deux par deux
vec2 linePair(sampler2D t, highp float x, highp float py, highp float dx) {
    return vec2(texture(t, vec2(x - 0.5 * dx, py)).r, texture(t, vec2(x + 0.5 * dx, py)).r);
}
float still(vec2 a, vec2 b) { vec2 d = abs(a - b); return 1.0 - smoothstep(LUMA_STILL, LUMA_MOVED, max(d.x, d.y)); }
float still2(vec2 a, vec2 b, vec2 c, vec2 e) {
    vec2 d = max(abs(a - b), abs(c - e));
    return 1.0 - smoothstep(LUMA_STILL, LUMA_MOVED, max(d.x, d.y));
}
// 1 : la ligne `o` s'insère entre `up` et `dn` ; 0 : elle fait une dent
float fits(vec2 o, vec2 up, vec2 dn) {
    vec2 t = 0.5 * (abs(2.0 * o - up - dn) - abs(up - dn));
    return 1.0 - smoothstep(TOOTH_OK, TOOTH_BAD, max(t.x, t.y));
}

// Ligne de l'autre trame : x = luminance, y = part à reconstruire
vec2 otherLine(highp vec3 above, highp vec3 below, highp float x, highp float yPos, highp float yUpPos, highp float yDnPos, highp float dx, vec2 zones) {
    if (max(zones.x, zones.y) <= 0.0) return vec2(0.0, 1.0);             // mobile des deux côtés : rien à comparer
    // mêmes demi-pixels que linePair, d'après les pixels déjà lus
    vec2 up = 0.5 * (above.xy + above.yz), dn = 0.5 * (below.xy + below.yz), own = linePair(uTexY, x, yPos, dx);
    float before = 0.0, after = 0.0, whole = 0.0;
    vec2 old = own, next = own;
    if (zones.x > 0.0) {
        before = zones.x * still2(up, linePair(uPrevY, x, yUpPos, dx), dn, linePair(uPrevY, x, yDnPos, dx));
        if (before > 0.0) { old = linePair(uPrevY, x, yPos, dx); whole = before * still(own, old); }
    }
    if (zones.y > 0.0 && whole < 0.999) {
        after = zones.y * still2(up, linePair(uNextY, x, yUpPos, dx), dn, linePair(uNextY, x, yDnPos, dx));
        if (after > 0.0) { next = linePair(uNextY, x, yPos, dx); whole = max(whole, after * still(own, next)); }
    }
    bool first = uKeptFirst != 0;
    float ownPart = max(whole, (first ? after : before) * fits(own, up, dn));
    float farPart = (1.0 - ownPart) * (first ? before : after) * fits(first ? old : next, up, dn);
    float rebuilt = 1.0 - ownPart - farPart;
    float y = 0.0;
    if (ownPart > 0.0) y += ownPart * texture(uTexY, vec2(x, yPos)).r;
    if (farPart > 0.0) y += farPart * (first ? texture(uPrevY, vec2(x, yPos)).r : texture(uNextY, vec2(x, yPos)).r);
    return vec2(y, rebuilt);
}
#endif

void main() {
    highp float y;
    highp float u;
    highp float v;

    if (uDeinterlace == 0) {
        // FEAT-094 S2 : placement chroma MPEG-2 4:2:0 cosited horizontalement (cx=0 aligné sur x=0)
        highp vec2 uvChroma = vec2(vTexCoord.x + 0.5 / uSourceSize.x, vTexCoord.y);
        y = texture(uTexY, vTexCoord).r;
        u = texture(uTexU, uvChroma).r;
        v = texture(uTexV, uvChroma).r;
    } else if (uDeinterlace >= 3) {
        // FEAT-093 S3 — même dessin confirmé sans peigne : luminance entière directe + chroma par champ
        int line = int(floor(vTexCoord.y * uSourceSize.y));
        int keptParity = (uDeinterlace == 3) ? 0 : 1;
        y = texture(uTexY, vTexCoord).r;
        highp vec2 uv = fieldChroma(vTexCoord.x, line, keptParity);
        u = uv.x;
        v = uv.y;
    } else {
#ifdef HISTORY
        vec3 zone = textureLod(uMotion, vTexCoord, ZONE_LOD).rgb;
        float zoneMoved = smoothstep(ZONE_STILL, ZONE_MOVED, zone.r / max(zone.g, 0.004));
#ifdef NEXT
        float zoneMoves = smoothstep(ZONE_STILL, ZONE_MOVED, zone.b / max(zone.g, 0.004));
#endif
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
            highp float yUpPos = clamp((float(line - 1) + 0.5) * dy, 0.0, 1.0);
            highp float yDnPos = clamp((float(line + 1) + 0.5) * dy, 0.0, 1.0);
#ifdef HISTORY
            highp float yPos = clamp((float(line) + 0.5) * dy, 0.0, 1.0);
#ifdef NEXT
            highp vec3 up = lineOf(vTexCoord.x, yUpPos, dx), dn = lineOf(vTexCoord.x, yDnPos, dx);
            vec2 other = otherLine(up, dn, vTexCoord.x, yPos, yUpPos, yDnPos, dx, 1.0 - vec2(zoneMoved, zoneMoves));
            y = other.x;
            if (other.y > 0.001) y += other.y * ela(up, dn, vTexCoord.x, dx, yUpPos, yDnPos);
#else
            float blend = zoneMoved;
            if (zoneMoved < 1.0) {
                float change = lumaChangeAt(vTexCoord.x, yPos, dx);
                if (change < LUMA_MOVED) change = max(change, lumaChangeAt(vTexCoord.x, yUpPos, dx));
                if (change < LUMA_MOVED) change = max(change, lumaChangeAt(vTexCoord.x, yDnPos, dx));
                blend = max(zoneMoved, smoothstep(LUMA_STILL, LUMA_MOVED, change));
            }
            if (blend <= 0.001) {
                // FEAT-093 S1 — zone fixe : 0 lecture ELA, lecture directe du texel
                y = texture(uTexY, vec2(vTexCoord.x, yPos)).r;
            } else {
                float yEla = ela(vTexCoord.x, dx, yUpPos, yDnPos);
                y = (blend >= 0.999) ? yEla : mix(texture(uTexY, vec2(vTexCoord.x, yPos)).r, yEla, blend);
            }
#endif
#else
            y = ela(vTexCoord.x, dx, yUpPos, yDnPos);
#endif
        }
#ifdef HISTORY
        highp vec3 both = vec3(0.0, 0.0, 1.0);
        if (zoneMoved < 1.0) both = frameChroma(vTexCoord.x, (float(line) + 0.5) * dy);
        float colorMoved = max(zoneMoved, both.z);
#ifdef NEXT
        if (colorMoved > 0.0 && zoneMoves < 1.0) {
            highp vec2 tc = vec2(vTexCoord.x, (float(line) + 0.5) * dy);
            both.xy = vec2(texture(uTexU, tc).r, texture(uTexV, tc).r);
            vec2 d = abs(vec2(both.xy) - vec2(texture(uNextU, tc).r, texture(uNextV, tc).r));
            colorMoved = min(colorMoved, max(zoneMoves, smoothstep(CHROMA_STILL, CHROMA_MOVED, max(d.x, d.y))));
        }
#endif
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
