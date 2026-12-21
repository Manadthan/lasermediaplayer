#version 300 es
precision mediump float;

// =============================================================================
// anime90s_upscale2x.frag — FEAT-036 S1 (V2 piqué des contours + anti-escaliers) :
// passe 2× (1440×960) du profil « Anime 90s » de LMP Light, optimisée Adreno 530
// (ALU en mediump FP16, coordonnées de texture en highp, 15 lectures texture).
//
// Principe :
//   1. Direction réelle du contour par gradient de Sobel à l'échelle du texel
//      source (1.0 / uSourceSize), sortie directe sur les aplats (0 grain).
//   2. Lissage directionnel le long de la tangente (4 taps pondérés par
//      cohérence symétrique ET détection d'extremum local) : élimine les
//      escaliers sur les longs traits inclinés/courbes tout en préservant les
//      pointes, angles vifs et hachures fines.
//   3. Resserrage perpendiculaire ferme (double courbe en S Hermite, borné à
//      [lMin, lMax] → 0 halo, interpolation vers le voisin normal clair/sombre
//      pour préserver la saturation) + ancrage léger des traits d'encre sombres.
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
    if (gradLen < 0.035) {
        fragColor = vec4(mc, 1.0);
        return;
    }

    float lC = luma(mc);
    highp vec2 normal = vec2(gx, gy) / max(gradLen, 1e-4);
    highp vec2 tangent = vec2(-normal.y, normal.x);
    highp vec2 tStep = tangent * srcPx;
    highp vec2 nStep = normal * srcPx;

    // 2. Lissage directionnel le long de la tangente (anti-escaliers, préserve pointes/hachures)
    vec3 t1a = texture(uTexture, clamp(vTexCoord + tStep * 0.65, vec2(0.0), vec2(1.0))).rgb;
    vec3 t1b = texture(uTexture, clamp(vTexCoord - tStep * 0.65, vec2(0.0), vec2(1.0))).rgb;
    vec3 t2a = texture(uTexture, clamp(vTexCoord + tStep * 1.35, vec2(0.0), vec2(1.0))).rgb;
    vec3 t2b = texture(uTexture, clamp(vTexCoord - tStep * 1.35, vec2(0.0), vec2(1.0))).rgb;

    float l1a = luma(t1a), l1b = luma(t1b);
    float l2a = luma(t2a), l2b = luma(t2b);

    // Détection d'extremum local (pointe, angle vif, hachure fine) : nul sur un trait continu incliné
    float ext1 = max(0.0, min(l1a, l1b) - lC) + max(0.0, lC - max(l1a, l1b));
    float ext2 = max(0.0, min(l2a, l2b) - lC) + max(0.0, lC - max(l2a, l2b));
    float w1 = exp(-(abs(l1a - l1b) + ext1 * 1.4) * 11.0);
    float w2 = exp(-(abs(l2a - l2b) + ext2 * 1.4) * 11.0) * 0.55;

    vec3 smoothEdge = (mc + (t1a + t1b) * (0.55 * w1) + (t2a + t2b) * (0.45 * w2))
                    / (1.0 + 1.10 * w1 + 0.90 * w2);

    float edgeWeight = smoothstep(0.035, 0.16, gradLen);
    vec3 aa = mix(mc, smoothEdge, edgeWeight * 0.90);

    // 3. Resserrage perpendiculaire ferme (double courbe en S Hermite, couleurs préservées, 0 halo)
    vec3 n1 = texture(uTexture, clamp(vTexCoord + nStep, vec2(0.0), vec2(1.0))).rgb;
    vec3 n2 = texture(uTexture, clamp(vTexCoord - nStep, vec2(0.0), vec2(1.0))).rgb;
    float lAA = luma(aa);
    float lN1 = luma(n1);
    float lN2 = luma(n2);

    vec3 nDark  = (lN1 < lN2) ? n1 : n2;
    vec3 nLight = (lN1 < lN2) ? n2 : n1;
    float lDark  = min(lN1, lN2);
    float lLight = max(lN1, lN2);

    float lMin = min(lAA, lDark);
    float lMax = max(lAA, lLight);
    float span = lMax - lMin;

    vec3 outCol = aa;
    if (span > 0.05) {
        float t = clamp((lAA - lMin) / span, 0.0, 1.0);
        // Double Hermite dosée à 65 % : transition franche, 0 dépassement hors [lMin, lMax]
        float s1 = t * t * (3.0 - 2.0 * t);
        float s2 = s1 * s1 * (3.0 - 2.0 * s1);
        float s = mix(s1, s2, 0.65);
        float tSharp = mix(t, s, edgeWeight * 0.95);
        float targetL = lMin + tSharp * span;

        if (targetL < lAA && lAA > lDark + 1e-4) {
            float k = clamp((lAA - targetL) / (lAA - lDark), 0.0, 1.0);
            outCol = mix(aa, nDark, k);
        } else if (targetL > lAA && lLight > lAA + 1e-4) {
            float k = clamp((targetL - lAA) / (lLight - lAA), 0.0, 1.0);
            outCol = mix(aa, nLight, k);
        }
    }

    // 4. Netteté des traits d'encre sombres (creux sombre local + côté sombre d'un contour net)
    float lOut = luma(outCol);
    if (lAA < lDark && lAA < 0.55) {
        float trough = clamp(0.5 * (lN1 + lN2) - lAA, 0.0, 0.40);
        float darkFactor = 1.0 - clamp(trough * 1.15 * edgeWeight, 0.0, 0.30);
        outCol = clamp(outCol * darkFactor, 0.0, 1.0);
    } else if (span > 0.14 && lOut < lMin + 0.35 * span && lOut < 0.35) {
        // Ancre légèrement le côté sombre du trait d'encre (0 halo blanc)
        outCol = clamp(outCol * (1.0 - 0.14 * edgeWeight), 0.0, 1.0);
    }

    fragColor = vec4(outCol, 1.0);
}
