/* FEAT-071 — son du DVD : trames AC-3 entières, décodées par FFmpeg en flottants (réduites à deux voies).
 * Usage : ac3_reset() à chaque reprise, puis ac3_decode(n) après avoir écrit une trame dans ac3_input(). */
#include <emscripten.h>
#include <string.h>
#include <libavcodec/avcodec.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>

#define INPUT 4096                                              /* trame AC-3 : 3 840 octets au plus */
#define SAMPLES 1536
static AVCodecContext *ctx;
static AVPacket *pkt;
static AVFrame *frame;
static uint8_t *in;
static float *out;
static int rate, channels;

EMSCRIPTEN_KEEPALIVE uint8_t *ac3_input(void) {
    if (!in) in = av_mallocz(INPUT + AV_INPUT_BUFFER_PADDING_SIZE);
    return in;
}

/* Décodeur neuf : rien ne reste du son d'avant le saut. */
EMSCRIPTEN_KEEPALIVE int ac3_reset(void) {
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_AC3);
    avcodec_free_context(&ctx);
    if (!pkt) pkt = av_packet_alloc();
    if (!frame) frame = av_frame_alloc();
    if (!out) out = av_malloc(2 * SAMPLES * sizeof *out);
    if (!codec || !out || !pkt || !frame || !(ctx = avcodec_alloc_context3(codec))) return 0;
    ctx->thread_count = 1;
    av_opt_set(ctx, "downmix", "stereo", AV_OPT_SEARCH_CHILDREN);
    return avcodec_open2(ctx, codec, 0) >= 0;
}

/* Échantillons par voie, 0 : trame illisible. */
EMSCRIPTEN_KEEPALIVE int ac3_decode(int size) {
    int c, n;
    if (!ctx || size <= 0 || size > INPUT || av_new_packet(pkt, size) < 0) return 0;
    memcpy(pkt->data, in, (size_t) size);
    c = avcodec_send_packet(ctx, pkt);
    av_packet_unref(pkt);
    if (c < 0 || avcodec_receive_frame(ctx, frame) < 0) return 0;
    n = frame->nb_samples; rate = frame->sample_rate;
    channels = frame->ch_layout.nb_channels > 2 ? 2 : frame->ch_layout.nb_channels;
    if (n > SAMPLES || frame->format != AV_SAMPLE_FMT_FLTP || frame->decode_error_flags) n = 0;
    for (c = 0; n && c < channels; c++) memcpy(out + c * SAMPLES, frame->extended_data[c], (size_t) n * sizeof *out);
    av_frame_unref(frame);
    return n;
}
EMSCRIPTEN_KEEPALIVE int ac3_rate(void) { return rate; }
EMSCRIPTEN_KEEPALIVE int ac3_channels(void) { return channels; }
EMSCRIPTEN_KEEPALIVE float *ac3_data(int channel) { return out + channel * SAMPLES; }
