#version 300 es
precision highp float;
precision highp sampler2D;
// Ported from bloc97/Anime4K (Anime4K_Upscale_CNN_x2_VL.glsl) — MIT License
// Pass 17: Anime4K-v3.2-Upscale-CNN-x2-(VL)-Depth-to-Space
uniform vec2 uSourceSize;
in vec2 vTexCoord;
out vec4 fragColor;
uniform sampler2D u_MAIN;
#define MAIN_pos vTexCoord
#define MAIN_size uSourceSize
#define MAIN_pt (1.0 / max(uSourceSize, vec2(1.0)))
#define MAIN_tex(p) texture(u_MAIN, (p))
#define MAIN_texOff(o) texture(u_MAIN, vTexCoord + (o) * MAIN_pt)
uniform sampler2D u_conv2d_last_tf;
#define conv2d_last_tf_pos vTexCoord
#define conv2d_last_tf_size uSourceSize
#define conv2d_last_tf_pt (1.0 / max(uSourceSize, vec2(1.0)))
#define conv2d_last_tf_tex(p) texture(u_conv2d_last_tf, (p))
#define conv2d_last_tf_texOff(o) texture(u_conv2d_last_tf, vTexCoord + (o) * conv2d_last_tf_pt)
uniform sampler2D u_conv2d_last_tf1;
#define conv2d_last_tf1_pos vTexCoord
#define conv2d_last_tf1_size uSourceSize
#define conv2d_last_tf1_pt (1.0 / max(uSourceSize, vec2(1.0)))
#define conv2d_last_tf1_tex(p) texture(u_conv2d_last_tf1, (p))
#define conv2d_last_tf1_texOff(o) texture(u_conv2d_last_tf1, vTexCoord + (o) * conv2d_last_tf1_pt)
uniform sampler2D u_conv2d_last_tf2;
#define conv2d_last_tf2_pos vTexCoord
#define conv2d_last_tf2_size uSourceSize
#define conv2d_last_tf2_pt (1.0 / max(uSourceSize, vec2(1.0)))
#define conv2d_last_tf2_tex(p) texture(u_conv2d_last_tf2, (p))
#define conv2d_last_tf2_texOff(o) texture(u_conv2d_last_tf2, vTexCoord + (o) * conv2d_last_tf2_pt)
vec4 hook() {
    vec2 f0 = fract(conv2d_last_tf_pos * conv2d_last_tf_size);
    ivec2 i0 = ivec2(f0 * vec2(2.0));
    float c0 = conv2d_last_tf_tex((vec2(0.5) - f0) * conv2d_last_tf_pt + conv2d_last_tf_pos)[i0.y * 2 + i0.x];
    vec2 f1 = fract(conv2d_last_tf1_pos * conv2d_last_tf1_size);
    ivec2 i1 = ivec2(f1 * vec2(2.0));
    float c1 = conv2d_last_tf1_tex((vec2(0.5) - f1) * conv2d_last_tf1_pt + conv2d_last_tf1_pos)[i1.y * 2 + i1.x];
    vec2 f2 = fract(conv2d_last_tf2_pos * conv2d_last_tf2_size);
    ivec2 i2 = ivec2(f2 * vec2(2.0));
    float c2 = conv2d_last_tf2_tex((vec2(0.5) - f2) * conv2d_last_tf2_pt + conv2d_last_tf2_pos)[i2.y * 2 + i2.x];
    float c3 = c2;
    return vec4(c0, c1, c2, c3) + MAIN_tex(MAIN_pos);
}

void main() {
    fragColor = hook();
}
