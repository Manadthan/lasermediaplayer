#version 300 es
precision mediump float;

// =============================================================================
// light.frag — FEAT-029 / FEAT-029b / FEAT-093 S2 : profil « Anime 90s Léger »,
// passe SOURCE (sampler2D sur FBO 1× de Light, ALU en mediump FP16, coords highp,
// pow(lin, 1/2.2) et pow(col, uGamma) fusionnés).
// =============================================================================

uniform sampler2D uTexture;
uniform highp vec2 uTexelStep; // un texel de la source en coordonnées de texture : (1/largeur, 1/hauteur)
uniform float uSharpen;        // 0.0 .. 1.0 (0 = netteté coupée : une seule lecture de texture)
uniform int uUseColor;         // 1 = point noir, gain RVB, gamma, saturation
uniform vec3 uColorGain;       // gain RVB fin
uniform float uBlackLift;      // point noir, ex. -0.01
uniform float uGamma;          // ex. 1.02
uniform float uSaturation;     // ex. 1.03
uniform int uUseGamut;         // 1 = applique uGamutMatrix
uniform mat3 uGamutMatrix;     // SMPTE-C / EBU -> sRGB (comme enhance.frag)
uniform float uDitherStrength; // 0.0 .. 1.0 (bruit triangulaire anti-quantification 8 bits)

in highp vec2 vTexCoord;
out vec4 fragColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

float hash12(highp vec2 p) {
    highp vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec3 col = texture(uTexture, vTexCoord).rgb;

    // 1. Netteté légère : masque flou en croix (centre + 4 voisins à un texel de la source), luminance seule,
    //    bornée à l'enveloppe des 5 échantillons : contours plus francs, sans halo autour des traits noirs.
    if (uSharpen > 0.001) {
        float n = dot(texture(uTexture, vTexCoord + vec2(0.0, -uTexelStep.y)).rgb, LUMA);
        float s = dot(texture(uTexture, vTexCoord + vec2(0.0,  uTexelStep.y)).rgb, LUMA);
        float w = dot(texture(uTexture, vTexCoord + vec2(-uTexelStep.x, 0.0)).rgb, LUMA);
        float e = dot(texture(uTexture, vTexCoord + vec2( uTexelStep.x, 0.0)).rgb, LUMA);
        float c = dot(col, LUMA);
        float lo = min(c, min(min(n, s), min(w, e)));
        float hi = max(c, max(max(n, s), max(w, e)));
        float sharp = clamp(c + 2.0 * uSharpen * (c - 0.25 * (n + s + w + e)), lo, hi);
        col = clamp(col + (sharp - c), 0.0, 1.0);
    }

    // 2. Point noir et gain RVB (comme enhance.frag)
    if (uUseColor != 0) {
        col = clamp((col + uBlackLift) / max(1.0 + uBlackLift, 0.5), 0.0, 1.0);
        col = clamp(col * uColorGain, 0.0, 1.0);
    }

    // 3-4. Primaires SD -> sRGB en lumière linéaire + gamma fusionné (FEAT-093 S2 ; plancher 1e-5 en highp dans les noirs)
    if (uUseGamut != 0) {
        highp vec3 hcol = col;
        highp vec3 lin = pow(max(hcol, vec3(1e-5)), vec3(2.2));
        lin = clamp(uGamutMatrix * lin, 0.0, 1.0);
        highp float expOut = (uUseColor != 0 ? uGamma : 1.0) / 2.2;
        col = pow(max(lin, vec3(1e-5)), vec3(expOut));
    } else if (uUseColor != 0) {
        highp vec3 hcol = col;
        col = pow(max(hcol, vec3(1e-5)), vec3(uGamma));
    }

    if (uUseColor != 0) {
        float luma = dot(col, LUMA);
        col = clamp(mix(vec3(luma), col, uSaturation), 0.0, 1.0);
    }

    // 5. Dithering triangulaire calculé (aucune lecture de texture)
    if (uDitherStrength > 0.001) {
        float d = hash12(gl_FragCoord.xy) + hash12(gl_FragCoord.xy + 17.3) - 1.0;
        col = clamp(col + vec3(d * (1.25 / 255.0) * uDitherStrength), 0.0, 1.0);
    }

    fragColor = vec4(col, 1.0);
}
