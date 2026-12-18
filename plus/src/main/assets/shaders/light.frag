#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

// =============================================================================
// light.frag — FEAT-029 / FEAT-029b : profil « Anime 90s Léger », passe SOURCE
// Texture de libVLC (SurfaceTexture, samplerExternalOES) -> FBO à la définition du DVD (FEAT-029b ; FEAT-029 la
// dessinait directement à l'écran, 24 ms de GPU sur Galaxy Tab S3) : netteté légère de la luminance (au plus
// 5 lectures de texture par pixel), point noir + gain RVB, primaires SD -> sRGB, gamma, saturation.
// Rognage SMPTE et overscan : matrice de texture (vertex shader). Agrandissement et dithering : light_screen.frag
// (le dithering reste ici pour le banc de comparaison avec la passe unique de FEAT-029 ; uDitherStrength = 0 en
// passe source).
// =============================================================================

uniform samplerExternalOES uTexture;
uniform vec2 uTexelStep;       // un texel de la source en coordonnées de texture : (1/largeur, 1/hauteur)
uniform float uSharpen;        // 0.0 .. 1.0 (0 = netteté coupée : une seule lecture de texture)
uniform int uUseColor;         // 1 = point noir, gain RVB, gamma, saturation
uniform vec3 uColorGain;       // gain RVB fin
uniform float uBlackLift;      // point noir, ex. -0.01
uniform float uGamma;          // ex. 1.02
uniform float uSaturation;     // ex. 1.03
uniform int uUseGamut;         // 1 = applique uGamutMatrix
uniform mat3 uGamutMatrix;     // SMPTE-C / EBU -> sRGB (comme enhance.frag)
uniform float uDitherStrength; // 0.0 .. 1.0 (bruit triangulaire anti-quantification 8 bits)

in vec2 vTexCoord;
out vec4 fragColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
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

    // 3. Primaires SD -> sRGB en lumière linéaire (gamma 2,2, comme enhance.frag ; l'approximation carré / racine
    //    s'écarte jusqu'à 12/255 sur les couleurs saturées)
    if (uUseGamut != 0) {
        vec3 lin = pow(max(col, vec3(1e-5)), vec3(2.2));
        lin = clamp(uGamutMatrix * lin, 0.0, 1.0);
        col = pow(max(lin, vec3(1e-5)), vec3(1.0 / 2.2));
    }

    // 4. Gamma et saturation (luma Rec.709)
    if (uUseColor != 0) {
        col = pow(max(col, vec3(1e-5)), vec3(uGamma));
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
