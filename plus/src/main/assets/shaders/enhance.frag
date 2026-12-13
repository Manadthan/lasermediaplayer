#version 300 es
precision highp float;
precision highp sampler3D;

// =============================================================================
// enhance.frag — Passe finale OpenGL ES 3.0
// Upscaling (Bilinéaire / Bicubic / Bicubic Anti-Ringing / 1:1 après FSR)
// + AMD CAS / RCAS + 3D LUT + Matrice Gamut 3x3 + Gamma/Sat + Dithering + CRT
// =============================================================================

uniform sampler2D uInputTex;
uniform sampler3D uColorLut;
uniform vec2 uInputSize;          // Taille de uInputTex (source ou viewport si FSR actif)
uniform vec2 uSourceSize;         // Taille source DVD (ex. 720x480 ou 720x576, pour scanlines CRT)
uniform vec2 uViewportSize;       // Taille écran rendue (pour masque CRT)
uniform int uUpscaleMode;         // 0=Bilinéaire/1:1, 1=Bicubic, 2=Bicubic Anti-Ringing
uniform float uCasStrength;       // 0.0 .. 1.0 (AMD CAS / RCAS)
uniform int uUseRcas;             // 1 = courbe RCAS (après FSR EASU), 0 = CAS standard
uniform vec3 uColorGain;          // Balance RGB fine
uniform float uGamma;             // ex: 1.00 .. 1.06
uniform float uBlackLift;         // Ajustement point noir AMOLED, ex: -0.015 .. 0.0
uniform float uSaturation;        // ex: 1.00 .. 1.08
uniform int uUseColorLut;         // 1 = applique uColorLut (17x17x17), 0 = off
uniform int uUseGamut;            // 1 = applique uGamutMatrix (SMPTE-C/EBU -> sRGB), 0 = off
uniform mat3 uGamutMatrix;        // Matrice 3x3 de conversion de primaires
uniform float uDitherStrength;    // 0.0 .. 1.0 (dithering triangulaire anti-quantification 8-bit)
uniform float uScanlineStrength;  // 0.0 .. 0.40
uniform float uCrtMaskStrength;   // 0.0 .. 0.35 (Aperture Grille)
uniform float uCrtHalation;       // 0.0 .. 0.30 (halation / bloom doux hautes lumières)
// FEAT-025b : 0 = passe unique (tout à la définition de l'écran) ; 1 = passe source (CAS + couleur, sans mise à
// l'échelle, viewport = taille de uInputTex) ; 2 = passe écran après la passe source (mise à l'échelle, dithering, CRT)
uniform int uPassMode;

in vec2 vTexCoord;
out vec4 fragColor;

// Catmull-Rom Bicubic (4 taps bilinéaires) avec Anti-Ringing optionnel
vec3 sampleBicubic(vec2 uv, bool antiRinging) {
    vec2 texSize = max(uInputSize, vec2(1.0));
    vec2 invSize = 1.0 / texSize;

    vec2 coord = uv * texSize - 0.5;
    vec2 f = fract(coord);
    vec2 base = (floor(coord) + 0.5) * invSize;

    vec2 f2 = f * f;
    vec2 f3 = f2 * f;

    vec2 w0 = f2 - 0.5 * (f3 + f);
    vec2 w1 = 1.5 * f3 - 2.5 * f2 + 1.0;
    vec2 w3 = 0.5 * (f3 - f2);
    vec2 w2 = 1.0 - w0 - w1 - w3;

    vec2 s0 = w0 + w1;
    vec2 s1 = w2 + w3;
    vec2 t0 = (w1 / max(s0, vec2(1e-5))) - 1.0;
    vec2 t1 = (w3 / max(s1, vec2(1e-5))) + 1.0;

    vec2 uv0 = base + t0 * invSize;
    vec2 uv1 = base + t1 * invSize;

    vec3 c00 = texture(uInputTex, vec2(uv0.x, uv0.y)).rgb;
    vec3 c10 = texture(uInputTex, vec2(uv1.x, uv0.y)).rgb;
    vec3 c01 = texture(uInputTex, vec2(uv0.x, uv1.y)).rgb;
    vec3 c11 = texture(uInputTex, vec2(uv1.x, uv1.y)).rgb;

    vec3 row0 = mix(c10, c00, s0.x);
    vec3 row1 = mix(c11, c01, s0.x);
    vec3 res = mix(row1, row0, s0.y);

    if (antiRinging) {
        // Clamp strict dans l'enveloppe des 4 texels locaux : supprime les halos autour des traits noirs
        vec3 p00 = texture(uInputTex, base).rgb;
        vec3 p10 = texture(uInputTex, base + vec2(invSize.x, 0.0)).rgb;
        vec3 p01 = texture(uInputTex, base + vec2(0.0, invSize.y)).rgb;
        vec3 p11 = texture(uInputTex, base + invSize).rgb;
        vec3 mn = min(min(p00, p10), min(p01, p11));
        vec3 mx = max(max(p00, p10), max(p01, p11));
        res = clamp(res, mn, mx);
    }
    return clamp(res, 0.0, 1.0);
}

// AMD FidelityFX CAS / RCAS (Contrast Adaptive Sharpening, 5-tap croix)
vec3 applyCAS(vec2 uv, vec3 center, float strength, bool rcasMode) {
    vec2 px = 1.0 / max(uInputSize, vec2(1.0));
    vec3 n = texture(uInputTex, uv + vec2(0.0, -px.y)).rgb;
    vec3 s = texture(uInputTex, uv + vec2(0.0,  px.y)).rgb;
    vec3 w = texture(uInputTex, uv + vec2(-px.x, 0.0)).rgb;
    vec3 e = texture(uInputTex, uv + vec2( px.x, 0.0)).rgb;

    vec3 mn = min(center, min(min(n, s), min(w, e)));
    vec3 mx = max(center, max(max(n, s), max(w, e)));

    vec3 invMx = 1.0 / max(mx, vec3(1e-4));
    vec3 amp = clamp(min(mn, 1.0 - mx) * invMx, 0.0, 1.0);
    amp = sqrt(amp);

    // RCAS (après FSR EASU) utilise une pente plus douce pour éviter tout sur-accentuation
    float peak = rcasMode
        ? -1.0 / mix(10.0, 5.5, clamp(strength, 0.0, 1.0))
        : -1.0 / mix(8.0, 5.0, clamp(strength, 0.0, 1.0));
    vec3 weight = amp * peak;
    vec3 rcpWeight = 1.0 / (1.0 + 4.0 * weight);

    return clamp((center + (n + s + w + e) * weight) * rcpWeight, 0.0, 1.0);
}

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 applyColorPipeline(vec3 col) {
    // 1. Point noir AMOLED & gain RGB fin
    col = clamp((col + uBlackLift) / max(1.0 + uBlackLift, 0.5), 0.0, 1.0);
    col = clamp(col * uColorGain, 0.0, 1.0);

    // 2. Table 3D LUT (17x17x17, interpolation trilinéaire matérielle)
    if (uUseColorLut != 0) {
        vec3 lutCoord = (col * 16.0 + 0.5) / 17.0;
        col = texture(uColorLut, lutCoord).rgb;
    }

    // 3. Conversion de primaires SD (SMPTE-C / EBU) -> sRGB en espace linéaire
    if (uUseGamut != 0) {
        vec3 lin = pow(max(col, vec3(1e-5)), vec3(2.2));
        lin = clamp(uGamutMatrix * lin, 0.0, 1.0);
        col = pow(max(lin, vec3(1e-5)), vec3(1.0 / 2.2));
    }

    // 4. Gamma & Saturation (Rec.709 luma)
    col = pow(max(col, vec3(1e-5)), vec3(uGamma));
    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
    col = clamp(mix(vec3(luma), col, uSaturation), 0.0, 1.0);

    return col;
}

vec3 applyCrt(vec2 uv, vec3 col) {
    // Halation / bloom doux sur les hautes lumières (attaques énergétiques, néons)
    if (uCrtHalation > 0.001) {
        vec2 px = 2.0 / max(uSourceSize, vec2(1.0));
        vec3 blur = 0.25 * (
            texture(uInputTex, uv + vec2(-px.x, -px.y)).rgb +
            texture(uInputTex, uv + vec2( px.x, -px.y)).rgb +
            texture(uInputTex, uv + vec2(-px.x,  px.y)).rgb +
            texture(uInputTex, uv + vec2( px.x,  px.y)).rgb
        );
        vec3 glow = max(blur - vec3(0.55), vec3(0.0));
        col = clamp(col + glow * uCrtHalation * 1.4, 0.0, 1.0);
    }

    // Scanlines 480p/576p
    if (uScanlineStrength > 0.001) {
        float line = sin(uv.y * uSourceSize.y * 3.14159265 * 2.0);
        float mask = 1.0 - uScanlineStrength * (0.5 - 0.5 * line);
        col *= mask;
    }

    // Masque Aperture Grille (triades R/G/B verticales légères)
    if (uCrtMaskStrength > 0.001) {
        float x = mod(floor(gl_FragCoord.x), 3.0);
        vec3 triad = (x < 0.5) ? vec3(1.0, 1.0 - uCrtMaskStrength, 1.0 - uCrtMaskStrength)
                   : (x < 1.5) ? vec3(1.0 - uCrtMaskStrength, 1.0, 1.0 - uCrtMaskStrength)
                               : vec3(1.0 - uCrtMaskStrength, 1.0 - uCrtMaskStrength, 1.0);
        col *= triad;
    }

    // Vignettage subtil des coins si un effet CRT est actif
    if (uScanlineStrength > 0.001 || uCrtMaskStrength > 0.001) {
        vec2 d = (uv - 0.5) * 2.0;
        float vig = clamp(1.0 - dot(d, d) * 0.08, 0.85, 1.0);
        col *= vig;
    }

    return col;
}

void main() {
    // 1. Upscaling (ou lecture 1:1 si FSR a déjà mis à l'échelle ; passe source FEAT-025b : texel exact)
    vec3 col;
    if (uPassMode == 1) {
        col = texture(uInputTex, vTexCoord).rgb;
    } else if (uUpscaleMode == 1) {
        col = sampleBicubic(vTexCoord, false);
    } else if (uUpscaleMode == 2) {
        col = sampleBicubic(vTexCoord, true);
    } else {
        col = texture(uInputTex, vTexCoord).rgb;
    }

    // 2. Netteté adaptative CAS / RCAS, 3. pipeline couleur (point noir, gain, 3D LUT, gamut 3x3, gamma, saturation) :
    //    déjà faits par la passe source en mode 2 (FEAT-025b)
    if (uPassMode != 2) {
        if (uCasStrength > 0.001) {
            col = applyCAS(vTexCoord, col, uCasStrength, uUseRcas != 0);
        }
        col = applyColorPipeline(col);
        if (uPassMode == 1) {
            fragColor = vec4(col, 1.0);
            return;
        }
    }

    // 4. Dithering triangulaire anti-quantification 8-bit
    if (uDitherStrength > 0.001) {
        float n = (hash12(gl_FragCoord.xy) + hash12(gl_FragCoord.xy + 17.3) - 1.0);
        col = clamp(col + vec3(n * (1.25 / 255.0) * uDitherStrength), 0.0, 1.0);
    }

    // 5. Effets CRT (halation, scanlines, Aperture Grille, vignette)
    if (uScanlineStrength > 0.001 || uCrtMaskStrength > 0.001 || uCrtHalation > 0.001) {
        col = applyCrt(vTexCoord, col);
    }

    fragColor = vec4(col, 1.0);
}
