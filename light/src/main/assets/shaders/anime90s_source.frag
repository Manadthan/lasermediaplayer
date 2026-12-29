#version 300 es
precision mediump float;

// =============================================================================
// anime90s_source.frag — FEAT-036 S1 / FEAT-093 S1-S2 : passe SOURCE (720×480)
// du profil « Anime 90s » de LMP Light, optimisée Adreno 530 (ALU en mediump FP16,
// coordonnées de texture en highp) :
//   1. Deblocking MPEG-2 léger aligné sur la grille 8×8 de la source, dosé par le quantificateur (FEAT-100 S1)
//   2. Debanding spatial stochastique (4 taps symétriques, préserve les traits)
//   3. Netteté chrominance 4:2:0 guidée par la luminance (réduit le bavage R/B)
//   4. Point noir, gain RVB, gamut SMPTE-C -> sRGB, gamma (pow fusionné) et saturation
//   5. Canal alpha (1 bit / 2 bits compatible RGB10_A2) : 0.0 sur aplat sûr, 1.0
//      près d'un contour -> permet à anime90s_upscale2x de court-circuiter le Sobel.
// FEAT-064 — `#define WIDE` (images entrelacées) : lissage large contre le grain.
// FEAT-101 — `#define STRONG` avec WIDE (grain « Fort ») : second anneau de lissage ; bords de blocs traités avant.
// FEAT-065 — `#define VERTICAL` (disques mous verticalement) : accentuation verticale.
// =============================================================================

uniform sampler2D uTexture;
uniform highp vec2 uSourceSize;   // (largeur, hauteur) source (ex. 720, 480)
uniform highp vec2 uTexelStep;    // (1/largeur, 1/hauteur)
uniform float uDeblockStrength;   // 0.0 .. 1.0
uniform float uDebandStrength;    // 0.0 .. 1.0
uniform float uChromaSharpen;     // 0.0 .. 1.0
uniform int uUseColor;
uniform vec3 uColorGain;
uniform float uBlackLift;
uniform float uGamma;
uniform float uSaturation;
uniform int uUseGamut;
uniform mat3 uGamutMatrix;        // SMPTE-C -> sRGB
uniform int uBt709;               // FEAT-094 S2 : 0 = BT.601 (SD), 1 = BT.709
uniform int uHasQuant;            // FEAT-100 S1 : 1 = uQuant est renseignée
uniform sampler2D uQuant;         // un point par macrobloc : quantificateur MPEG-2 (1 fin .. 112 grossier)
uniform highp vec2 uQuantRow;     // hauteur dans uQuant = x × hauteur ici + y (sens des lignes de la texture)

in highp vec2 vTexCoord;
out vec4 fragColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
// Seuil conservateur (< 0.035 en 2×) : garantit que tout pixel proche d'un contour reste à alpha=1.0
const float EDGE_FLAG_THRESH = 0.015;

float hash12(highp vec2 p) {
    highp vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

// 1. Deblocking MPEG-2 léger aligné sur la grille 8x8 de la source
vec3 applyDeblock(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    highp vec2 srcPos = uv * uSourceSize;
    highp vec2 mod8 = mod(srcPos, 8.0);
    float nearX = (mod8.x < 1.0) ? -1.0 : ((mod8.x > 7.0) ? 1.0 : 0.0);
    float nearY = (mod8.y < 1.0) ? -1.0 : ((mod8.y > 7.0) ? 1.0 : 0.0);

    vec3 outCol = col;
    float thresh = mix(0.035, 0.095, strength);

    if (nearX != 0.0) {
        vec3 neighbor = texture(uTexture, uv + vec2(nearX * px.x, 0.0)).rgb;
        vec3 diff = abs(outCol - neighbor);
        float maxDiff = max(diff.r, max(diff.g, diff.b));
        if (maxDiff < thresh) {
            float w = (1.0 - maxDiff / thresh) * 0.42 * strength;
            outCol = mix(outCol, neighbor, w);
        }
    }
    if (nearY != 0.0) {
        vec3 neighbor = texture(uTexture, uv + vec2(0.0, nearY * px.y)).rgb;
        vec3 diff = abs(outCol - neighbor);
        float maxDiff = max(diff.r, max(diff.g, diff.b));
        if (maxDiff < thresh) {
            float w = (1.0 - maxDiff / thresh) * 0.42 * strength;
            outCol = mix(outCol, neighbor, w);
        }
    }
    return outCol;
}

// 1b. FEAT-041 S2 / FEAT-093 S2 — débruitage bilatéral 3×3 sur aplats (réutilise n, s, w, e)
// FEAT-100 S1 — ce que la compression a abîmé, d'après le quantificateur : sous Q_FINE le bloc est presque intact (ni bord de bloc
// à effacer, ni bruit autour des traits : le lissage y épargne le dessin), au-delà de Q_COARSE il est grossier (bords plus effacés).
const float Q_FINE = 6.0;
const float Q_COARSE = 20.0;
const float DEBLOCK_COARSE = 2.0;
const float KEEP = 85.0;            // sélectivité du lissage : un voisin différent compte peu
const float KEEP_FINE = 3000.0;     // la même près d'un trait (pente LINE_FROM à LINE_TO) dans un bloc fin
const float LINE_FROM = 0.004;
const float LINE_TO = 0.03;
vec3 applyFlatDenoise(highp vec2 uv, vec3 col, highp vec2 px, float strength, float fine,
                      vec3 n, vec3 s, vec3 w, vec3 e, out float edgeFlag) {
    vec3 nw = texture(uTexture, uv + vec2(-px.x, -px.y)).rgb;
    vec3 ne = texture(uTexture, uv + vec2( px.x, -px.y)).rgb;
    vec3 sw = texture(uTexture, uv + vec2(-px.x,  px.y)).rgb;
    vec3 se = texture(uTexture, uv + vec2( px.x,  px.y)).rgb;

    // Gradient de Sobel 3×3 sur luminance : annule le grain aléatoire, reste élevé sur les vrais traits d'encre
    float lnw = dot(nw, LUMA), ln = dot(n, LUMA), lne = dot(ne, LUMA);
    float lw  = dot(w,  LUMA),                     le  = dot(e, LUMA);
    float lsw = dot(sw, LUMA), ls = dot(s, LUMA), lse = dot(se, LUMA);
    float gx = (-lnw - 2.0 * lw - lsw + lne + 2.0 * le + lse) * 0.25;
    float gy = (-lnw - 2.0 * ln - lne + lsw + 2.0 * ls + lse) * 0.25;
    float grad = sqrt(gx * gx + gy * gy);
    edgeFlag = (grad >= EDGE_FLAG_THRESH) ? 1.0 : 0.0;

    float flatMask = 1.0 - smoothstep(0.065, 0.165, grad);
    if (flatMask <= 0.001) return col;
    float keep = mix(KEEP, KEEP_FINE, fine * smoothstep(LINE_FROM, LINE_TO, grad));

    vec3 dn  = n  - col; float wn  = 1.0 / (1.0 + dot(dn,  dn)  * keep);
    vec3 ds  = s  - col; float ws  = 1.0 / (1.0 + dot(ds,  ds)  * keep);
    vec3 dw  = w  - col; float ww  = 1.0 / (1.0 + dot(dw,  dw)  * keep);
    vec3 de  = e  - col; float we  = 1.0 / (1.0 + dot(de,  de)  * keep);
    vec3 dnw = nw - col; float wnw = 0.7 / (1.0 + dot(dnw, dnw) * keep);
    vec3 dne = ne - col; float wne = 0.7 / (1.0 + dot(dne, dne) * keep);
    vec3 dsw = sw - col; float wsw = 0.7 / (1.0 + dot(dsw, dsw) * keep);
    vec3 dse = se - col; float wse = 0.7 / (1.0 + dot(dse, dse) * keep);

    float wSum = 1.0 + wn + ws + ww + we + wnw + wne + wsw + wse;
    vec3 bilat = (col + n * wn + s * ws + w * ww + e * we + nw * wnw + ne * wne + sw * wsw + se * wse) / wSum;
    return mix(col, bilat, flatMask * clamp(strength * 1.25, 0.0, 0.90));
}

// 2. Debanding spatial stochastique (4 taps symétriques : lisse aplats et grain léger, préserve les traits)
vec3 applySpatialDeband(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    highp vec2 seed = uv * uSourceSize;
    float angle = hash12(seed) * 6.2831853;
    float radius = mix(4.0, 12.0, hash12(seed + 37.1)) * mix(0.6, 1.0, strength);

    highp vec2 dir = vec2(cos(angle), sin(angle)) * radius * px;
    highp vec2 ortho = vec2(-dir.y, dir.x);

    vec3 s0 = texture(uTexture, uv + dir).rgb;
    vec3 s1 = texture(uTexture, uv - dir).rgb;
    vec3 s2 = texture(uTexture, uv + ortho).rgb;
    vec3 s3 = texture(uTexture, uv - ortho).rgb;

    vec3 avg = 0.25 * (s0 + s1 + s2 + s3);
    vec3 diff = abs(col - avg);
    float maxDiff = max(diff.r, max(diff.g, diff.b));
    float threshold = mix(0.020, 0.055, strength);

    float factor = clamp(1.0 - maxDiff / threshold, 0.0, 1.0);
    return mix(col, avg, factor * strength * 0.85);
}

// 3. Netteté chroma 4:2:0 guidée par la luminance (réduit le bavage rouge/bleu, BT.601 ou BT.709)
vec3 rgbToYcbcr(vec3 c) {
    if (uBt709 != 0) {
        float y  =  0.212600 * c.r + 0.715200 * c.g + 0.072200 * c.b;
        float cb = -0.114572 * c.r - 0.385428 * c.g + 0.500000 * c.b;
        float cr =  0.500000 * c.r - 0.454153 * c.g - 0.045847 * c.b;
        return vec3(y, cb, cr);
    }
    float y  =  0.299 * c.r + 0.587 * c.g + 0.114 * c.b;
    float cb = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b;
    float cr =  0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b;
    return vec3(y, cb, cr);
}

vec3 ycbcrToRgb(vec3 ycc) {
    if (uBt709 != 0) {
        float r = ycc.x + 1.574800 * ycc.z;
        float g = ycc.x - 0.187324 * ycc.y - 0.468124 * ycc.z;
        float b = ycc.x + 1.855600 * ycc.y;
        return clamp(vec3(r, g, b), 0.0, 1.0);
    }
    float r = ycc.x + 1.402 * ycc.z;
    float g = ycc.x - 0.344136 * ycc.y - 0.714136 * ycc.z;
    float b = ycc.x + 1.772 * ycc.y;
    return clamp(vec3(r, g, b), 0.0, 1.0);
}

vec3 applyChromaSharpenSamples(vec3 col, vec3 texN, vec3 texS, vec3 texW, vec3 texE, float strength) {
    vec3 yccC = rgbToYcbcr(col);
    vec3 yccN = rgbToYcbcr(texN);
    vec3 yccS = rgbToYcbcr(texS);
    vec3 yccW = rgbToYcbcr(texW);
    vec3 yccE = rgbToYcbcr(texE);

    float wN = 1.0 / (0.015 + abs(yccC.x - yccN.x));
    float wS = 1.0 / (0.015 + abs(yccC.x - yccS.x));
    float wW = 1.0 / (0.015 + abs(yccC.x - yccW.x));
    float wE = 1.0 / (0.015 + abs(yccC.x - yccE.x));
    float wSum = wN + wS + wW + wE;

    vec2 guidedChroma = (yccN.yz * wN + yccS.yz * wS + yccW.yz * wW + yccE.yz * wE) / wSum;
    vec2 sharpenedChroma = yccC.yz + (yccC.yz - guidedChroma) * (0.45 * strength);
    float lumaEdge = clamp(
        (abs(yccC.x - yccN.x) + abs(yccC.x - yccS.x) + abs(yccC.x - yccW.x) + abs(yccC.x - yccE.x)) * 2.5,
        0.0, 1.0
    );
    vec2 finalChroma = mix(sharpenedChroma, guidedChroma, lumaEdge * 0.65 * strength);
    return ycbcrToRgb(vec3(yccC.x, finalChroma));
}

#ifdef WIDE
const float LINE = 450.0;          // un voisin écarté de ≈ 12/255 en luminance est un trait, pas du grain
const float COLOR = 0.03;          // la couleur compte peu : ce grain est surtout coloré
const float CORNER = 1.5;
const float FAR = 3.5;

// 1 pour du grain (≈ 3/255), presque 0 pour un trait
float alike(vec3 diff) {
    float dl = dot(diff, LUMA);
    float k = min((3.0 * dl * dl + COLOR * dot(diff, diff)) * LINE, 200.0);
    return 1.0 / (1.0 + k * k);
}

#ifdef STRONG
const float FAR_LINE = 2.5;        // plus strict loin du point : sinon des hachures fines s'effacent (80 % gardés, 91 % ainsi)
float alikeFar(vec3 diff) {
    float dl = dot(diff, LUMA);
    float k = min((3.0 * dl * dl + COLOR * dot(diff, diff)) * LINE * FAR_LINE, 200.0);
    return 1.0 / (1.0 + k * k);
}
#endif

vec3 near(highp vec2 offset) { return texture(uTexture, vTexCoord + offset * uTexelStep).rgb; }

vec3 cleanWide(vec3 col, out float edgeFlag) {
    // Diagonales entre quatre pixels, croix à 2 pixels
    vec3 nw = near(vec2(-1.5, -1.5)), ne = near(vec2(1.5, -1.5)), sw = near(vec2(-1.5, 1.5)), se = near(vec2(1.5, 1.5));
    vec3 n = near(vec2(0.0, -2.0)), s = near(vec2(0.0, 2.0)), w = near(vec2(-2.0, 0.0)), e = near(vec2(2.0, 0.0));
    float lnw = dot(nw, LUMA), lne = dot(ne, LUMA), lsw = dot(sw, LUMA), lse = dot(se, LUMA);
    vec2 g = 0.25 * vec2(lne + lse - lnw - lsw + 2.0 * dot(e - w, LUMA), lsw + lse - lnw - lne + 2.0 * dot(s - n, LUMA));
    float grad = length(g);
    edgeFlag = (grad >= EDGE_FLAG_THRESH) ? 1.0 : 0.0;
    float flatMask = 1.0 - smoothstep(0.065, 0.165, grad);

    vec3 clean = col;
    if (flatMask > 0.0) {
        vec4 sum = vec4(col, 1.0);
        sum += vec4(n, 1.0) * alike(n - col) + vec4(s, 1.0) * alike(s - col) + vec4(w, 1.0) * alike(w - col) + vec4(e, 1.0) * alike(e - col);
        sum += CORNER * (vec4(nw, 1.0) * alike(nw - col) + vec4(ne, 1.0) * alike(ne - col) + vec4(sw, 1.0) * alike(sw - col) + vec4(se, 1.0) * alike(se - col));
        vec3 f0 = near(vec2(3.5, 1.5)), f1 = near(vec2(-1.5, 3.5)), f2 = near(vec2(-3.5, -1.5)), f3 = near(vec2(1.5, -3.5));
        sum += FAR * (vec4(f0, 1.0) * alike(f0 - col) + vec4(f1, 1.0) * alike(f1 - col) + vec4(f2, 1.0) * alike(f2 - col) + vec4(f3, 1.0) * alike(f3 - col));
#ifdef STRONG
        f0 = near(vec2(1.5, 6.5)); f1 = near(vec2(-6.5, 1.5)); f2 = near(vec2(-1.5, -6.5)); f3 = near(vec2(6.5, -1.5));
        sum += FAR * (vec4(f0, 1.0) * alikeFar(f0 - col) + vec4(f1, 1.0) * alikeFar(f1 - col) + vec4(f2, 1.0) * alikeFar(f2 - col) + vec4(f3, 1.0) * alikeFar(f3 - col));
        f0 = near(vec2(5.5, 4.5)); f1 = near(vec2(-4.5, 5.5)); f2 = near(vec2(-5.5, -4.5)); f3 = near(vec2(4.5, -5.5));
        sum += FAR * (vec4(f0, 1.0) * alikeFar(f0 - col) + vec4(f1, 1.0) * alikeFar(f1 - col) + vec4(f2, 1.0) * alikeFar(f2 - col) + vec4(f3, 1.0) * alikeFar(f3 - col));
#endif
        clean = mix(col, sum.rgb / sum.a, 0.95 * flatMask);
    }
    if (flatMask < 1.0) {
        vec3 cn = texture(uTexture, vTexCoord + vec2(0.0, -uTexelStep.y)).rgb;
        vec3 cs = texture(uTexture, vTexCoord + vec2(0.0,  uTexelStep.y)).rgb;
        vec3 cw = texture(uTexture, vTexCoord + vec2(-uTexelStep.x, 0.0)).rgb;
        vec3 ce = texture(uTexture, vTexCoord + vec2( uTexelStep.x, 0.0)).rgb;
        clean = mix(applyChromaSharpenSamples(clean, cn, cs, cw, ce, uChromaSharpen), clean, flatMask);
    }
    return clean;
}
#endif

#ifdef VERTICAL
uniform float uVertical;           // 0.0 .. 1.7

// FEAT-094 S3 : accentuation verticale directionnelle (pondérée par la verticalité du contour |gy| / (|gx| + |gy|)
// pour éviter les petites marches sur les lignes presque horizontales/obliques et contenir le halo sur Kai).
vec3 sharpenVertical(float c, float n1, float s1, float w1, float e1, vec3 clean, inout float edgeFlag) {
    float n2 = dot(texture(uTexture, vTexCoord - vec2(0.0, 2.0 * uTexelStep.y)).rgb, LUMA);
    float s2 = dot(texture(uTexture, vTexCoord + vec2(0.0, 2.0 * uTexelStep.y)).rgb, LUMA);
    float d = c - 0.25 * c - 0.1875 * (n1 + s1 + n2 + s2);
    float w = smoothstep(0.006, 0.018, abs(d));
    float gv = abs(s1 - n1);
    float gh = abs(e1 - w1);
    float dirWeight = smoothstep(0.30, 0.70, gv / max(gv + gh, 1e-4));
    w *= dirWeight;
    if (w > 0.0) edgeFlag = 1.0;
    d *= w;
    float l = dot(clean, LUMA);
    float low = min(min(n1, s1), min(n2, s2));
    float high = max(max(n1, s1), max(n2, s2));
    float margin = 0.08 * (high - low) + 0.012;                  // bornes vers l'intérieur : réduire la marge augmente le halo
    low = min(l, low + margin);
    high = max(l, high - margin);
    return clamp(clean + clamp(l + uVertical * d, low, high) - l, 0.0, 1.0);
}
#endif

void main() {
    vec3 col = texture(uTexture, vTexCoord).rgb;
    float edgeFlag = 1.0;
#ifdef VERTICAL
    float raw = dot(col, LUMA);
#endif

#ifdef WIDE
#ifdef STRONG
    // Image entrelacée : uDeblockStrength = 0, ses blocs ne sont plus alignés après reconstruction
    float blocks = uDeblockStrength;
    if (blocks > 0.001 && uHasQuant != 0) {
        blocks *= DEBLOCK_COARSE * smoothstep(Q_FINE, Q_COARSE, 255.0 * texture(uQuant, vec2(vTexCoord.x, vTexCoord.y * uQuantRow.x + uQuantRow.y)).r);
    }
    if (blocks > 0.001) col = applyDeblock(vTexCoord, col, uTexelStep, blocks);
#endif
    col = cleanWide(col, edgeFlag);
#else
    float deblock = uDeblockStrength;
    float fine = 0.0;
    if (uHasQuant != 0) {
        float coarse = smoothstep(Q_FINE, Q_COARSE, 255.0 * texture(uQuant, vec2(vTexCoord.x, vTexCoord.y * uQuantRow.x + uQuantRow.y)).r);
        fine = 1.0 - coarse;
        deblock *= DEBLOCK_COARSE * coarse;
    }
    if (deblock > 0.001) {
        col = applyDeblock(vTexCoord, col, uTexelStep, deblock);
    }
    bool needCardinals = (uDebandStrength > 0.001) || (uChromaSharpen > 0.001);
#ifdef VERTICAL
    needCardinals = true;
#endif
    vec3 texN = vec3(0.0), texS = vec3(0.0), texW = vec3(0.0), texE = vec3(0.0);
    if (needCardinals) {
        texN = texture(uTexture, vTexCoord + vec2(0.0, -uTexelStep.y)).rgb;
        texS = texture(uTexture, vTexCoord + vec2(0.0,  uTexelStep.y)).rgb;
        texW = texture(uTexture, vTexCoord + vec2(-uTexelStep.x, 0.0)).rgb;
        texE = texture(uTexture, vTexCoord + vec2( uTexelStep.x, 0.0)).rgb;
    }
    if (uDebandStrength > 0.001) {
        col = applyFlatDenoise(vTexCoord, col, uTexelStep, uDebandStrength, fine, texN, texS, texW, texE, edgeFlag);
        col = applySpatialDeband(vTexCoord, col, uTexelStep, uDebandStrength);
    }
    if (uChromaSharpen > 0.001) {
        col = applyChromaSharpenSamples(col, texN, texS, texW, texE, uChromaSharpen);
    }
#endif

#ifdef VERTICAL
#ifdef WIDE
    float vN1 = dot(texture(uTexture, vTexCoord - vec2(0.0, uTexelStep.y)).rgb, LUMA);
    float vS1 = dot(texture(uTexture, vTexCoord + vec2(0.0, uTexelStep.y)).rgb, LUMA);
    float vW1 = dot(texture(uTexture, vTexCoord - vec2(uTexelStep.x, 0.0)).rgb, LUMA);
    float vE1 = dot(texture(uTexture, vTexCoord + vec2(uTexelStep.x, 0.0)).rgb, LUMA);
#else
    float vN1 = dot(texN, LUMA);
    float vS1 = dot(texS, LUMA);
    float vW1 = dot(texW, LUMA);
    float vE1 = dot(texE, LUMA);
#endif
    col = sharpenVertical(raw, vN1, vS1, vW1, vE1, col, edgeFlag);
#endif

    if (uUseColor != 0) {
        col = clamp((col + uBlackLift) / max(1.0 + uBlackLift, 0.5), 0.0, 1.0);
        col = clamp(col * uColorGain, 0.0, 1.0);
    }

    // FEAT-093 S2 : fusion pow(lin, 1/2.2) et pow(col, uGamma) en un seul pow(lin, uGamma / 2.2)
    if (uUseGamut != 0) {
        vec3 lin = pow(max(col, vec3(1e-4)), vec3(2.2));
        lin = clamp(uGamutMatrix * lin, 0.0, 1.0);
        col = pow(max(lin, vec3(1e-4)), vec3((uUseColor != 0 ? uGamma : 1.0) / 2.2));
    } else if (uUseColor != 0) {
        col = pow(max(col, vec3(1e-4)), vec3(uGamma));
    }

    if (uUseColor != 0) {
        float luma = dot(col, LUMA);
        col = clamp(mix(vec3(luma), col, uSaturation), 0.0, 1.0);
    }

    fragColor = vec4(col, edgeFlag);
}
