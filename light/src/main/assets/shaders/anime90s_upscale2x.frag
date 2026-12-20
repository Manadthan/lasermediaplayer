#version 300 es
precision mediump float;

// =============================================================================
// anime90s_upscale2x.frag — FEAT-036 S1 : passe 2× (1440×960) du profil
// « Anime 90s » de LMP Light, optimisée Adreno 530 (ALU en mediump FP16,
// coordonnées de texture en highp).
// Reconstruit les diagonales et affine les traits d'encre 16 mm à double
// résolution en une seule passe RGBA8 avec clamp strict anti-ringing.
// =============================================================================

uniform sampler2D uTexture;
uniform highp vec2 uSourceSize; // (largeur, hauteur) de la source 1× (ex. 720, 480)

in highp vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    // Pas d'un pixel dans la grille 2x (= 0.5 texel source)
    highp vec2 px = 0.5 / max(uSourceSize, vec2(1.0));

    vec3 tl = texture(uTexture, clamp(vTexCoord + vec2(-px.x, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 tc = texture(uTexture, clamp(vTexCoord + vec2(  0.0, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 tr = texture(uTexture, clamp(vTexCoord + vec2( px.x, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 ml = texture(uTexture, clamp(vTexCoord + vec2(-px.x,   0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 mc = texture(uTexture, vTexCoord).rgb;
    vec3 mr = texture(uTexture, clamp(vTexCoord + vec2( px.x,   0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 bl = texture(uTexture, clamp(vTexCoord + vec2(-px.x,  px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 bc = texture(uTexture, clamp(vTexCoord + vec2(  0.0,  px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 br = texture(uTexture, clamp(vTexCoord + vec2( px.x,  px.y), vec2(0.0), vec2(1.0))).rgb;

    float ltl = luma(tl); float ltc = luma(tc); float ltr = luma(tr);
    float lml = luma(ml); float lmc = luma(mc); float lmr = luma(mr);
    float lbl = luma(bl); float lbc = luma(bc); float lbr = luma(br);

    // Gradient de Sobel à résolution 2x (direction des traits d'animation)
    float gx = -ltl - 2.0 * lml - lbl + ltr + 2.0 * lmr + lbr;
    float gy = -ltl - 2.0 * ltc - ltr + lbl + 2.0 * lbc + lbr;
    float gradMag = clamp(sqrt(gx * gx + gy * gy), 0.0, 1.0);

    // 1. Plus sombre des 8 voisins (affinement du cœur des traits noirs)
    vec3 darkest = mc;
    float minL = lmc;
    if (ltc < minL) { minL = ltc; darkest = tc; }
    if (lbc < minL) { minL = lbc; darkest = bc; }
    if (lml < minL) { minL = lml; darkest = ml; }
    if (lmr < minL) { minL = lmr; darkest = mr; }
    if (ltl < minL) { minL = ltl; darkest = tl; }
    if (ltr < minL) { minL = ltr; darkest = tr; }
    if (lbl < minL) { minL = lbl; darkest = bl; }
    if (lbr < minL) { minL = lbr; darkest = br; }

    // 2. Plus clair des 4 voisins cardinaux (nettoyage halo/flou côté aplat)
    vec3 brightest = mc;
    float maxL = lmc;
    if (ltc > maxL) { maxL = ltc; brightest = tc; }
    if (lbc > maxL) { maxL = lbc; brightest = bc; }
    if (lml > maxL) { maxL = lml; brightest = ml; }
    if (lmr > maxL) { maxL = lmr; brightest = mr; }

    float avgL = 0.25 * (ltc + lbc + lml + lmr);
    float lineWeight = smoothstep(0.05, 0.28, gradMag);

    vec3 outCol = mc;
    if (lmc < avgL) {
        // Sur un trait sombre : affiner vers le cœur du trait à résolution 2x
        outCol = mix(mc, darkest, lineWeight * 0.55);
    } else if (gradMag > 0.08 && (maxL - minL) > 0.12) {
        // Bordure claire d'un trait : repousser le flou optique et les escaliers 2x
        outCol = mix(mc, brightest, lineWeight * 0.40);
    }

    // Netteté adaptative 2× sur les contours (0 lecture de texture en plus, masquée sur les aplats pour ne pas amplifier le grain)
    float localSpan = maxL - minL;
    float edgeMask = smoothstep(0.06, 0.20, localSpan);
    float lOut = luma(outCol);
    float sharpL = lOut + (lOut - avgL) * (0.55 * edgeMask);
    outCol = outCol + vec3(sharpL - lOut);

    // Clamp strict anti-ringing sur l'enveloppe 3×3
    vec3 mn = min(min(min(tl, tr), min(bl, br)), min(mc, min(min(tc, bc), min(ml, mr))));
    vec3 mx = max(max(max(tl, tr), max(bl, br)), max(mc, max(max(tc, bc), max(ml, mr))));
    outCol = clamp(outCol, mn, mx);

    fragColor = vec4(outCol, 1.0);
}
