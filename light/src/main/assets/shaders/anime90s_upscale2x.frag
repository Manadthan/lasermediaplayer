#version 300 es
precision mediump float;

// =============================================================================
// anime90s_upscale2x.frag — FEAT-036 S1 (correctif contours anti-escaliers) :
// passe 2× (1440×960) du profil « Anime 90s » de LMP Light, optimisée Adreno 530
// (ALU en mediump FP16, coordonnées de texture en highp).
//
// Principe :
//   1. Direction réelle du contour par gradient de Sobel à l'échelle du texel
//      source (1.0 / uSourceSize), afin de ne pas suivre les marches de la grille
//      720×480.
//   2. Lissage directionnel le long de la tangente du contour (4 taps symétriques
//      pondérés par cohérence) : élimine les escaliers sur les traits noirs
//      inclinés et courbes tout en préservant les pointes/angles nets.
//   3. Resserrage doux strictement perpendiculaire au contour (borné à
//      l'enveloppe locale) : affine le flou optique sans jamais recréer
//      d'escaliers ni amplifier le grain dans les aplats.
// =============================================================================

uniform sampler2D uTexture;
uniform highp vec2 uSourceSize; // (largeur, hauteur) de la source 1× (ex. 720, 480)

in highp vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    highp vec2 srcPx = 1.0 / max(uSourceSize, vec2(1.0));
    vec3 mc = texture(uTexture, vTexCoord).rgb;

    // 1. Gradient de Sobel à l'échelle source (1 texel) : orientation macroscopique du trait
    float ltl = luma(texture(uTexture, clamp(vTexCoord + vec2(-srcPx.x, -srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float ltc = luma(texture(uTexture, clamp(vTexCoord + vec2(     0.0, -srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float ltr = luma(texture(uTexture, clamp(vTexCoord + vec2( srcPx.x, -srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float lml = luma(texture(uTexture, clamp(vTexCoord + vec2(-srcPx.x,      0.0), vec2(0.0), vec2(1.0))).rgb);
    float lmr = luma(texture(uTexture, clamp(vTexCoord + vec2( srcPx.x,      0.0), vec2(0.0), vec2(1.0))).rgb);
    float lbl = luma(texture(uTexture, clamp(vTexCoord + vec2(-srcPx.x,  srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float lbc = luma(texture(uTexture, clamp(vTexCoord + vec2(     0.0,  srcPx.y), vec2(0.0), vec2(1.0))).rgb);
    float lbr = luma(texture(uTexture, clamp(vTexCoord + vec2( srcPx.x,  srcPx.y), vec2(0.0), vec2(1.0))).rgb);

    float gx = (-ltl - 2.0 * lml - lbl + ltr + 2.0 * lmr + lbr) * 0.25;
    float gy = (-ltl - 2.0 * ltc - ltr + lbl + 2.0 * lbc + lbr) * 0.25;
    float gradLen = sqrt(gx * gx + gy * gy);

    // Aplats / zones sans contour : sortie directe (0 calcul supplémentaire, 0 grain amplifié)
    if (gradLen < 0.04) {
        fragColor = vec4(mc, 1.0);
        return;
    }

    // Vecteur normal (perpendiculaire au trait) et tangent (le long du trait)
    highp vec2 normal = vec2(gx, gy) / max(gradLen, 1e-4);
    highp vec2 tangent = vec2(-normal.y, normal.x);
    highp vec2 tStep = tangent * srcPx;
    highp vec2 nStep = normal * srcPx;

    // 2. Lissage directionnel le long de la tangente (anti-escaliers sur traits noirs et courbes)
    vec3 t1a = texture(uTexture, clamp(vTexCoord + tStep * 0.65, vec2(0.0), vec2(1.0))).rgb;
    vec3 t1b = texture(uTexture, clamp(vTexCoord - tStep * 0.65, vec2(0.0), vec2(1.0))).rgb;
    vec3 t2a = texture(uTexture, clamp(vTexCoord + tStep * 1.35, vec2(0.0), vec2(1.0))).rgb;
    vec3 t2b = texture(uTexture, clamp(vTexCoord - tStep * 1.35, vec2(0.0), vec2(1.0))).rgb;

    // Pondération de cohérence : forte sur un trait continu, faible sur une pointe/angle vif
    float w1 = exp(-abs(luma(t1a) - luma(t1b)) * 12.0);
    float w2 = exp(-abs(luma(t2a) - luma(t2b)) * 12.0) * 0.55;
    vec3 smoothEdge = (mc + (t1a + t1b) * (0.55 * w1) + (t2a + t2b) * (0.45 * w2))
                    / (1.0 + 1.10 * w1 + 0.90 * w2);

    float edgeWeight = smoothstep(0.04, 0.20, gradLen);
    vec3 aa = mix(mc, smoothEdge, edgeWeight * 0.90);

    // 3. Resserrage perpendiculaire par courbe en S (Hermite) sur le contour déjà lissé :
    //    resserre le flou optique à 1 texel source sans halo, sans débordement et sans recréer d'escaliers
    vec3 n1 = texture(uTexture, clamp(vTexCoord + nStep, vec2(0.0), vec2(1.0))).rgb;
    vec3 n2 = texture(uTexture, clamp(vTexCoord - nStep, vec2(0.0), vec2(1.0))).rgb;
    float lAA = luma(aa);
    float lN1 = luma(n1);
    float lN2 = luma(n2);
    float lMin = min(lAA, min(lN1, lN2));
    float lMax = max(lAA, max(lN1, lN2));
    float span = lMax - lMin;

    vec3 outCol = aa;
    if (span > 0.08) {
        float t = clamp((lAA - lMin) / span, 0.0, 1.0);
        // Courbe en S Hermite douce : resserre le flou optique sans jamais recréer d'escaliers
        float s = t * t * (3.0 - 2.0 * t);
        float tSharp = mix(t, s, edgeWeight * 0.65);
        float targetL = lMin + tSharp * span;
        outCol = clamp(aa + vec3(targetL - lAA), 0.0, 1.0);
    }

    fragColor = vec4(outCol, 1.0);
}
