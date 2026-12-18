#version 300 es
precision highp float;

// =============================================================================
// light_screen.frag — FEAT-029b : passe ÉCRAN du profil « Anime 90s Léger »
// L'image déjà traitée par light.frag à la définition du DVD (FBO RGBA8, 720×480 en NTSC) est agrandie à l'écran
// par le filtrage bilinéaire matériel : UNE SEULE lecture de texture par pixel de l'écran (comme Puriste).
// Seul le dithering y est calculé (aucune lecture) : agrandi depuis le FBO, il ferait des pâtés de ×3.
// =============================================================================

uniform sampler2D uTexture;
uniform float uDitherStrength; // 0.0 .. 1.0 (bruit triangulaire anti-quantification 8 bits)

in vec2 vTexCoord;
out vec4 fragColor;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

void main() {
    vec3 col = texture(uTexture, vTexCoord).rgb;
    if (uDitherStrength > 0.001) {
        float d = hash12(gl_FragCoord.xy) + hash12(gl_FragCoord.xy + 17.3) - 1.0;
        col = clamp(col + vec3(d * (1.25 / 255.0) * uDitherStrength), 0.0, 1.0);
    }
    fragColor = vec4(col, 1.0);
}
