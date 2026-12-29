#version 300 es
precision mediump float;

// =============================================================================
// yuv_motion.frag — FEAT-045 S1 / S2 : carte de mouvement, un point par bloc de 8 × 8 pixels.
// r = changement moyen depuis l'image d'avant (mêmes lignes, donc mêmes trames) ;
// g = relief moyen du bloc (écarts entre points voisins d'une même trame).
// Ses mipmaps donnent la moyenne d'une zone plus large : dans un travelling, un aplat
// suit ainsi le décor qui l'entoure au lieu de passer pour fixe.
// FEAT-099 — `#define NEXT` : b = changement moyen jusqu'à l'image suivante ; seules les lignes de la trame gardée sont comparées.
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uPrevY;
#ifdef NEXT
uniform sampler2D uNextY;
uniform int uDeinterlace;          // 1 = trame haute gardée, 2 = trame basse
#endif
uniform highp vec2 uSourceSize;

in highp vec2 vTexCoord;
out vec4 fragColor;

void main() {
    highp vec2 px = 1.0 / uSourceSize;
    highp vec2 origin = floor(vTexCoord * uSourceSize / 8.0) * 8.0;
    highp vec4 x = (vec4(1.0, 3.0, 5.0, 7.0) + origin.x) * px.x;
    float change = 0.0;
    float relief = 0.0;
#ifdef NEXT
    float coming = 0.0;
#endif
    vec4 top0 = vec4(0.0);
    vec4 bot0 = vec4(0.0);
    // FEAT-093 S1 : 4 lignes sur 8 (0, 1, 4, 5 — 2 par trame) : 32 lectures au lieu de 64 par bloc 8 × 8
    for (int i = 0; i < 4; i++) {
#ifdef NEXT
        float row = float(2 * i + uDeinterlace - 1);             // 0, 2, 4, 6 de la trame gardée
#else
        float row = (i < 2) ? float(i) : float(i + 2);
#endif
        highp float y = (origin.y + row + 0.5) * px.y;
        // 4 lectures entre deux pixels = les 8 pixels de la ligne
        vec4 cur = vec4(texture(uTexY, vec2(x.x, y)).r, texture(uTexY, vec2(x.y, y)).r, texture(uTexY, vec2(x.z, y)).r, texture(uTexY, vec2(x.w, y)).r);
        vec4 prev = vec4(texture(uPrevY, vec2(x.x, y)).r, texture(uPrevY, vec2(x.y, y)).r, texture(uPrevY, vec2(x.z, y)).r, texture(uPrevY, vec2(x.w, y)).r);
        change += dot(abs(cur - prev), vec4(1.0));
#ifdef NEXT
        vec4 next = vec4(texture(uNextY, vec2(x.x, y)).r, texture(uNextY, vec2(x.y, y)).r, texture(uNextY, vec2(x.z, y)).r, texture(uNextY, vec2(x.w, y)).r);
        coming += dot(abs(cur - next), vec4(1.0));
#endif
        relief += dot(abs(cur.yzw - cur.xyz), vec3(1.0));
        if (i == 0) top0 = cur;
        else if (i == 1) bot0 = cur;
        else if (i == 2) relief += dot(abs(cur - top0), vec4(1.0));
        else relief += dot(abs(cur - bot0), vec4(1.0));
    }
    // Moyennes × 4 : 0 à 64 niveaux d'écart sur toute l'échelle de la texture (16 paires change, 20 écarts relief)
#ifdef NEXT
    fragColor = vec4(4.0 * change / 16.0, 4.0 * relief / 20.0, 4.0 * coming / 16.0, 1.0);
#else
    fragColor = vec4(4.0 * change / 16.0, 4.0 * relief / 20.0, 0.0, 1.0);
#endif
}
