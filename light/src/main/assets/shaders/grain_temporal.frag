#version 300 es
precision highp float;

// =============================================================================
// grain_temporal.frag — FEAT-046 / FEAT-094 S4 : débruitage temporel du profil
// « Anime 90s » de LMP Light, à la définition du DVD ; image entrelacée : après
// désentrelacement (FEAT-064).
// FEAT-094 S4 : seuils séparés luminance (stricts -> 0 traînée sur traits d'encre)
// et chrominance (légèrement plus tolérants -> meilleur nettoyage du grain coloré).
// 10 lectures ; highp partout (historique RGB10_A2).
// FEAT-099 S2 — `#define NEXT` : un dessin qui vient d'apparaître n'a pas de passé ; là où il est encore le même dans l'image
// suivante (plans YUV du décodeur), les deux sont moyennées. Mêmes seuils ; lectures faites seulement où l'image d'avant ne sert pas.
// =============================================================================

uniform highp sampler2D uTexture;   // image à l'instant présent (RVB)
uniform highp sampler2D uHistory;   // sortie de cette passe pour l'image d'avant
uniform vec2 uTexelStep;            // (1/largeur, 1/hauteur)
uniform float uStrength;            // part de l'image d'avant dans une zone fixe ; 0 = pas d'image d'avant

in vec2 vTexCoord;
out vec4 fragColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
const float ZONE_STILL_Y  = 3.0 / 255.0;
const float ZONE_MOVED_Y  = 8.0 / 255.0;
const float PIXEL_STILL_Y = 7.0 / 255.0;
const float PIXEL_MOVED_Y = 14.0 / 255.0;
// Seuils chrominance (écart RGB - luma) : zone 3×3 plus tolérante sur le bruit coloré des aplats,
// pixel strict (7..14/255) pour zéro traînée sur les traits fins colorés de 1 px.
const float ZONE_STILL_C  = 4.5 / 255.0;
const float ZONE_MOVED_C  = 11.0 / 255.0;
const float PIXEL_STILL_C = 7.0 / 255.0;
const float PIXEL_MOVED_C = 14.0 / 255.0;

#ifdef NEXT
uniform sampler2D uNextY;
uniform sampler2D uNextU;
uniform sampler2D uNextV;
uniform mat3 uColorMatrix;
uniform vec2 uNextRow;              // hauteur dans les plans YUV = x × hauteur ici + y (sens des lignes de la texture)
uniform float uChromaShift;         // placement de la couleur, comme yuv_render.frag : 0,5 pixel en progressif, 0 en entrelacé
uniform float uAhead;               // part de l'image suivante ; 0 = inconnue
#endif

float largest(vec3 v) { return max(v.r, max(v.g, v.b)); }

// Lecture entre quatre pixels : les quatre coins donnent la moyenne 3×3 pondérée (1 2 1)
vec3 change(vec2 corner) {
    vec2 p = vTexCoord + corner * uTexelStep;
    return texture(uTexture, p).rgb - texture(uHistory, p).rgb;
}

// 1 : rien n'a bougé, d'après l'écart de la zone 3×3 et celui du pixel
float still(vec3 zone, vec3 pix) {
    float zY = dot(zone, LUMA);
    float pY = dot(pix, LUMA);
    float zC = largest(abs(zone - vec3(zY)));
    float pC = largest(abs(pix - vec3(pY)));
    float stillY = (1.0 - smoothstep(ZONE_STILL_Y, ZONE_MOVED_Y, abs(zY)))
                 * (1.0 - smoothstep(PIXEL_STILL_Y, PIXEL_MOVED_Y, abs(pY)));
    float stillC = (1.0 - smoothstep(ZONE_STILL_C, ZONE_MOVED_C, zC))
                 * (1.0 - smoothstep(PIXEL_STILL_C, PIXEL_MOVED_C, pC));
    return stillY * stillC;
}

#ifdef NEXT
vec3 nextAt(vec2 p) {
    p.y = p.y * uNextRow.x + uNextRow.y;
    vec2 c = vec2(p.x + uChromaShift * uTexelStep.x, p.y);
    vec3 yuv = vec3(texture(uNextY, p).r - 16.0 / 255.0, texture(uNextU, c).r - 0.5, texture(uNextV, c).r - 0.5);
    return clamp(uColorMatrix * yuv, 0.0, 1.0);
}
vec3 coming(vec2 corner) {
    vec2 p = vTexCoord + corner * uTexelStep;
    return texture(uTexture, p).rgb - nextAt(p);
}
#endif

void main() {
    vec3 raw = texture(uTexture, vTexCoord).rgb;
    vec3 cur = raw;
    float kept = 0.0;
    if (uStrength > 0.0) {
        vec3 old = texture(uHistory, vTexCoord).rgb;
        vec3 zone = 0.25 * (change(vec2(-0.5, -0.5)) + change(vec2(0.5, -0.5)) + change(vec2(-0.5, 0.5)) + change(vec2(0.5, 0.5)));
        kept = still(zone, cur - old);
        cur = mix(cur, old, uStrength * kept);
    }
#ifdef NEXT
    if (uAhead > 0.0 && kept < 0.5) {
        vec3 next = nextAt(vTexCoord);
        vec3 pix = raw - next;
        if (abs(dot(pix, LUMA)) < PIXEL_MOVED_Y) {
            vec3 zone = 0.25 * (coming(vec2(-0.5, -0.5)) + coming(vec2(0.5, -0.5)) + coming(vec2(-0.5, 0.5)) + coming(vec2(0.5, 0.5)));
            cur = mix(cur, next, uAhead * (1.0 - 2.0 * kept) * still(zone, pix));
        }
    }
#endif
    fragColor = vec4(cur, 1.0);
}
