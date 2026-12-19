/* LMP Light (FEAT-030a2) — décodeur intégré MPEG-2 vidéo (voir lmp_mpeg2.h). */
#include "lmp_mpeg2.h"

#include <stdatomic.h>
#include <stdio.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/frame.h>
#include <libavutil/log.h>
#include <libavutil/mem.h>
#include <libavutil/pixfmt.h>

struct LmpMpeg2 {
    AVCodecContext *ctx;
    AVPacket *pkt;
    AVFrame *frame;     /* image prête */
    AVFrame *tmp;
    int ready;
    int draining;
    int64_t sent;       /* paquets acceptés par le décodeur depuis le dernier flush */
    int64_t received;   /* images sorties du décodeur (rendues ou jetées) depuis le dernier flush */
    LmpStats stats;
    LmpFrameInfo info;
};

static atomic_int open_count;

static void set_err(char *err, int errlen, const char *what, int code) {
    char buf[AV_ERROR_MAX_STRING_SIZE] = {0};
    if (!err || errlen <= 0) return;
    if (code) av_strerror(code, buf, sizeof buf);
    snprintf(err, (size_t) errlen, "%s%s%s", what, code ? " : " : "", buf);
}

static void free_all(LmpMpeg2 *m) {
    avcodec_free_context(&m->ctx);   /* libère aussi extradata */
    av_packet_free(&m->pkt);
    av_frame_free(&m->frame);
    av_frame_free(&m->tmp);
    av_free(m);
}

LmpMpeg2 *lmp_mpeg2_open(int threads, const uint8_t *extradata, int extrasize, char *err, int errlen) {
    const AVCodec *codec;
    LmpMpeg2 *m;
    int r;
    av_log_set_level(AV_LOG_QUIET);   /* les erreurs sont comptées, pas journalisées image par image */
    codec = avcodec_find_decoder(AV_CODEC_ID_MPEG2VIDEO);
    if (!codec) { set_err(err, errlen, "décodeur mpeg2video absent de FFmpeg", 0); return NULL; }
    m = av_mallocz(sizeof *m);
    if (!m) { set_err(err, errlen, "mémoire insuffisante", 0); return NULL; }
    m->ctx = avcodec_alloc_context3(codec);
    m->pkt = av_packet_alloc();
    m->frame = av_frame_alloc();
    m->tmp = av_frame_alloc();
    if (!m->ctx || !m->pkt || !m->frame || !m->tmp) {
        free_all(m);
        set_err(err, errlen, "mémoire insuffisante", 0);
        return NULL;
    }
    m->ctx->thread_count = threads > 0 ? threads : 1;
    m->ctx->thread_type = FF_THREAD_SLICE;   /* par tranches : pas de latence ajoutée (FEAT-030a2 Q4) */
    if (extradata && extrasize > 0) {
        m->ctx->extradata = av_mallocz((size_t) extrasize + AV_INPUT_BUFFER_PADDING_SIZE);
        if (!m->ctx->extradata) { free_all(m); set_err(err, errlen, "mémoire insuffisante", 0); return NULL; }
        memcpy(m->ctx->extradata, extradata, (size_t) extrasize);
        m->ctx->extradata_size = extrasize;
    }
    r = avcodec_open2(m->ctx, codec, NULL);
    if (r < 0) { free_all(m); set_err(err, errlen, "avcodec_open2", r); return NULL; }
    atomic_fetch_add(&open_count, 1);
    return m;
}

/* Image à ne pas rendre : masquage d'erreur actif, marquée corrompue, ou format inattendu (le DVD est en 4:2:0). */
static int frame_is_bad(const AVFrame *f) {
    return (f->flags & AV_FRAME_FLAG_CORRUPT) || f->decode_error_flags || f->format != AV_PIX_FMT_YUV420P ||
           f->width <= 0 || f->height <= 0 || !f->data[0] || !f->data[1] || !f->data[2];
}

static void fill_info(LmpMpeg2 *m) {
    const AVFrame *f = m->frame;
    m->info.width = f->width;
    m->info.height = f->height;
    m->info.pts = f->pts != AV_NOPTS_VALUE ? f->pts : f->best_effort_timestamp;
    m->info.key = (f->flags & AV_FRAME_FLAG_KEY) != 0 || f->pict_type == AV_PICTURE_TYPE_I;
    m->info.interlaced = (f->flags & AV_FRAME_FLAG_INTERLACED) != 0;
    m->info.top_field_first = (f->flags & AV_FRAME_FLAG_TOP_FIELD_FIRST) != 0;
    m->info.repeat_pict = f->repeat_pict;
    m->info.bt709 = f->colorspace == AVCOL_SPC_BT709;
}

/* Prend la prochaine bonne image du décodeur ; les mauvaises sont comptées et jetées. */
static void receive(LmpMpeg2 *m) {
    while (!m->ready) {
        if (avcodec_receive_frame(m->ctx, m->tmp) < 0) break;   /* EAGAIN, EOF ou erreur : rien de plus */
        m->received++;
        if (frame_is_bad(m->tmp)) {
            m->stats.errors++;
            av_frame_unref(m->tmp);
            continue;
        }
        av_frame_move_ref(m->frame, m->tmp);
        m->ready = 1;
        m->stats.frames++;
        fill_info(m);
    }
}

/* Une image entrée qui ne sortira jamais (B d'un GOP ouvert sans référence, image écartée par le décodeur) : FFmpeg
 * ne retient que has_b_frames images (1 en MPEG-2 avec images B) ; au-delà, l'image est perdue et comptée. */
static void account_lost(LmpMpeg2 *m) {
    int64_t delay = m->ctx->has_b_frames > 0 ? m->ctx->has_b_frames : 0;
    int64_t held = m->sent - m->received;
    if (held > delay) {
        m->stats.errors += held - delay;
        m->received = m->sent - delay;
    }
}

int lmp_mpeg2_decode(LmpMpeg2 *m, const uint8_t *data, int size, int64_t pts) {
    int r;
    av_frame_unref(m->frame);
    m->ready = 0;
    if (!data || size <= 0) return 0;
    m->stats.packets++;
    if (m->draining) lmp_mpeg2_flush(m);   /* reprise après un drain */
    if (av_new_packet(m->pkt, size) < 0) { m->stats.errors++; return 0; }   /* remplissage final à zéro */
    memcpy(m->pkt->data, data, (size_t) size);
    m->pkt->pts = pts;
    m->pkt->dts = AV_NOPTS_VALUE;
    r = avcodec_send_packet(m->ctx, m->pkt);
    if (r == AVERROR(EAGAIN)) {
        /* une image attend : la prendre, puis renvoyer le paquet (aucun paquet perdu) */
        receive(m);
        if (!m->ready) {   /* elle était mauvaise : vider ce qui reste */
            while (avcodec_receive_frame(m->ctx, m->tmp) >= 0) { m->received++; m->stats.errors++; av_frame_unref(m->tmp); }
        }
        r = avcodec_send_packet(m->ctx, m->pkt);
    }
    av_packet_unref(m->pkt);
    if (r >= 0) m->sent++;
    else m->stats.errors++;   /* paquet refusé (ou décodeur toujours plein) : son image est perdue */
    receive(m);
    account_lost(m);
    return m->ready;
}

int lmp_mpeg2_drain(LmpMpeg2 *m) {
    av_frame_unref(m->frame);
    m->ready = 0;
    if (!m->draining) {
        avcodec_send_packet(m->ctx, NULL);
        m->draining = 1;
    }
    receive(m);
    return m->ready;
}

const LmpFrameInfo *lmp_mpeg2_info(const LmpMpeg2 *m) { return &m->info; }

static void copy_plane(uint8_t *dst, int dstride, const uint8_t *src, int sstride, int w, int h) {
    int y;
    for (y = 0; y < h; y++) memcpy(dst + (int64_t) y * dstride, src + (int64_t) y * sstride, (size_t) w);
}

int lmp_mpeg2_copy(const LmpMpeg2 *m, uint8_t *dst, int64_t capacity, int ystride, int uvstride) {
    const AVFrame *f = m->frame;
    int w, h, cw, ch;
    int64_t ylen, uvlen;
    if (!m->ready || !dst) return -1;
    w = f->width; h = f->height; cw = (w + 1) / 2; ch = (h + 1) / 2;
    if (ystride < w || uvstride < cw) return -1;
    ylen = (int64_t) ystride * h;
    uvlen = (int64_t) uvstride * ch;
    if (capacity < ylen + 2 * uvlen) return -1;
    copy_plane(dst, ystride, f->data[0], f->linesize[0], w, h);
    copy_plane(dst + ylen, uvstride, f->data[1], f->linesize[1], cw, ch);
    copy_plane(dst + ylen + uvlen, uvstride, f->data[2], f->linesize[2], cw, ch);
    return 0;
}

void lmp_mpeg2_flush(LmpMpeg2 *m) {
    avcodec_flush_buffers(m->ctx);
    av_frame_unref(m->frame);
    av_frame_unref(m->tmp);
    m->ready = 0;
    m->draining = 0;
    m->sent = m->received = 0;
}

void lmp_mpeg2_stats(const LmpMpeg2 *m, LmpStats *out) { *out = m->stats; }

void lmp_mpeg2_close(LmpMpeg2 *m) {
    if (!m) return;
    free_all(m);
    atomic_fetch_sub(&open_count, 1);
}

int lmp_mpeg2_open_count(void) { return atomic_load(&open_count); }

const char *lmp_mpeg2_version(void) { return av_version_info(); }
const char *lmp_mpeg2_configuration(void) { return avcodec_configuration(); }
const char *lmp_mpeg2_license(void) { return avcodec_license(); }

int lmp_mpeg2_decoders(char *buf, int len) {
    void *it = NULL;
    const AVCodec *c;
    int n = 0, used = 0;
    if (!buf || len <= 0) return 0;
    buf[0] = 0;
    while ((c = av_codec_iterate(&it))) {
        int w = snprintf(buf + used, (size_t) (len - used), "%s%s%s", n ? "," : "", av_codec_is_encoder(c) ? "enc:" : "", c->name);
        if (w < 0 || w >= len - used) break;
        used += w;
        n++;
    }
    return n;
}
