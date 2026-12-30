#version 300 es
precision highp float;

// =============================================================================
// film_sharpen.frag — FEAT-106 : netteté du profil « Film / série », à la définition du DVD
// (prises de vue réelles : contours et détail fin accentués, aucun lissage — il efface la peau).
// Luminance : une part de l'écart entre le point et la moyenne de 9 points, atténuée quand l'écart est
// de l'ordre du grain, bornée aux voisins ± uOver (pas de halo). Puis primaires NTSC ou PAL -> sRGB.
// =============================================================================

uniform sampler2D uTexture;
uniform vec2 uTexelStep;       // un texel de la source : (1/largeur, 1/hauteur)
uniform float uAmount;         // part de l'écart ajoutée
uniform float uRadius;         // distance des 8 voisins, en pixels
uniform float uOver;           // dépassement permis au-delà des voisins
uniform int uUseGamut;         // 1 = applique uGamutMatrix
uniform mat3 uGamutMatrix;     // SMPTE-C / EBU -> sRGB

in vec2 vTexCoord;
out vec4 fragColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

float at(vec2 d) { return dot(texture(uTexture, vTexCoord + d * uTexelStep).rgb, LUMA); }

void main() {
    vec3 col = texture(uTexture, vTexCoord).rgb;
    float y = dot(col, LUMA);
    float r = uRadius, k = 0.7071 * uRadius;
    float n = at(vec2(0.0, -r)), s = at(vec2(0.0, r)), w = at(vec2(-r, 0.0)), e = at(vec2(r, 0.0));
    float nw = at(vec2(-k)), se = at(vec2(k)), ne = at(vec2(k, -k)), sw = at(vec2(-k, k));
    float lo = min(y, min(min(min(n, s), min(w, e)), min(min(nw, se), min(ne, sw))));
    float hi = max(y, max(max(max(n, s), max(w, e)), max(max(nw, se), max(ne, sw))));
    float d = y - (y + n + s + w + e + nw + se + ne + sw) / 9.0;
    d *= smoothstep(0.002, 0.012, abs(d));
    col = clamp(col + clamp(y + uAmount * d, lo - uOver, hi + uOver) - y, 0.0, 1.0);

    if (uUseGamut != 0) {
        vec3 lin = clamp(uGamutMatrix * pow(max(col, vec3(1e-5)), vec3(2.2)), 0.0, 1.0);
        col = pow(max(lin, vec3(1e-5)), vec3(1.0 / 2.2));
    }
    fragColor = vec4(col, 1.0);
}
