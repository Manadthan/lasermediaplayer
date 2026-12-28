/* LMP Light (FEAT-030a2) — décodeur intégré MPEG-2 vidéo (voir lmp_mpeg2.h). */
#include "lmp_mpeg2.h"

#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavutil/frame.h>
#include <libavutil/log.h>
#include <libavutil/mem.h>
#include <libavutil/pixfmt.h>
#include <libavutil/video_enc_params.h>

/* FEAT-045 S3 — blocs de 16 points sur 4 lignes de trame (une sur deux), à 16 points / lignes de trame des bords. */
#define VOTE_EDGE 16
#define VOTE_W 16
#define VOTE_H 4
#define VOTE_COLS ((720 - 2 * VOTE_EDGE) / VOTE_W)
#define VOTE_LINES 128
#define VOTE_ROWS (VOTE_LINES / VOTE_H)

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
    int prev_w, prev_h, prev_tff;                                /* prev_w == 0 : pas d'image précédente à comparer */
    uint8_t prev_second[VOTE_LINES][VOTE_COLS * VOTE_W];         /* 2e trame chronologique : basse en TFF, haute en BFF */
    int prev_inside[VOTE_ROWS][VOTE_COLS];
    uint8_t prev_first[VOTE_LINES][VOTE_COLS * VOTE_W];          /* 1re trame chronologique : haute en TFF, basse en BFF */
    int prev_comb[VOTE_ROWS][VOTE_COLS];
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
    m->ctx->export_side_data |= AV_CODEC_EXPORT_DATA_VIDEO_ENC_PARAMS;   /* FEAT-100 : quantificateur par macrobloc */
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

/* FEAT-093 S4 — passe fusionnée across + diff : compare prev_second aux deux lignes first0/first1 courantes et prev_first à first0. */
static void vote_across_diff_line(int *across_sum, int *change_sum,
                                  const uint8_t *prev_second, const uint8_t *prev_first,
                                  const uint8_t *first0, const uint8_t *first1, int cols) {
    int b;
#if defined(__aarch64__)
    for (b = 0; b < cols; b++) {
        int off = b * VOTE_W;
        uint8x16_t ps = vld1q_u8(prev_second + off);
        uint8x16_t pf = vld1q_u8(prev_first + off);
        uint8x16_t t0 = vld1q_u8(first0 + off);
        uint8x16_t t1 = vld1q_u8(first1 + off);
        uint8x16_t avg = vrhaddq_u8(t0, t1);                     /* exact (t0 + t1 + 1) >> 1 */
        across_sum[b] += (int) vaddlvq_u8(vabdq_u8(ps, avg));
        change_sum[b] += (int) vaddlvq_u8(vabdq_u8(pf, t0));
    }
#else
    int x;
    for (b = 0; b < cols; b++) {
        int sa = 0, sc = 0;
        for (x = b * VOTE_W; x < (b + 1) * VOTE_W; x++) {
            sa += abs((int) prev_second[x] - ((first0[x] + first1[x] + 1) >> 1));
            sc += abs((int) prev_first[x] - first0[x]);
        }
        across_sum[b] += sa;
        change_sum[b] += sc;
    }
#endif
}

/* FEAT-093 S4 — passe fusionnée inside + comb sur la même ligne de cache : écart de la 2e trame à la 1re + peigne. */
static void vote_inside_comb_line(int *inside_sum, int *comb_sum,
                                  const uint8_t *second, const uint8_t *first0, const uint8_t *first1, int cols) {
    int b;
#if defined(__aarch64__)
    int16x8_t zero = vdupq_n_s16(0);
    for (b = 0; b < cols; b++) {
        int off = b * VOTE_W;
        uint8x16_t sec = vld1q_u8(second + off);
        uint8x16_t t0 = vld1q_u8(first0 + off);
        uint8x16_t t1 = vld1q_u8(first1 + off);
        uint8x16_t avg = vrhaddq_u8(t0, t1);
        inside_sum[b] += (int) vaddlvq_u8(vabdq_u8(sec, avg));

        /* comb = max(0, |2*sec - t0 - t1| - |t0 - t1|) en 16 bits signés (exact) */
        int16x8_t s_lo = vreinterpretq_s16_u16(vmovl_u8(vget_low_u8(sec)));
        int16x8_t s_hi = vreinterpretq_s16_u16(vmovl_high_u8(sec));
        int16x8_t a_lo = vreinterpretq_s16_u16(vmovl_u8(vget_low_u8(t0)));
        int16x8_t a_hi = vreinterpretq_s16_u16(vmovl_high_u8(t0));
        int16x8_t c_lo = vreinterpretq_s16_u16(vmovl_u8(vget_low_u8(t1)));
        int16x8_t c_hi = vreinterpretq_s16_u16(vmovl_high_u8(t1));
        int16x8_t d_lo = vsubq_s16(vabdq_s16(vshlq_n_s16(s_lo, 1), vaddq_s16(a_lo, c_lo)), vabdq_s16(a_lo, c_lo));
        int16x8_t d_hi = vsubq_s16(vabdq_s16(vshlq_n_s16(s_hi, 1), vaddq_s16(a_hi, c_hi)), vabdq_s16(a_hi, c_hi));
        int16x8_t pos = vaddq_s16(vmaxq_s16(d_lo, zero), vmaxq_s16(d_hi, zero));
        comb_sum[b] += (int) vaddlvq_s16(pos);
    }
#else
    int x;
    for (b = 0; b < cols; b++) {
        int si = 0, sc = 0;
        for (x = b * VOTE_W; x < (b + 1) * VOTE_W; x++) {
            si += abs((int) second[x] - ((first0[x] + first1[x] + 1) >> 1));
            int d = abs(2 * second[x] - first0[x] - first1[x]) - abs((int) first0[x] - first1[x]);
            sc += d > 0 ? d : 0;
        }
        inside_sum[b] += si;
        comb_sum[b] += sc;                                       /* double du peigne */
    }
#endif
}

/* FEAT-045 S3 / FEAT-093 S4 — où est le deuxième exemplaire du dessin de la 2e trame précédente : dans son image ou dans celle-ci ?
 * Symétrique TFF (1re = haute, 2e = basse) et BFF (1re = basse, 2e = haute) : y0 décale d'une ligne en BFF.
 * Le détail vertical fixe pèse autant des deux côtés : un décor immobile ne vote pas. */
static void vote(LmpMpeg2 *m) {
    const AVFrame *f = m->frame;
    int fh = f->height / 2, cols = (f->width - 2 * VOTE_EDGE) / VOTE_W, lines = (fh - 2 * VOTE_EDGE) / 2;
    int stride = f->linesize[0], tff = m->info.top_field_first ? 1 : 0, y_shift = tff ? 0 : -1, r, b, i;
    int across[VOTE_ROWS][VOTE_COLS], change[VOTE_ROWS][VOTE_COLS];
    struct timespec t0, t1;
    m->info.inside = m->info.across = 0;
    m->info.detailed = -1;
    m->info.moving = m->info.moving_inside = m->info.combed = 0;
    m->info.vote_ns = 0;
    if (cols > VOTE_COLS) cols = VOTE_COLS;
    if (lines > VOTE_LINES) lines = VOTE_LINES;
    lines -= lines % VOTE_H;
    if (!m->info.interlaced || cols <= 0 || lines <= 0) { m->prev_w = 0; return; }
    clock_gettime(CLOCK_MONOTONIC, &t0);
    if (m->prev_w == f->width && m->prev_h == f->height && m->prev_tff == tff) {
        memset(across, 0, sizeof across);
        memset(change, 0, sizeof change);
        for (i = 0; i < lines; i++) {
            const uint8_t *first0 = f->data[0] + (int64_t) (2 * (VOTE_EDGE + 2 * i) + y_shift) * stride + VOTE_EDGE;
            vote_across_diff_line(across[i / VOTE_H], change[i / VOTE_H],
                                  m->prev_second[i], m->prev_first[i], first0, first0 + 2 * (int64_t) stride, cols);
        }
        m->info.detailed = 0;
        for (r = 0; r < lines / VOTE_H; r++) for (b = 0; b < cols; b++) {
            int d = m->prev_inside[r][b] - across[r][b], s = m->prev_inside[r][b] + across[r][b];
            if (s <= 6 * VOTE_W * VOTE_H) continue;                  /* 6 niveaux par point : bloc uni ou bruit */
            m->info.detailed++;
            if (10 * d > 3 * s) m->info.across++;
            else if (-10 * d > 3 * s) m->info.inside++;
            if (change[r][b] <= 8 * VOTE_W * VOTE_H) continue;       /* bloc immobile : ne dit rien de l'entrelacement */
            m->info.moving++;
            if (-10 * d > 3 * s) m->info.moving_inside++;
            if (m->prev_comb[r][b] > 2 * 4 * VOTE_W * VOTE_H) m->info.combed++;
        }
        /* image presque unie : quelques blocs ne décident pas pour toute l'image */
        if (m->info.detailed < cols * (lines / VOTE_H) / 14) m->info.detailed = cols * (lines / VOTE_H) / 14;
    }
    memset(m->prev_inside, 0, sizeof m->prev_inside);
    memset(m->prev_comb, 0, sizeof m->prev_comb);
    for (i = 0; i < lines; i++) {
        const uint8_t *first0 = f->data[0] + (int64_t) (2 * (VOTE_EDGE + 2 * i) + y_shift) * stride + VOTE_EDGE;
        const uint8_t *sec = first0 + stride;
        memcpy(m->prev_second[i], sec, (size_t) (cols * VOTE_W));
        memcpy(m->prev_first[i], first0, (size_t) (cols * VOTE_W));
        vote_inside_comb_line(m->prev_inside[i / VOTE_H], m->prev_comb[i / VOTE_H],
                              sec, first0, first0 + 2 * (int64_t) stride, cols);
    }
    m->prev_w = f->width; m->prev_h = f->height; m->prev_tff = tff;
    clock_gettime(CLOCK_MONOTONIC, &t1);
    m->info.vote_ns = (t1.tv_sec - t0.tv_sec) * 1000000000LL + (t1.tv_nsec - t0.tv_nsec);
}

/* Prend la prochaine bonne image du décodeur ; les mauvaises sont comptées et jetées. */
static void receive(LmpMpeg2 *m) {
    while (!m->ready) {
        if (avcodec_receive_frame(m->ctx, m->tmp) < 0) break;   /* EAGAIN, EOF ou erreur : rien de plus */
        m->received++;
        if (frame_is_bad(m->tmp)) {
            m->stats.errors++;
            m->prev_w = 0;                      /* image manquante : les voisines ne se suivent plus */
            av_frame_unref(m->tmp);
            continue;
        }
        av_frame_move_ref(m->frame, m->tmp);
        m->ready = 1;
        m->stats.frames++;
        fill_info(m);
        vote(m);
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

int lmp_mpeg2_quant(const LmpMpeg2 *m, uint8_t *dst, int64_t capacity) {
    const AVFrameSideData *sd;
    const AVVideoEncParams *p;
    int cols, rows;
    unsigned i;
    if (!m->ready || !dst) return -1;
    cols = (m->frame->width + 15) / 16; rows = (m->frame->height + 15) / 16;
    if (capacity < (int64_t) cols * rows) return -1;
    sd = av_frame_get_side_data(m->frame, AV_FRAME_DATA_VIDEO_ENC_PARAMS);
    p = sd ? (const AVVideoEncParams *) sd->data : NULL;
    if (!p || p->type != AV_VIDEO_ENC_PARAMS_MPEG2 || p->nb_blocks < (unsigned) (cols * rows)) return -1;
    memset(dst, 0, (size_t) cols * rows);
    for (i = 0; i < p->nb_blocks; i++) {
        const AVVideoBlockParams *b = av_video_enc_params_block((AVVideoEncParams *) p, i);
        int x = b->src_x / 16, y = b->src_y / 16, q = p->qp + b->delta_qp;
        if (x >= 0 && x < cols && y >= 0 && y < rows) dst[y * cols + x] = (uint8_t) (q < 1 ? 1 : q > 255 ? 255 : q);
    }
    return 0;
}

#define EDGE_SKIP 16
#define EDGE_STEP 16
#define EDGE_BATCH 8
#define EDGE_MAX 1024

static void edges_of(const uint8_t *p, int n, int *count) {
    int k, j;
    for (k = 4; k < n - 5; k++) {
        int g = abs((int) p[k + 1] - p[k]), lo, hi, w;
        if (g <= 25 || g < abs((int) p[k] - p[k - 1]) || g < abs((int) p[k + 2] - p[k + 1])) continue;
        lo = hi = p[k];
        for (j = -3; j <= 4; j++) { if (p[k + j] < lo) lo = p[k + j]; if (p[k + j] > hi) hi = p[k + j]; }
        w = 10 * (hi - lo) / g;
        count[w < LMP_EDGE_BUCKETS ? w : LMP_EDGE_BUCKETS - 1]++;
    }
}

int64_t lmp_mpeg2_edges(const LmpMpeg2 *m, int *vertical, int *horizontal) {
    const AVFrame *f = m->frame;
    uint8_t column[EDGE_BATCH][EDGE_MAX];
    struct timespec t0, t1;
    int x, y, b, w = f->width, h = f->height;
    if (!m->ready || w > EDGE_MAX || h > EDGE_MAX || w <= 4 * EDGE_SKIP || h <= 4 * EDGE_SKIP) return -1;
    clock_gettime(CLOCK_MONOTONIC, &t0);
    /* huit colonnes relevées par passage : les lignes de l'image sont lues dans l'ordre */
    for (x = EDGE_SKIP + EDGE_STEP / 2; x < w - EDGE_SKIP; x += EDGE_BATCH * EDGE_STEP) {
        int cols = 0;
        while (cols < EDGE_BATCH && x + cols * EDGE_STEP < w - EDGE_SKIP) cols++;
        for (y = EDGE_SKIP; y < h - EDGE_SKIP; y++) {
            const uint8_t *p = f->data[0] + (int64_t) y * f->linesize[0] + x;
            for (b = 0; b < cols; b++) column[b][y - EDGE_SKIP] = p[b * EDGE_STEP];
        }
        for (b = 0; b < cols; b++) edges_of(column[b], h - 2 * EDGE_SKIP, vertical);
    }
    for (y = EDGE_SKIP + EDGE_STEP / 2; y < h - EDGE_SKIP; y += EDGE_STEP)
        edges_of(f->data[0] + (int64_t) y * f->linesize[0] + EDGE_SKIP, w - 2 * EDGE_SKIP, horizontal);
    clock_gettime(CLOCK_MONOTONIC, &t1);
    return (t1.tv_sec - t0.tv_sec) * 1000000000LL + (t1.tv_nsec - t0.tv_nsec);
}

void lmp_mpeg2_flush(LmpMpeg2 *m) {
    avcodec_flush_buffers(m->ctx);
    av_frame_unref(m->frame);
    av_frame_unref(m->tmp);
    m->ready = 0;
    m->draining = 0;
    m->sent = m->received = 0;
    m->prev_w = 0;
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
