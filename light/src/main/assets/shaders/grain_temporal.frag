#version 300 es
precision highp float;

// =============================================================================
// grain_temporal.frag — FEAT-046 : débruitage temporel du profil « Anime 90s » de
// LMP Light, à la définition du DVD ; image entrelacée : après désentrelacement (FEAT-064).
// L'image est mélangée à la précédente déjà débruitée, là où rien ne bouge :
//   - écart moyen des 3×3 pixels voisins : un objet peu contrasté mais étendu ;
//   - écart du pixel lui-même : un trait d'encre fin, que la moyenne dilue.
// Dès que l'un des deux dépasse le grain, l'image nouvelle est gardée telle quelle.
// 10 lectures ; highp partout : sous 1/255, le mediump (FP16) et les textures lowp
// figeraient de petits écarts dans l'historique (RGB10_A2).
// =============================================================================

uniform highp sampler2D uTexture;   // image à l'instant présent (RVB)
uniform highp sampler2D uHistory;   // sortie de cette passe pour l'image d'avant
uniform vec2 uTexelStep;            // (1/largeur, 1/hauteur)
uniform float uStrength;            // part de l'image d'avant dans une zone fixe ; 0 = pas d'image d'avant

in vec2 vTexCoord;
out vec4 fragColor;

const float ZONE_STILL = 3.0 / 255.0;
const float ZONE_MOVED = 8.0 / 255.0;
const float PIXEL_STILL = 7.0 / 255.0;
const float PIXEL_MOVED = 14.0 / 255.0;

float largest(vec3 v) { return max(v.r, max(v.g, v.b)); }

// Lecture entre quatre pixels : les quatre coins donnent la moyenne 3×3 pondérée (1 2 1)
vec3 change(vec2 corner) {
    vec2 p = vTexCoord + corner * uTexelStep;
    return texture(uTexture, p).rgb - texture(uHistory, p).rgb;
}

void main() {
    vec3 cur = texture(uTexture, vTexCoord).rgb;
    if (uStrength > 0.0) {
        vec3 old = texture(uHistory, vTexCoord).rgb;
        vec3 zone = 0.25 * (change(vec2(-0.5, -0.5)) + change(vec2(0.5, -0.5)) + change(vec2(-0.5, 0.5)) + change(vec2(0.5, 0.5)));
        float still = (1.0 - smoothstep(ZONE_STILL, ZONE_MOVED, largest(abs(zone))))
                    * (1.0 - smoothstep(PIXEL_STILL, PIXEL_MOVED, largest(abs(cur - old))));
        cur = mix(cur, old, uStrength * still);
    }
    fragColor = vec4(cur, 1.0);
}
