/*
 * LMP Light (FEAT-030a2) — JNI de io.github.manadthan.lmplight.mpeg2.Mpeg2Native (cœur : lmp_mpeg2.c).
 * Rendu Surface (YV12 par ANativeWindow) seulement sur Android : la bibliothèque hôte des tests n'en a pas besoin.
 */
#include <jni.h>
#include <stdint.h>
#include <string.h>

#include "lmp_mpeg2.h"

#if defined(__GLIBC__)
#include <malloc.h>
#endif
#ifdef __ANDROID__
#include <android/native_window.h>
#include <android/native_window_jni.h>
#endif

#define FN(name) Java_io_github_manadthan_lmplight_mpeg2_Mpeg2Native_##name

/* info : 0 largeur, 1 hauteur, 2 PTS, 3 drapeaux (1 I, 2 entrelacée, 4 champ haut d'abord, 8 BT.709),
 *        4 champs répétés, 5 paquets, 6 images rendues, 7 erreurs */
static void put_info(JNIEnv *env, LmpMpeg2 *m, jlongArray info) {
    jlong v[15];
    const LmpFrameInfo *f = lmp_mpeg2_info(m);
    LmpStats s;
    if (!info || (*env)->GetArrayLength(env, info) < 15) return;
    lmp_mpeg2_stats(m, &s);
    v[0] = f->width; v[1] = f->height; v[2] = f->pts;
    v[3] = (f->key ? 1 : 0) | (f->interlaced ? 2 : 0) | (f->top_field_first ? 4 : 0) | (f->bt709 ? 8 : 0);
    v[4] = f->repeat_pict; v[5] = s.packets; v[6] = s.frames; v[7] = s.errors;
    v[8] = f->inside; v[9] = f->across; v[10] = f->detailed; v[11] = f->vote_ns;
    v[12] = f->moving; v[13] = f->moving_inside; v[14] = f->combed;
    (*env)->SetLongArrayRegion(env, info, 0, 15, v);
}

static jstring str(JNIEnv *env, const char *s) { return (*env)->NewStringUTF(env, s ? s : ""); }

JNIEXPORT jstring JNICALL FN(nativeVersion)(JNIEnv *env, jclass c) { (void) c; return str(env, lmp_mpeg2_version()); }
JNIEXPORT jstring JNICALL FN(nativeConfiguration)(JNIEnv *env, jclass c) { (void) c; return str(env, lmp_mpeg2_configuration()); }
JNIEXPORT jstring JNICALL FN(nativeLicense)(JNIEnv *env, jclass c) { (void) c; return str(env, lmp_mpeg2_license()); }

JNIEXPORT jstring JNICALL FN(nativeDecoders)(JNIEnv *env, jclass c) {
    char buf[1024];
    (void) c;
    lmp_mpeg2_decoders(buf, sizeof buf);
    return str(env, buf);
}

JNIEXPORT jint JNICALL FN(nativeOpenCount)(JNIEnv *env, jclass c) { (void) env; (void) c; return lmp_mpeg2_open_count(); }

/* Octets alloués par malloc (glibc, hôte) : contrôle de fuite des tests A2 ; -1 ailleurs. */
JNIEXPORT jlong JNICALL FN(nativeMallocBytes)(JNIEnv *env, jclass c) {
    (void) env; (void) c;
#if defined(__GLIBC__) && (__GLIBC__ > 2 || (__GLIBC__ == 2 && __GLIBC_MINOR__ >= 33))
    return (jlong) mallinfo2().uordblks;
#else
    return -1;
#endif
}

/* Poignée (0 en cas d'échec, cause dans err[0]). */
JNIEXPORT jlong JNICALL FN(nativeOpen)(JNIEnv *env, jclass c, jint threads, jbyteArray extradata, jobjectArray err) {
    char msg[256] = {0};
    jbyte *x = NULL;
    jsize n = 0;
    LmpMpeg2 *m;
    (void) c;
    if (extradata) { n = (*env)->GetArrayLength(env, extradata); x = (*env)->GetByteArrayElements(env, extradata, NULL); }
    m = lmp_mpeg2_open(threads, (const uint8_t *) x, n, msg, sizeof msg);
    if (x) (*env)->ReleaseByteArrayElements(env, extradata, x, JNI_ABORT);
    if (!m && err && (*env)->GetArrayLength(env, err) > 0) (*env)->SetObjectArrayElement(env, err, 0, str(env, msg));
    return (jlong) (intptr_t) m;
}

/* Décode data[offset, offset + size) (ByteBuffer direct) ; 1 si une image est prête, 0 sinon, -1 si data n'est pas
 * un tampon direct. */
JNIEXPORT jint JNICALL FN(nativeDecode)(JNIEnv *env, jclass c, jlong h, jobject data, jint offset, jint size,
                                        jlong pts, jlongArray info) {
    LmpMpeg2 *m = (LmpMpeg2 *) (intptr_t) h;
    uint8_t *p;
    jlong cap;
    int r;
    (void) c;
    if (!m) return -1;
    p = data ? (uint8_t *) (*env)->GetDirectBufferAddress(env, data) : NULL;
    cap = data ? (*env)->GetDirectBufferCapacity(env, data) : -1;
    if (!p || offset < 0 || size < 0 || (jlong) offset + size > cap) return -1;
    r = lmp_mpeg2_decode(m, p + offset, size, pts);
    put_info(env, m, info);
    return r;
}

JNIEXPORT jint JNICALL FN(nativeDrain)(JNIEnv *env, jclass c, jlong h, jlongArray info) {
    LmpMpeg2 *m = (LmpMpeg2 *) (intptr_t) h;
    int r;
    (void) c;
    if (!m) return -1;
    r = lmp_mpeg2_drain(m);
    put_info(env, m, info);
    return r;
}

JNIEXPORT jint JNICALL FN(nativeCopy)(JNIEnv *env, jclass c, jlong h, jobject dst, jint ystride, jint uvstride) {
    LmpMpeg2 *m = (LmpMpeg2 *) (intptr_t) h;
    uint8_t *p;
    (void) c;
    if (!m || !dst) return -1;
    p = (uint8_t *) (*env)->GetDirectBufferAddress(env, dst);
    return lmp_mpeg2_copy(m, p, (*env)->GetDirectBufferCapacity(env, dst), ystride, uvstride);
}

/* FEAT-100 — quantificateurs de l'image prête dans le tampon direct dst ; nombre d'octets, -1 sans mesure. */
JNIEXPORT jint JNICALL FN(nativeQuant)(JNIEnv *env, jclass c, jlong h, jobject dst) {
    LmpMpeg2 *m = (LmpMpeg2 *) (intptr_t) h;
    const LmpFrameInfo *f;
    (void) c;
    if (!m || !dst) return -1;
    if (lmp_mpeg2_quant(m, (uint8_t *) (*env)->GetDirectBufferAddress(env, dst), (*env)->GetDirectBufferCapacity(env, dst)) != 0) return -1;
    f = lmp_mpeg2_info(m);
    return ((f->width + 15) / 16) * ((f->height + 15) / 16);
}

JNIEXPORT jlong JNICALL FN(nativeEdges)(JNIEnv *env, jclass c, jlong h, jintArray edges) {
    int v[2 * LMP_EDGE_BUCKETS] = {0};
    jlong ns;
    (void) c;
    if (!h || !edges || (*env)->GetArrayLength(env, edges) < 2 * LMP_EDGE_BUCKETS) return -1;
    ns = lmp_mpeg2_edges((LmpMpeg2 *) (intptr_t) h, v, v + LMP_EDGE_BUCKETS);
    (*env)->SetIntArrayRegion(env, edges, 0, 2 * LMP_EDGE_BUCKETS, (const jint *) v);
    return ns;
}

JNIEXPORT void JNICALL FN(nativeFlush)(JNIEnv *env, jclass c, jlong h) {
    (void) env; (void) c;
    if (h) lmp_mpeg2_flush((LmpMpeg2 *) (intptr_t) h);
}

JNIEXPORT void JNICALL FN(nativeClose)(JNIEnv *env, jclass c, jlong h) {
    (void) env; (void) c;
    lmp_mpeg2_close((LmpMpeg2 *) (intptr_t) h);
}

/* Rendu d'une image Y, U, V contiguë (VideoDecoderOutputBuffer) sur une Surface en YV12 (variante de FEAT-030a2 Q2).
 * 0 si affichée, < 0 sinon. */
JNIEXPORT jint JNICALL FN(nativeRenderSurface)(JNIEnv *env, jclass c, jobject surface, jobject data, jint w, jint h,
                                               jint ystride, jint uvstride) {
    (void) c;
#ifdef __ANDROID__
    const uint8_t *src = data ? (const uint8_t *) (*env)->GetDirectBufferAddress(env, data) : NULL;
    jlong cap = data ? (*env)->GetDirectBufferCapacity(env, data) : 0;
    ANativeWindow *win;
    ANativeWindow_Buffer buf;
    int y, cw = (w + 1) / 2, ch = (h + 1) / 2, dys, duvs;
    int64_t need;
    uint8_t *dst, *dv, *du;
    const uint8_t *su, *sv;
    if (!src || !surface || w <= 0 || h <= 0 || ystride < w || uvstride < cw) return -1;
    need = (int64_t) ystride * h + (int64_t) uvstride * ch + (int64_t) (ch - 1) * uvstride + cw;
    if (cap < need) return -1;
    win = ANativeWindow_fromSurface(env, surface);
    if (!win) return -2;
    if (ANativeWindow_setBuffersGeometry(win, w, h, 0x32315659 /* HAL_PIXEL_FORMAT_YV12 */) != 0) {
        ANativeWindow_release(win);
        return -3;
    }
    if (ANativeWindow_lock(win, &buf, NULL) != 0) { ANativeWindow_release(win); return -4; }
    if (buf.format != 0x32315659 || !buf.bits || buf.width < w || buf.height < h || buf.stride < w) {
        ANativeWindow_unlockAndPost(win);
        ANativeWindow_release(win);
        return -5;
    }
    dst = (uint8_t *) buf.bits;
    dys = buf.stride;
    duvs = ((dys / 2) + 15) & ~15;                  /* YV12 : pas de chrominance aligné sur 16 */
    dv = dst + (int64_t) dys * buf.height;           /* YV12 : V puis U */
    du = dv + (int64_t) duvs * ((buf.height + 1) / 2);
    su = src + (int64_t) ystride * h;
    sv = su + (int64_t) uvstride * ch;
    for (y = 0; y < h; y++) memcpy(dst + (int64_t) y * dys, src + (int64_t) y * ystride, (size_t) w);
    for (y = 0; y < ch; y++) {
        memcpy(du + (int64_t) y * duvs, su + (int64_t) y * uvstride, (size_t) cw);
        memcpy(dv + (int64_t) y * duvs, sv + (int64_t) y * uvstride, (size_t) cw);
    }
    ANativeWindow_unlockAndPost(win);
    ANativeWindow_release(win);
    return 0;
#else
    (void) env; (void) surface; (void) data; (void) w; (void) h; (void) ystride; (void) uvstride;
    return -100;   /* hôte : pas de Surface */
#endif
}
