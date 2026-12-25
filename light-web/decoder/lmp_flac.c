/* FEAT-070 — FLAC au fil de l'eau : découpage en trames et décodage par FFmpeg, échantillons en flottants.
 * Usage : flac_open(34 octets STREAMINFO), puis flac_feed(n) ; flac_next() jusqu'à 0 ; n = 0 : fin du fichier. */
#include <emscripten.h>
#include <stdlib.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libavutil/mem.h>

#define INPUT (1 << 20)
#define MAX_BLOCK 65536
static AVCodecContext *ctx;
static AVCodecParserContext *parser;
static AVPacket *pkt;
static AVFrame *frame;
static uint8_t *in;
static float *out;
static int len, pos, eof, block_size, errors;
static double first;

EMSCRIPTEN_KEEPALIVE uint8_t *flac_input(void) {
    if (!in) in = av_mallocz(INPUT + AV_INPUT_BUFFER_PADDING_SIZE);
    return in;
}

EMSCRIPTEN_KEEPALIVE int flac_open(void) {
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_FLAC);
    avcodec_free_context(&ctx);
    if (parser) { av_parser_close(parser); parser = 0; }
    if (!pkt) pkt = av_packet_alloc();
    if (!frame) frame = av_frame_alloc();
    if (!out) out = av_malloc(2 * MAX_BLOCK * sizeof *out);
    if (!codec || !in || !out || !pkt || !frame || !(ctx = avcodec_alloc_context3(codec))) return 0;
    if (!(ctx->extradata = av_mallocz(34 + AV_INPUT_BUFFER_PADDING_SIZE))) return 0;
    memcpy(ctx->extradata, in, 34);
    ctx->extradata_size = 34;
    ctx->thread_count = 1;
    block_size = in[0] << 8 | in[1];
    len = pos = eof = errors = 0;
    if (avcodec_open2(ctx, codec, 0) < 0) return 0;
    parser = av_parser_init(AV_CODEC_ID_FLAC);
    return parser != 0;
}

EMSCRIPTEN_KEEPALIVE void flac_feed(int n) {
    len = n; pos = 0; eof = n == 0;
    memset(in + n, 0, AV_INPUT_BUFFER_PADDING_SIZE);
}

/* Numéro du 1er échantillon écrit dans l'en-tête de la trame, -1 si ce n'est pas une trame. */
static double sample_of(const uint8_t *p, int n) {
    int extra = 0, i;
    int64_t v;
    if (n < 11 || p[0] != 0xff || (p[1] & 0xfe) != 0xf8) return -1;
    v = p[4];
    if (v & 0x80) {
        while (extra < 7 && (p[4] & (0x40 >> extra))) extra++;
        if (!extra || extra > 6) return -1;
        v &= 0x3f >> extra;
        for (i = 1; i <= extra; i++) v = v << 6 | (p[4 + i] & 0x3f);
    }
    return (double) (p[1] & 1 ? v : v * block_size);
}

static int decode(uint8_t *data, int size) {
    int c, i, ch, n;
    first = sample_of(data, size);
    if (first < 0) return 0;                                    /* reste de trame avant la 1re complète */
    if (av_new_packet(pkt, size) < 0) return 0;
    memcpy(pkt->data, data, (size_t) size);
    i = avcodec_send_packet(ctx, pkt);
    av_packet_unref(pkt);
    if (i < 0 || avcodec_receive_frame(ctx, frame) < 0) { errors++; return 0; }
    ch = frame->ch_layout.nb_channels > 2 ? 2 : frame->ch_layout.nb_channels;
    n = frame->nb_samples;
    if (n > MAX_BLOCK || frame->decode_error_flags) { errors++; av_frame_unref(frame); return 0; }
    for (c = 0; c < ch; c++) {
        int planar = av_sample_fmt_is_planar(frame->format), step = planar ? 1 : frame->ch_layout.nb_channels, o = planar ? 0 : c;
        const uint8_t *d = frame->extended_data[planar ? c : 0];
        float *f = out + c * MAX_BLOCK;
        switch (av_get_packed_sample_fmt(frame->format)) {
            case AV_SAMPLE_FMT_S16: for (i = 0; i < n; i++) f[i] = ((const int16_t *) d)[i * step + o] / 32768.f; break;
            case AV_SAMPLE_FMT_S32: for (i = 0; i < n; i++) f[i] = (float) (((const int32_t *) d)[i * step + o] / 2147483648.); break;
            default: errors++; av_frame_unref(frame); return 0;
        }
    }
    av_frame_unref(frame);
    return n;
}

/* Échantillons de la trame suivante (flac_first, flac_data), 0 : donner la suite. */
EMSCRIPTEN_KEEPALIVE int flac_next(void) {
    for (;;) {
        uint8_t *data = 0;
        int size = 0, used, n;
        if (!eof && pos >= len) return 0;
        used = av_parser_parse2(parser, ctx, &data, &size, in + pos, eof ? 0 : len - pos, AV_NOPTS_VALUE, AV_NOPTS_VALUE, 0);
        if (used < 0) { errors++; return 0; }
        pos += used;
        if (size > 0 && (n = decode(data, size)) > 0) return n;
        if (eof && size == 0) return 0;
    }
}
EMSCRIPTEN_KEEPALIVE double flac_first(void) { return first; }
EMSCRIPTEN_KEEPALIVE float *flac_data(int channel) { return out + channel * MAX_BLOCK; }
EMSCRIPTEN_KEEPALIVE int flac_errors(void) { return errors; }
