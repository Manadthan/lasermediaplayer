#version 300 es
precision mediump float;

// =============================================================================
// anime90s_source.frag — FEAT-036 S1 : passe SOURCE (720×480) du profil
// « Anime 90s » de LMP Light, optimisée pour Adreno 530 (ALU en mediump FP16,
// coordonnées de texture en highp) :
//   1. Deblocking MPEG-2 léger aligné sur la grille 8×8 de la source
//   2. Debanding spatial stochastique (4 taps symétriques, préserve les traits)
//   3. Netteté chrominance 4:2:0 guidée par la luminance (réduit le bavage R/B)
//   4. Point noir, gain RVB, gamut SMPTE-C -> sRGB, gamma et saturation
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

in highp vec2 vTexCoord;
out vec4 fragColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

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
        vec3 neighbor = texture(uTexture, clamp(uv + vec2(nearX * px.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
        vec3 diff = abs(outCol - neighbor);
        float maxDiff = max(diff.r, max(diff.g, diff.b));
        if (maxDiff < thresh) {
            float w = (1.0 - maxDiff / thresh) * 0.42 * strength;
            outCol = mix(outCol, neighbor, w);
        }
    }
    if (nearY != 0.0) {
        vec3 neighbor = texture(uTexture, clamp(uv + vec2(0.0, nearY * px.y), vec2(0.0), vec2(1.0))).rgb;
        vec3 diff = abs(outCol - neighbor);
        float maxDiff = max(diff.r, max(diff.g, diff.b));
        if (maxDiff < thresh) {
            float w = (1.0 - maxDiff / thresh) * 0.42 * strength;
            outCol = mix(outCol, neighbor, w);
        }
    }
    return outCol;
}

// 1b. FEAT-041 S2 — débruitage bilatéral 3×3 (8 taps) sur aplats avec masque Sobel (nettoie le grain 16 mm
//     dans les aplats/peaux/ciels tout en préservant les traits d'encre et les frontières franches, FP16 à 720×480)
vec3 applyFlatDenoise(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    vec3 nw = texture(uTexture, clamp(uv + vec2(-px.x, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 n  = texture(uTexture, clamp(uv + vec2(  0.0, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 ne = texture(uTexture, clamp(uv + vec2( px.x, -px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 w  = texture(uTexture, clamp(uv + vec2(-px.x,   0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 e  = texture(uTexture, clamp(uv + vec2( px.x,   0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 sw = texture(uTexture, clamp(uv + vec2(-px.x,  px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 s  = texture(uTexture, clamp(uv + vec2(  0.0,  px.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 se = texture(uTexture, clamp(uv + vec2( px.x,  px.y), vec2(0.0), vec2(1.0))).rgb;

    // Gradient de Sobel 3×3 sur luminance : annule le grain aléatoire, reste élevé sur les vrais traits d'encre
    float lnw = dot(nw, LUMA), ln = dot(n, LUMA), lne = dot(ne, LUMA);
    float lw  = dot(w,  LUMA),                     le  = dot(e,  LUMA);
    float lsw = dot(sw, LUMA), ls = dot(s, LUMA), lse = dot(se, LUMA);
    float gx = (-lnw - 2.0 * lw - lsw + lne + 2.0 * le + lse) * 0.25;
    float gy = (-lnw - 2.0 * ln - lne + lsw + 2.0 * ls + lse) * 0.25;
    float grad = sqrt(gx * gx + gy * gy);

    float flatMask = 1.0 - smoothstep(0.065, 0.165, grad);
    if (flatMask <= 0.001) return col;

    vec3 dn  = n  - col; float wn  = 1.0 / (1.0 + dot(dn,  dn)  * 85.0);
    vec3 ds  = s  - col; float ws  = 1.0 / (1.0 + dot(ds,  ds)  * 85.0);
    vec3 dw  = w  - col; float ww  = 1.0 / (1.0 + dot(dw,  dw)  * 85.0);
    vec3 de  = e  - col; float we  = 1.0 / (1.0 + dot(de,  de)  * 85.0);
    vec3 dnw = nw - col; float wnw = 0.7 / (1.0 + dot(dnw, dnw) * 85.0);
    vec3 dne = ne - col; float wne = 0.7 / (1.0 + dot(dne, dne) * 85.0);
    vec3 dsw = sw - col; float wsw = 0.7 / (1.0 + dot(dsw, dsw) * 85.0);
    vec3 dse = se - col; float wse = 0.7 / (1.0 + dot(dse, dse) * 85.0);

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

    vec3 s0 = texture(uTexture, clamp(uv + dir, vec2(0.0), vec2(1.0))).rgb;
    vec3 s1 = texture(uTexture, clamp(uv - dir, vec2(0.0), vec2(1.0))).rgb;
    vec3 s2 = texture(uTexture, clamp(uv + ortho, vec2(0.0), vec2(1.0))).rgb;
    vec3 s3 = texture(uTexture, clamp(uv - ortho, vec2(0.0), vec2(1.0))).rgb;

    vec3 avg = 0.25 * (s0 + s1 + s2 + s3);
    vec3 diff = abs(col - avg);
    float maxDiff = max(diff.r, max(diff.g, diff.b));
    float threshold = mix(0.020, 0.055, strength);

    float factor = clamp(1.0 - maxDiff / threshold, 0.0, 1.0);
    return mix(col, avg, factor * strength * 0.85);
}

// 3. Netteté chroma 4:2:0 guidée par la luminance (réduit le bavage rouge/bleu)
vec3 rgbToYcbcr(vec3 c) {
    float y  =  0.299 * c.r + 0.587 * c.g + 0.114 * c.b;
    float cb = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b;
    float cr =  0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b;
    return vec3(y, cb, cr);
}

vec3 ycbcrToRgb(vec3 ycc) {
    float r = ycc.x + 1.402 * ycc.z;
    float g = ycc.x - 0.344136 * ycc.y - 0.714136 * ycc.z;
    float b = ycc.x + 1.772 * ycc.y;
    return clamp(vec3(r, g, b), 0.0, 1.0);
}

vec3 applyChromaSharpen(highp vec2 uv, vec3 col, highp vec2 px, float strength) {
    vec3 yccC = rgbToYcbcr(col);
    vec3 yccN = rgbToYcbcr(texture(uTexture, clamp(uv + vec2(0.0, -px.y), vec2(0.0), vec2(1.0))).rgb);
    vec3 yccS = rgbToYcbcr(texture(uTexture, clamp(uv + vec2(0.0,  px.y), vec2(0.0), vec2(1.0))).rgb);
    vec3 yccW = rgbToYcbcr(texture(uTexture, clamp(uv + vec2(-px.x, 0.0), vec2(0.0), vec2(1.0))).rgb);
    vec3 yccE = rgbToYcbcr(texture(uTexture, clamp(uv + vec2( px.x, 0.0), vec2(0.0), vec2(1.0))).rgb);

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

void main() {
    vec3 col = texture(uTexture, vTexCoord).rgb;

    if (uDeblockStrength > 0.001) {
        col = applyDeblock(vTexCoord, col, uTexelStep, uDeblockStrength);
    }
    if (uDebandStrength > 0.001) {
        col = applyFlatDenoise(vTexCoord, col, uTexelStep, uDebandStrength);
        col = applySpatialDeband(vTexCoord, col, uTexelStep, uDebandStrength);
    }
    if (uChromaSharpen > 0.001) {
        col = applyChromaSharpen(vTexCoord, col, uTexelStep, uChromaSharpen);
    }

    if (uUseColor != 0) {
        col = clamp((col + uBlackLift) / max(1.0 + uBlackLift, 0.5), 0.0, 1.0);
        col = clamp(col * uColorGain, 0.0, 1.0);
    }

    if (uUseGamut != 0) {
        vec3 lin = pow(max(col, vec3(1e-4)), vec3(2.2));
        lin = clamp(uGamutMatrix * lin, 0.0, 1.0);
        col = pow(max(lin, vec3(1e-4)), vec3(1.0 / 2.2));
    }

    if (uUseColor != 0) {
        col = pow(max(col, vec3(1e-4)), vec3(uGamma));
        float luma = dot(col, LUMA);
        col = clamp(mix(vec3(luma), col, uSaturation), 0.0, 1.0);
    }

    fragColor = vec4(col, 1.0);
}
