#version 300 es
precision mediump float;

// =============================================================================
// anime90s_upscale2x.frag — FEAT-036 S1 / FEAT-093 S1 :
// passe 2× (1440×960) du profil « Anime 90s » de LMP Light, optimisée Adreno 530
// (ALU en mediump FP16, coordonnées de texture en highp).
//
// FEAT-093 S1 :
//   - Early-out 1 seule lecture sur les aplats grâce au drapeau d'arête stocké
//     dans le canal alpha de uTexture par anime90s_source.frag (GL_LINEAR garantit
//     que alpha < 0.01 <=> les 4 texels source voisins sont tous des aplats sûrs).
//   - Suppression des clamp(uv, 0, 1) redondants avec GL_CLAMP_TO_EDGE.
// FEAT-100 S2 : la source a 10 bits par couleur, la sortie 8 ; un tramage fixe d'un demi-niveau au plus évite les marches des dégradés.
// =============================================================================

uniform sampler2D uTexture;
uniform highp vec2 uSourceSize; // (largeur, hauteur) de la source 1× (ex. 720, 480)

in highp vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

// Bruit régulier (« interleaved gradient noise »), le même pour les trois couleurs et d'une image à l'autre ; ±0,5 niveau sur 255
vec4 dithered(vec3 c) {
    highp float n = fract(52.9829189 * fract(dot(floor(gl_FragCoord.xy), vec2(0.06711056, 0.00583715))));
    return vec4(c + (n - 0.5) / 255.0, 1.0);
}

void main() {
    vec4 mcSample = texture(uTexture, vTexCoord);
    vec3 mc = mcSample.rgb;

    // FEAT-093 S1 : aplat sûr (alpha=0 sur les 4 texels source voisins) -> sortie directe en 1 lecture
    if (mcSample.a < 0.01) {
        fragColor = dithered(mc);
        return;
    }

    highp vec2 srcPx = 1.0 / max(uSourceSize, vec2(1.0));

    // 1. Gradient de Sobel à l'échelle source (1 texel) : orientation macroscopique du trait
    float ltl = luma(texture(uTexture, vTexCoord + vec2(-srcPx.x, -srcPx.y)).rgb);
    float ltc = luma(texture(uTexture, vTexCoord + vec2(     0.0, -srcPx.y)).rgb);
    float ltr = luma(texture(uTexture, vTexCoord + vec2( srcPx.x, -srcPx.y)).rgb);
    float lml = luma(texture(uTexture, vTexCoord + vec2(-srcPx.x,      0.0)).rgb);
    float lmr = luma(texture(uTexture, vTexCoord + vec2( srcPx.x,      0.0)).rgb);
    float lbl = luma(texture(uTexture, vTexCoord + vec2(-srcPx.x,  srcPx.y)).rgb);
    float lbc = luma(texture(uTexture, vTexCoord + vec2(     0.0,  srcPx.y)).rgb);
    float lbr = luma(texture(uTexture, vTexCoord + vec2( srcPx.x,  srcPx.y)).rgb);

    float gx = (-ltl - 2.0 * lml - lbl + ltr + 2.0 * lmr + lbr) * 0.25;
    float gy = (-ltl - 2.0 * ltc - ltr + lbl + 2.0 * lbc + lbr) * 0.25;
    float gradLen = sqrt(gx * gx + gy * gy);

    // Aplats / zones sans contour : sortie directe (0 calcul supplémentaire, 0 grain amplifié)
    if (gradLen < 0.035) {
        fragColor = dithered(mc);
        return;
    }

    float lC = luma(mc);
    highp vec2 normal = vec2(gx, gy) / max(gradLen, 1e-4);
    highp vec2 tangent = vec2(-normal.y, normal.x);
    highp vec2 tStep = tangent * srcPx;
    highp vec2 nStep = normal * srcPx;

    // 2. Lissage directionnel le long de la tangente (anti-escaliers, préserve pointes/hachures)
    vec3 t1a = texture(uTexture, vTexCoord + tStep * 0.65).rgb;
    vec3 t1b = texture(uTexture, vTexCoord - tStep * 0.65).rgb;
    vec3 t2a = texture(uTexture, vTexCoord + tStep * 1.35).rgb;
    vec3 t2b = texture(uTexture, vTexCoord - tStep * 1.35).rgb;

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
    vec3 n1 = texture(uTexture, vTexCoord + nStep).rgb;
    vec3 n2 = texture(uTexture, vTexCoord - nStep).rgb;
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

    fragColor = dithered(outCol);
}
