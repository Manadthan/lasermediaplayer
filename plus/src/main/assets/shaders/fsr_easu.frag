#version 300 es
precision highp float;

// =============================================================================
// fsr_easu.frag — Passe 2A : AMD FSR 1.0 EASU (Edge-Adaptive Spatial Upsampling)
// Idéal pour les DVD Live-Action / Sitcoms (ex. Spin City, films PAL/NTSC)
// Reconstruit les diagonales sans crénelage avec anti-ringing strict (min/max 2x2)
// =============================================================================

uniform sampler2D uInputTex;
uniform vec2 uSourceSize;

in vec2 vTexCoord;
out vec4 fragColor;

float getLuma(vec3 c) {
    return dot(c, vec3(0.25, 0.5, 0.25));
}

void accumulateDir(
    inout vec2 dir,
    inout float len,
    vec2 pp,
    bool biS, bool biT, bool biU, bool biV,
    float lA, float lB, float lC, float lD, float lE
) {
    float w = 0.0;
    if (biS) w = (1.0 - pp.x) * (1.0 - pp.y);
    if (biT) w = pp.x * (1.0 - pp.y);
    if (biU) w = (1.0 - pp.x) * pp.y;
    if (biV) w = pp.x * pp.y;

    float dc = lD - lC;
    float cb = lC - lB;
    float lenX = max(abs(dc), abs(cb));
    lenX = (lenX > 1e-5) ? (1.0 / lenX) : 0.0;
    float dirX = lD - lB;
    dir.x += dirX * w;
    lenX = clamp(abs(dirX) * lenX, 0.0, 1.0);
    lenX *= lenX;
    len += lenX * w;

    float ec = lE - lC;
    float ca = lC - lA;
    float lenY = max(abs(ec), abs(ca));
    lenY = (lenY > 1e-5) ? (1.0 / lenY) : 0.0;
    float dirY = lE - lA;
    dir.y += dirY * w;
    lenY = clamp(abs(dirY) * lenY, 0.0, 1.0);
    lenY *= lenY;
    len += lenY * w;
}

void tap(
    inout vec3 aC,
    inout float aW,
    vec2 off,
    vec2 dir,
    vec2 len2,
    float lob,
    float clp,
    vec3 c
) {
    vec2 v = vec2(dot(off, dir), dot(off, vec2(-dir.y, dir.x)));
    v *= len2;
    float d2 = min(dot(v, v), clp);
    float wB = 0.4 * d2 - 1.0;
    float wA = lob * d2 - 1.0;
    wB *= wB;
    wA *= wA;
    wB = 1.5625 * wB - 0.5625;
    float w = wB * wA;
    aC += c * w;
    aW += w;
}

vec3 fetchTexel(vec2 base, vec2 offset, vec2 invSize) {
    return texture(uInputTex, clamp((base + offset) * invSize, vec2(0.0), vec2(1.0))).rgb;
}

void main() {
    vec2 texSize = max(uSourceSize, vec2(1.0));
    vec2 invSize = 1.0 / texSize;

    vec2 pp = vTexCoord * texSize - 0.5;
    vec2 fp = floor(pp);
    pp -= fp;
    vec2 base = fp + 0.5;

    // Voisinage 12-tap en croix étendue :
    //       b c
    //     e f g h
    //     i j k l
    //       n o
    vec3 b = fetchTexel(base, vec2( 0.0, -1.0), invSize);
    vec3 c = fetchTexel(base, vec2( 1.0, -1.0), invSize);
    vec3 e = fetchTexel(base, vec2(-1.0,  0.0), invSize);
    vec3 f = fetchTexel(base, vec2( 0.0,  0.0), invSize);
    vec3 g = fetchTexel(base, vec2( 1.0,  0.0), invSize);
    vec3 h = fetchTexel(base, vec2( 2.0,  0.0), invSize);
    vec3 i = fetchTexel(base, vec2(-1.0,  1.0), invSize);
    vec3 j = fetchTexel(base, vec2( 0.0,  1.0), invSize);
    vec3 k = fetchTexel(base, vec2( 1.0,  1.0), invSize);
    vec3 l = fetchTexel(base, vec2( 2.0,  1.0), invSize);
    vec3 n = fetchTexel(base, vec2( 0.0,  2.0), invSize);
    vec3 o = fetchTexel(base, vec2( 1.0,  2.0), invSize);

    float bL = getLuma(b); float cL = getLuma(c);
    float eL = getLuma(e); float fL = getLuma(f); float gL = getLuma(g); float hL = getLuma(h);
    float iL = getLuma(i); float jL = getLuma(j); float kL = getLuma(k); float lL = getLuma(l);
    float nL = getLuma(n); float oL = getLuma(o);

    vec2 dir = vec2(0.0);
    float len = 0.0;
    accumulateDir(dir, len, pp, true,  false, false, false, bL, eL, fL, gL, jL);
    accumulateDir(dir, len, pp, false, true,  false, false, cL, fL, gL, hL, kL);
    accumulateDir(dir, len, pp, false, false, true,  false, fL, iL, jL, kL, nL);
    accumulateDir(dir, len, pp, false, false, false, true,  gL, jL, kL, lL, oL);

    float dirR = dot(dir, dir);
    bool zro = dirR < 1e-6;
    dir = zro ? vec2(1.0, 0.0) : (dir * inversesqrt(max(dirR, 1e-6)));

    len *= 0.5;
    len *= len;
    float stretch = (dir.x * dir.x + dir.y * dir.y) / max(max(abs(dir.x), abs(dir.y)), 1e-5);
    vec2 len2 = vec2(1.0 + (stretch - 1.0) * len, 1.0 - 0.5 * len);
    float lob = 0.5 + ((1.0 / 4.0 - 0.04) - 0.5) * len;
    float clp = 1.0 / lob;

    vec3 min4 = min(min(f, g), min(j, k));
    vec3 max4 = max(max(f, g), max(j, k));

    vec3 aC = vec3(0.0);
    float aW = 0.0;
    tap(aC, aW, vec2( 0.0, -1.0) - pp, dir, len2, lob, clp, b);
    tap(aC, aW, vec2( 1.0, -1.0) - pp, dir, len2, lob, clp, c);
    tap(aC, aW, vec2(-1.0,  0.0) - pp, dir, len2, lob, clp, e);
    tap(aC, aW, vec2( 0.0,  0.0) - pp, dir, len2, lob, clp, f);
    tap(aC, aW, vec2( 1.0,  0.0) - pp, dir, len2, lob, clp, g);
    tap(aC, aW, vec2( 2.0,  0.0) - pp, dir, len2, lob, clp, h);
    tap(aC, aW, vec2(-1.0,  1.0) - pp, dir, len2, lob, clp, i);
    tap(aC, aW, vec2( 0.0,  1.0) - pp, dir, len2, lob, clp, j);
    tap(aC, aW, vec2( 1.0,  1.0) - pp, dir, len2, lob, clp, k);
    tap(aC, aW, vec2( 2.0,  1.0) - pp, dir, len2, lob, clp, l);
    tap(aC, aW, vec2( 0.0,  2.0) - pp, dir, len2, lob, clp, n);
    tap(aC, aW, vec2( 1.0,  2.0) - pp, dir, len2, lob, clp, o);

    vec3 outCol = clamp(aC / max(aW, 1e-5), min4, max4);
    fragColor = vec4(outCol, 1.0);
}
