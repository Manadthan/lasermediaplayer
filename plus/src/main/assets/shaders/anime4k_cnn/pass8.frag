#version 300 es
precision highp float;
// Ported from bloc97/Anime4K v3.2 (Anime4K_Upscale_CNN_x2_M.glsl) — MIT License
// Pass 8: Anime4K-v3.2-Upscale-CNN-x2-(M)-Depth-to-Space
uniform vec2 uSourceSize;
uniform sampler2D u_MAIN;
uniform sampler2D u_conv2d_last_tf;
in vec2 vTexCoord;
out vec4 fragColor;

#define MAIN_pos vTexCoord
#define MAIN_size uSourceSize
#define MAIN_pt (1.0 / max(uSourceSize, vec2(1.0)))
#define MAIN_tex(p) texture(u_MAIN, (p))
#define MAIN_texOff(o) texture(u_MAIN, vTexCoord + (o) * MAIN_pt)
#define conv2d_last_tf_pos vTexCoord
#define conv2d_last_tf_size uSourceSize
#define conv2d_last_tf_pt (1.0 / max(uSourceSize, vec2(1.0)))
#define conv2d_last_tf_tex(p) texture(u_conv2d_last_tf, (p))
#define conv2d_last_tf_texOff(o) texture(u_conv2d_last_tf, vTexCoord + (o) * conv2d_last_tf_pt)

vec4 hook() {
    vec2 f0 = fract(conv2d_last_tf_pos * conv2d_last_tf_size);
    ivec2 i0 = ivec2(f0 * vec2(2.0));
    float c0 = conv2d_last_tf_tex((vec2(0.5) - f0) * conv2d_last_tf_pt + conv2d_last_tf_pos)[i0.y * 2 + i0.x];
    float c1 = c0;
    float c2 = c1;
    float c3 = c2;
    return vec4(c0, c1, c2, c3) + MAIN_tex(MAIN_pos);
}

void main() {
    fragColor = vec4(clamp(hook().rgb, 0.0, 1.0), 1.0);
}
