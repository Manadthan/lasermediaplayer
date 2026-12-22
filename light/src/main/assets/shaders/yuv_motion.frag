#version 300 es
precision mediump float;

// =============================================================================
// yuv_motion.frag — FEAT-045 S1 / S2 : carte de mouvement, un point par bloc de 8 × 8 pixels.
// r = changement moyen depuis l'image d'avant (mêmes lignes, donc mêmes trames) ;
// g = relief moyen du bloc (écarts entre points voisins d'une même trame).
// Ses mipmaps donnent la moyenne d'une zone plus large : dans un travelling, un aplat
// suit ainsi le décor qui l'entoure au lieu de passer pour fixe.
// =============================================================================

uniform sampler2D uTexY;
uniform sampler2D uPrevY;
uniform highp vec2 uSourceSize;

in highp vec2 vTexCoord;
out vec4 fragColor;

void main() {
    highp vec2 px = 1.0 / uSourceSize;
    highp vec2 origin = floor(vTexCoord * uSourceSize / 8.0) * 8.0;
    float change = 0.0;
    float relief = 0.0;
    vec4 above2 = vec4(0.0);
    vec4 above1 = vec4(0.0);
    for (int r = 0; r < 8; r++) {
        highp float y = (origin.y + float(r) + 0.5) * px.y;
        // 4 lectures entre deux pixels = les 8 pixels de la ligne
        highp vec4 x = (vec4(1.0, 3.0, 5.0, 7.0) + origin.x) * px.x;
        vec4 cur = vec4(texture(uTexY, vec2(x.x, y)).r, texture(uTexY, vec2(x.y, y)).r, texture(uTexY, vec2(x.z, y)).r, texture(uTexY, vec2(x.w, y)).r);
        vec4 prev = vec4(texture(uPrevY, vec2(x.x, y)).r, texture(uPrevY, vec2(x.y, y)).r, texture(uPrevY, vec2(x.z, y)).r, texture(uPrevY, vec2(x.w, y)).r);
        change += dot(abs(cur - prev), vec4(1.0));
        relief += dot(abs(cur.yzw - cur.xyz), vec3(1.0));
        if (r > 1) relief += dot(abs(cur - above2), vec4(1.0));
        above2 = above1;
        above1 = cur;
    }
    // Moyennes × 4 : 0 à 64 niveaux d'écart sur toute l'échelle de la texture
    fragColor = vec4(4.0 * change / 32.0, 4.0 * relief / 48.0, 0.0, 1.0);
}
