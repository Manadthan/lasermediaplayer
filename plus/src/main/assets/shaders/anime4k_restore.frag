#version 300 es
precision highp float;

// =============================================================================
// anime4k_restore.frag — Passe 2B : Restauration Anime4K légère (Animation 16 mm)
// Affine et restaure les traits d'encre floutés par le transfert télécinéma
// tout en supprimant le bruit moustique autour des contours sans effacer le grain.
// =============================================================================

uniform sampler2D uInputTex;
uniform vec2 uSourceSize;

in vec2 vTexCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec2 px = 1.0 / max(uSourceSize, vec2(1.0));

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

    // Gradient de Sobel pour la direction des traits d'animation
    float gx = -ltl - 2.0 * lml - lbl + ltr + 2.0 * lmr + lbr;
    float gy = -ltl - 2.0 * ltc - ltr + lbl + 2.0 * lbc + lbr;
    float gradMag = clamp(sqrt(gx * gx + gy * gy), 0.0, 1.0);

    // 1. Poussée vers le voisin le plus sombre sur les bords de traits (affinement Anime4K)
    vec3 darkest = mc;
    float minL = lmc;
    if (ltc < minL) { minL = ltc; darkest = tc; }
    if (lbc < minL) { minL = lbc; darkest = bc; }
    if (lml < minL) { minL = lml; darkest = ml; }
    if (lmr < minL) { minL = lmr; darkest = mr; }

    // 2. Poussée vers la couleur la plus propre du même côté du trait (anti-mosquito / défloutage)
    vec3 brightest = mc;
    float maxL = lmc;
    if (ltc > maxL) { maxL = ltc; brightest = tc; }
    if (lbc > maxL) { maxL = lbc; brightest = bc; }
    if (lml > maxL) { maxL = lml; brightest = ml; }
    if (lmr > maxL) { maxL = lmr; brightest = mr; }

    // Détection trait noir : centre plus sombre que la moyenne locale avec fort gradient
    float avgL = 0.25 * (ltc + lbc + lml + lmr);
    float lineWeight = smoothstep(0.08, 0.35, gradMag);

    vec3 outCol = mc;
    if (lmc < avgL) {
        // Sur un trait sombre : affiner légèrement vers le cœur du trait
        outCol = mix(mc, darkest, lineWeight * 0.28);
    } else if (gradMag > 0.12 && (maxL - minL) > 0.18) {
        // En bordure claire d'un trait : repousser légèrement le flou/halo MPEG-2
        outCol = mix(mc, brightest, lineWeight * 0.18);
    }

    // Clamp strict anti-ringing
    vec3 mn = min(mc, min(min(tc, bc), min(ml, mr)));
    vec3 mx = max(mc, max(max(tc, bc), max(ml, mr)));
    outCol = clamp(outCol, mn, mx);

    fragColor = vec4(outCol, 1.0);
}
