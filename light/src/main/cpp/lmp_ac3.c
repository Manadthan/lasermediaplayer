/*
 * LMP Light (FEAT-104) — décodeur AC-3 intégré : son du DVD et des menus quand l'appareil n'a pas de décodeur audio/ac3
 * (Retroid Pocket 6). JNI de io.github.manadthan.lmplight.ac3.Ac3Native autour de FFmpeg (décodeur ac3).
 *
 * Une trame entière (1 536 échantillons par voie, 48 kHz) donne toujours 1 536 instants en stéréo 16 bits : 5.1 réduit par FFmpeg
 * avec les niveaux inscrits dans le flux, mono copié sur les deux voies, trame illisible remplacée par du silence. La durée du
 * son ne dépend donc jamais de l'état du disque.
 */
#include <jni.h>
#include <math.h>
#include <stdatomic.h>
#include <stdint.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavutil/log.h>
#include <libavutil/mem.h>
#include <libavutil/opt.h>

#define FN(name) Java_io_github_manadthan_lmplight_ac3_Ac3Native_##name
#define SAMPLES 1536
#define FRAME_MAX 3840                              /* 640 kbit/s à 32 kHz */
#define PCM_BYTES (SAMPLES * 2 * (int) sizeof(int16_t))

typedef struct {
    AVCodecContext *ctx;
    AVPacket *pkt;
    AVFrame *frame;
} LmpAc3;

static atomic_int open_count;

static void free_all(LmpAc3 *a) {
    avcodec_free_context(&a->ctx);
    av_packet_free(&a->pkt);
    av_frame_free(&a->frame);
    av_free(a);
}

static int16_t s16(float v) {
    v *= 32768.0f;
    if (!(v > -32768.0f)) return -32768;
    return v >= 32767.0f ? 32767 : (int16_t) lrintf(v);
}

/* 1 : trame décodée dans out (stéréo entrelacée), 0 : illisible. a->pkt contient la trame ; il est vidé. */
static int decode(LmpAc3 *a, int16_t *out) {
    const float *l, *r;
    int i, ok = avcodec_send_packet(a->ctx, a->pkt) >= 0;
    av_packet_unref(a->pkt);
    if (!ok || avcodec_receive_frame(a->ctx, a->frame) < 0) return 0;
    ok = a->frame->nb_samples == SAMPLES && a->frame->format == AV_SAMPLE_FMT_FLTP && !a->frame->decode_error_flags &&
         a->frame->ch_layout.nb_channels >= 1 && a->frame->ch_layout.nb_channels <= 2;
    if (ok) {
        l = (const float *) a->frame->extended_data[0];
        r = (const float *) a->frame->extended_data[a->frame->ch_layout.nb_channels - 1];
        for (i = 0; i < SAMPLES; i++) { out[2 * i] = s16(l[i]); out[2 * i + 1] = s16(r[i]); }
    }
    av_frame_unref(a->frame);
    return ok;
}

/* Poignée, 0 en cas d'échec. */
JNIEXPORT jlong JNICALL FN(nativeOpen)(JNIEnv *env, jclass c) {
    const AVCodec *codec = avcodec_find_decoder(AV_CODEC_ID_AC3);
    LmpAc3 *a = codec ? av_mallocz(sizeof *a) : NULL;
    (void) env; (void) c;
    if (!a) return 0;
    av_log_set_level(AV_LOG_QUIET);
    a->ctx = avcodec_alloc_context3(codec);
    a->pkt = av_packet_alloc();
    a->frame = av_frame_alloc();
    if (a->ctx && a->pkt && a->frame) {
        a->ctx->thread_count = 1;
        if (av_opt_set(a->ctx, "downmix", "stereo", AV_OPT_SEARCH_CHILDREN) >= 0 && avcodec_open2(a->ctx, codec, NULL) >= 0) {
            atomic_fetch_add(&open_count, 1);
            return (jlong) (intptr_t) a;
        }
    }
    free_all(a);
    return 0;
}

/* Décode la trame data[offset, offset + size) dans le tampon direct out, à partir de l'octet at : 6 144 octets écrits.
 * 1 : décodée, 0 : illisible (silence écrit), -1 : arguments refusés (rien d'écrit). */
JNIEXPORT jint JNICALL FN(nativeDecode)(JNIEnv *env, jclass c, jlong h, jbyteArray data, jint offset, jint size, jobject out, jint at) {
    LmpAc3 *a = (LmpAc3 *) (intptr_t) h;
    uint8_t *dst = out ? (uint8_t *) (*env)->GetDirectBufferAddress(env, out) : NULL;
    int16_t pcm[SAMPLES * 2];
    int ok = 0;
    (void) c;
    if (!a || !data || !dst || at < 0 || (jlong) at + PCM_BYTES > (*env)->GetDirectBufferCapacity(env, out)) return -1;
    if (offset < 0 || size <= 0 || size > FRAME_MAX || size > (*env)->GetArrayLength(env, data) - offset) return -1;
    if (av_new_packet(a->pkt, size) >= 0) {
        (*env)->GetByteArrayRegion(env, data, offset, size, (jbyte *) a->pkt->data);
        ok = decode(a, pcm);
    }
    if (ok) memcpy(dst + at, pcm, PCM_BYTES); else memset(dst + at, 0, PCM_BYTES);
    return ok;
}

/* Après un saut : rien ne reste du son d'avant. */
JNIEXPORT void JNICALL FN(nativeFlush)(JNIEnv *env, jclass c, jlong h) {
    (void) env; (void) c;
    if (h) avcodec_flush_buffers(((LmpAc3 *) (intptr_t) h)->ctx);
}

JNIEXPORT void JNICALL FN(nativeClose)(JNIEnv *env, jclass c, jlong h) {
    (void) env; (void) c;
    if (!h) return;
    free_all((LmpAc3 *) (intptr_t) h);
    atomic_fetch_sub(&open_count, 1);
}

/* Décodeurs ouverts (contrôle de fuite des tests). */
JNIEXPORT jint JNICALL FN(nativeOpenCount)(JNIEnv *env, jclass c) { (void) env; (void) c; return atomic_load(&open_count); }
