#version 300 es
precision highp float;

// =============================================================================
// anime4k_restore.frag — Anime4K léger ×2 (1 passe FBO à 2× la source, ex. 1440x960)
// Cible : Galaxy Tab S3 (Adreno 530) / mode économie batterie
// Reconstruit les diagonales et affine les traits d'encre 16 mm à double résolution
// en une seule passe RGBA8 sans FBO flottant.
// =============================================================================

uniform sampler2D uInputTex;
uniform vec2 uSourceSize;

in vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    // Pas d'un pixel dans la grille 2x (= 0.5 texel source) pour affiner à résolution doublée
    vec2 px = 0.5 / max(uSourceSize, vec2(1.0));

    vec3 tl = texture(uInputTex, vTexCoord + vec2(-px.x, -px.y)).rgb;
    vec3 tc = texture(uInputTex, vTexCoord + vec2(  0.0, -px.y)).rgb;
    vec3 tr = texture(uInputTex, vTexCoord + vec2( px.x, -px.y)).rgb;
    vec3 ml = texture(uInputTex, vTexCoord + vec2(-px.x,   0.0)).rgb;
    vec3 mc = texture(uInputTex, vTexCoord).rgb;
    vec3 mr = texture(uInputTex, vTexCoord + vec2( px.x,   0.0)).rgb;
    vec3 bl = texture(uInputTex, vTexCoord + vec2(-px.x,  px.y)).rgb;
    vec3 bc = texture(uInputTex, vTexCoord + vec2(  0.0,  px.y)).rgb;
    vec3 br = texture(uInputTex, vTexCoord + vec2( px.x,  px.y)).rgb;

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
    float lineWeight = smoothstep(0.06, 0.32, gradMag);

    vec3 outCol = mc;
    if (lmc < avgL) {
        // Sur un trait sombre : affiner vers le cœur du trait à résolution 2x
        outCol = mix(mc, darkest, lineWeight * 0.38);
    } else if (gradMag > 0.10 && (maxL - minL) > 0.16) {
        // Bordure claire d'un trait : repousser le flou optique et les escaliers 2x
        outCol = mix(mc, brightest, lineWeight * 0.26);
    }

    // Clamp strict anti-ringing
    vec3 mn = min(mc, min(min(tc, bc), min(ml, mr)));
    vec3 mx = max(mc, max(max(tc, bc), max(ml, mr)));
    outCol = clamp(outCol, mn, mx);

    fragColor = vec4(outCol, 1.0);
}
