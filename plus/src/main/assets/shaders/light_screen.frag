#version 300 es
precision highp float;

// =============================================================================
// light_screen.frag — FEAT-029b : passe ÉCRAN du profil « Anime 90s Léger »
// L'image déjà traitée par light.frag à la définition du DVD (FBO RGBA8, 720×480 en NTSC) est agrandie à l'écran
// par le filtrage bilinéaire matériel : UNE SEULE lecture de texture par pixel de l'écran, rien d'autre (comme
// Puriste). Sans dithering (Tab S3, APK 259 : passe écran 5,4 ms avec, contre 1,5 ms pour Puriste).
// =============================================================================

uniform sampler2D uTexture;

in vec2 vTexCoord;
out vec4 fragColor;

void main() {
    fragColor = vec4(texture(uTexture, vTexCoord).rgb, 1.0);
}
