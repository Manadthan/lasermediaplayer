#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;

// =============================================================================
// preprocess.frag — Passe 1 (résolution source DVD, ex. 720x480 / 720x576)
// Overscan H/V + Deblocking MPEG-2 8x8 + Debanding spatial + Chroma Sharpen
// =============================================================================

uniform samplerExternalOES uTexture;
uniform vec2 uSourceSize;         // ex: (720.0, 480.0) ou (720.0, 576.0)
uniform vec2 uOverscan;           // (overscanX, overscanY), forcé à (0,0) dans les menus DVD
uniform float uDeblockStrength;   // 0.0 .. 1.0 (lissage frontières macroblocs 8x8)
uniform float uDebandStrength;    // 0.0 .. 1.0 (debanding spatial type mpv/f3kdb)
uniform float uChromaSharpen;     // 0.0 .. 1.0 (netteté chroma 4:2:0 guidée par la luma)

in vec2 vTexCoord;
out vec4 fragColor;

vec2 applyOverscan(vec2 uv, vec2 overscan) {
    vec2 scale = vec2(1.0) - 2.0 * overscan;
    return uv * scale + overscan;
}

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

// Deblocking MPEG-2 léger aligné sur la grille 8x8 de la source
vec3 applyDeblock(vec2 uv, vec3 col, vec2 px, float strength) {
    vec2 srcPos = uv * uSourceSize;
    vec2 mod8 = mod(srcPos, 8.0);

    // Distance à une frontière de bloc 8x8 (côté 0 ou côté 7)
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

// Debanding spatial stochastique (4 taps symétriques, préserve les contours et le grain fin)
vec3 applySpatialDeband(vec2 uv, vec3 col, vec2 px, float strength) {
    float angle = hash12(uv * uSourceSize) * 6.2831853;
    float radius = mix(4.0, 12.0, hash12(uv * uSourceSize + 37.1)) * mix(0.6, 1.0, strength);

    vec2 dir = vec2(cos(angle), sin(angle)) * radius * px;
    vec2 ortho = vec2(-dir.y, dir.x);

    vec3 s0 = texture(uTexture, clamp(uv + dir, vec2(0.0), vec2(1.0))).rgb;
    vec3 s1 = texture(uTexture, clamp(uv - dir, vec2(0.0), vec2(1.0))).rgb;
    vec3 s2 = texture(uTexture, clamp(uv + ortho, vec2(0.0), vec2(1.0))).rgb;
    vec3 s3 = texture(uTexture, clamp(uv - ortho, vec2(0.0), vec2(1.0))).rgb;

    vec3 avg = 0.25 * (s0 + s1 + s2 + s3);
    vec3 diff = abs(col - avg);
    float maxDiff = max(diff.r, max(diff.g, diff.b));
    float threshold = mix(0.020, 0.055, strength);

    // Lisse uniquement les aplats/dégradés sous le seuil (les traits noirs d'animation sont préservés)
    float factor = clamp(1.0 - maxDiff / threshold, 0.0, 1.0);
    return mix(col, avg, factor * strength * 0.85);
}

// Netteté chroma 4:2:0 guidée par la luminance (réduit le chroma bleeding rouge/bleu)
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

vec3 applyChromaSharpen(vec2 uv, vec3 col, vec2 px, float strength) {
    vec3 yccC = rgbToYcbcr(col);
    vec3 yccN = rgbToYcbcr(texture(uTexture, uv + vec2(0.0, -px.y)).rgb);
    vec3 yccS = rgbToYcbcr(texture(uTexture, uv + vec2(0.0,  px.y)).rgb);
    vec3 yccW = rgbToYcbcr(texture(uTexture, uv + vec2(-px.x, 0.0)).rgb);
    vec3 yccE = rgbToYcbcr(texture(uTexture, uv + vec2( px.x, 0.0)).rgb);

    // Poids inversement proportionnels à l'écart de luminance : la chroma suit les contours luma
    float wN = 1.0 / (0.015 + abs(yccC.x - yccN.x));
    float wS = 1.0 / (0.015 + abs(yccC.x - yccS.x));
    float wW = 1.0 / (0.015 + abs(yccC.x - yccW.x));
    float wE = 1.0 / (0.015 + abs(yccC.x - yccE.x));
    float wSum = wN + wS + wW + wE;

    vec2 guidedChroma = (yccN.yz * wN + yccS.yz * wS + yccW.yz * wW + yccE.yz * wE) / wSum;
    vec2 sharpenedChroma = yccC.yz + (yccC.yz - guidedChroma) * (0.45 * strength);
    // Remplacement doux vers la chroma guidée sur les transitions de luminance
    float lumaEdge = clamp(
        (abs(yccC.x - yccN.x) + abs(yccC.x - yccS.x) + abs(yccC.x - yccW.x) + abs(yccC.x - yccE.x)) * 2.5,
        0.0, 1.0
    );
    vec2 finalChroma = mix(sharpenedChroma, guidedChroma, lumaEdge * 0.65 * strength);
    return ycbcrToRgb(vec3(yccC.x, finalChroma));
}

void main() {
    vec2 uv = applyOverscan(vTexCoord, uOverscan);
    vec2 px = 1.0 / max(uSourceSize, vec2(1.0));
    vec3 col = texture(uTexture, uv).rgb;

    if (uDeblockStrength > 0.001) {
        col = applyDeblock(uv, col, px, uDeblockStrength);
    }
    if (uDebandStrength > 0.001) {
        col = applySpatialDeband(uv, col, px, uDebandStrength);
    }
    if (uChromaSharpen > 0.001) {
        col = applyChromaSharpen(uv, col, px, uChromaSharpen);
    }

    fragColor = vec4(col, 1.0);
}
