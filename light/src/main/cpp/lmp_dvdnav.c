/*
 * LMP Light (FEAT-031a) — pont JNI autour de libdvdnav 6.1.1 + libdvdread 6.1.3 (GPLv2) pour les menus DVD natifs.
 * Branché sur un lecteur d'octets Java/Kotlin (RangeFetcher / cache de blocs) via dvdnav_open_stream2 :
 * zéro accès fichier direct requis, fonctionne aussi bien sur Google Drive qu'en mode hors-ligne.
 * Dès la bascule vers un épisode, nativeClose() libère toute la session (0 thread, 0 mémoire native résiduelle).
 */
#include <jni.h>
#include <stdatomic.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/uio.h>

#include <dvdnav/dvdnav.h>
#include <dvdnav/dvdnav_events.h>

#define FN(name) Java_io_github_manadthan_lmplight_dvdnav_DvdNavNative_##name

static atomic_int g_open_count = 0;

typedef struct {
    dvdnav_t *nav;
    dvdnav_stream_cb scb;
    dvdnav_logger_cb lcb;
    JNIEnv *env;           /* valide pendant la durée de l'appel JNI courant */
    jobject reader;        /* GlobalRef vers DvdNavReader */
    jmethodID read_mid;    /* int readAt(long offset, byte[] dst, int len) */
    jbyteArray tmp;        /* GlobalRef vers un tampon réutilisable (64 Kio) */
    int tmp_cap;
    uint64_t pos;
    uint32_t clut[16];
    int has_clut;
    int current_btn;
    char last_err[256];
} LmpDvdNav;

static int cb_seek(void *priv, uint64_t i_pos) {
    LmpDvdNav *s = (LmpDvdNav *) priv;
    if (!s) return -1;
    s->pos = i_pos;
    return 0;
}

static int cb_read(void *priv, void *buffer, int i_read) {
    LmpDvdNav *s = (LmpDvdNav *) priv;
    JNIEnv *env;
    int total = 0;
    uint8_t *dst = (uint8_t *) buffer;
    if (!s || !s->env || !s->reader || i_read <= 0) return 0;
    env = s->env;
    while (total < i_read) {
        int chunk = i_read - total;
        if (chunk > s->tmp_cap) chunk = s->tmp_cap;
        jint got = (*env)->CallIntMethod(env, s->reader, s->read_mid, (jlong) s->pos, s->tmp, (jint) chunk);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            return total > 0 ? total : -1;
        }
        if (got <= 0) break;
        if (got > chunk) got = chunk;
        (*env)->GetByteArrayRegion(env, s->tmp, 0, got, (jbyte *) (dst + total));
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            return total > 0 ? total : -1;
        }
        s->pos += (uint64_t) got;
        total += got;
        if (got < chunk) break;
    }
    return total;
}

static int cb_readv(void *priv, void *p_iovec, int i_blocks) {
    struct iovec *iov = (struct iovec *) p_iovec;
    int total = 0;
    for (int i = 0; i < i_blocks; i++) {
        int n = cb_read(priv, iov[i].iov_base, (int) iov[i].iov_len);
        if (n < 0) return total > 0 ? total : -1;
        total += n;
        if (n < (int) iov[i].iov_len) break;
    }
    return total;
}

static void cb_log(void *priv, dvdnav_logger_level_t level, const char *fmt, va_list args) {
    LmpDvdNav *s = (LmpDvdNav *) priv;
    if (!s || level == DVDNAV_LOGGER_LEVEL_DEBUG) return;
    vsnprintf(s->last_err, sizeof s->last_err, fmt, args);
}

static jstring jstr(JNIEnv *env, const char *s) { return (*env)->NewStringUTF(env, s ? s : ""); }

JNIEXPORT jstring JNICALL FN(nativeVersion)(JNIEnv *env, jclass c) {
    (void) c;
    return jstr(env, "libdvdread 6.1.3 / libdvdnav 6.1.1 (GPLv2)");
}

JNIEXPORT jint JNICALL FN(nativeOpenCount)(JNIEnv *env, jclass c) {
    (void) env; (void) c;
    return atomic_load(&g_open_count);
}

JNIEXPORT jlong JNICALL FN(nativeOpen)(JNIEnv *env, jclass c, jobject reader, jobjectArray err) {
    LmpDvdNav *s;
    jclass rcls;
    jbyteArray local_tmp;
    (void) c;
    if (!reader) return 0;
    s = (LmpDvdNav *) calloc(1, sizeof(LmpDvdNav));
    if (!s) return 0;
    s->env = env;
    s->reader = (*env)->NewGlobalRef(env, reader);
    rcls = (*env)->GetObjectClass(env, reader);
    if (rcls) {
        s->read_mid = (*env)->GetMethodID(env, rcls, "readAt", "(J[BI)I");
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            s->read_mid = NULL;
        }
        (*env)->DeleteLocalRef(env, rcls);
    }
    s->tmp_cap = 65536;
    if (s->reader && s->read_mid) {
        local_tmp = (*env)->NewByteArray(env, s->tmp_cap);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            local_tmp = NULL;
        }
        if (local_tmp) {
            s->tmp = (jbyteArray) (*env)->NewGlobalRef(env, local_tmp);
            (*env)->DeleteLocalRef(env, local_tmp);
        }
    }

    if (!s->reader || !s->read_mid || !s->tmp) {
        if (s->reader) (*env)->DeleteGlobalRef(env, s->reader);
        if (s->tmp) (*env)->DeleteGlobalRef(env, s->tmp);
        free(s);
        return 0;
    }

    s->scb.pf_seek = cb_seek;
    s->scb.pf_read = cb_read;
    s->scb.pf_readv = cb_readv;
    s->lcb.pf_log = cb_log;

    if (dvdnav_open_stream2(&s->nav, s, &s->lcb, &s->scb) != DVDNAV_STATUS_OK || !s->nav) {
        if (err && (*env)->GetArrayLength(env, err) > 0) {
            (*env)->SetObjectArrayElement(env, err, 0, jstr(env, s->last_err[0] ? s->last_err : "dvdnav_open_stream2 failed"));
        }
        (*env)->DeleteGlobalRef(env, s->reader);
        (*env)->DeleteGlobalRef(env, s->tmp);
        free(s);
        return 0;
    }
    dvdnav_set_readahead_flag(s->nav, 0);
    dvdnav_set_PGC_positioning_flag(s->nav, 1);
    s->env = NULL;
    atomic_fetch_add(&g_open_count, 1);
    return (jlong) (intptr_t) s;
}

JNIEXPORT void JNICALL FN(nativeClose)(JNIEnv *env, jclass c, jlong h) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    (void) c;
    if (!s) return;
    s->env = env;
    if (s->nav) {
        dvdnav_close(s->nav);
        s->nav = NULL;
    }
    if (s->reader) (*env)->DeleteGlobalRef(env, s->reader);
    if (s->tmp) (*env)->DeleteGlobalRef(env, s->tmp);
    free(s);
    atomic_fetch_sub(&g_open_count, 1);
}

/* meta[0]=len, meta[1]=param(still/btn), meta[2]=is_vts, meta[3]=title, meta[4]=part, meta[5]=highlight_btn */
JNIEXPORT jint JNICALL FN(nativeNextBlock)(JNIEnv *env, jclass c, jlong h, jbyteArray buf, jintArray meta) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    uint8_t local[DVD_VIDEO_LB_LEN];
    int event = -1, len = 0;
    jint m[6] = {0, 0, 0, 0, 0, 0};
    int32_t title = 0, part = 0;
    (void) c;
    if (!s || !s->nav || !buf || (*env)->GetArrayLength(env, buf) < DVD_VIDEO_LB_LEN) return -1;
    s->env = env;
    if (dvdnav_get_next_block(s->nav, local, &event, &len) == DVDNAV_STATUS_ERR) {
        s->env = NULL;
        return -1;
    }
    if (event == DVDNAV_BLOCK_OK && len > 0) {
        (*env)->SetByteArrayRegion(env, buf, 0, len, (const jbyte *) local);
    } else if (event == DVDNAV_STILL_FRAME) {
        dvdnav_still_event_t *se = (dvdnav_still_event_t *) local;
        m[1] = se->length;
    } else if (event == DVDNAV_HIGHLIGHT) {
        dvdnav_highlight_event_t *he = (dvdnav_highlight_event_t *) local;
        s->current_btn = he->buttonN;
        m[1] = he->buttonN;
    } else if (event == DVDNAV_SPU_CLUT_CHANGE && len >= 64) {
        memcpy(s->clut, local, 64);
        s->has_clut = 1;
    } else if (event == DVDNAV_WAIT) {
        dvdnav_wait_skip(s->nav);
    }
    m[0] = len;
    m[2] = dvdnav_is_domain_vts(s->nav) ? 1 : 0;
    if (dvdnav_current_title_info(s->nav, &title, &part) == DVDNAV_STATUS_OK) {
        m[3] = title;
        m[4] = part;
    }
    m[5] = s->current_btn;
    if (meta && (*env)->GetArrayLength(env, meta) >= 6) {
        (*env)->SetIntArrayRegion(env, meta, 0, 6, m);
    }
    s->env = NULL;
    return event;
}

JNIEXPORT void JNICALL FN(nativeStillSkip)(JNIEnv *env, jclass c, jlong h) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    (void) c;
    if (!s || !s->nav) return;
    s->env = env;
    dvdnav_still_skip(s->nav);
    s->env = NULL;
}

/* Retourne [id, x1, y1, x2, y2, ...] pour chaque bouton actif du menu courant (5 ints par bouton). */
JNIEXPORT jintArray JNICALL FN(nativeButtons)(JNIEnv *env, jclass c, jlong h) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    pci_t *pci;
    int n, i;
    jint *arr;
    jintArray out;
    (void) c;
    if (!s || !s->nav) return (*env)->NewIntArray(env, 0);
    s->env = env;
    pci = dvdnav_get_current_nav_pci(s->nav);
    if (!pci || pci->hli.hl_gi.hli_ss == 0 || pci->hli.hl_gi.btn_ns == 0) {
        s->env = NULL;
        return (*env)->NewIntArray(env, 0);
    }
    n = pci->hli.hl_gi.btn_ns;
    if (n > 36) n = 36;
    arr = (jint *) malloc((size_t) n * 5 * sizeof(jint));
    if (!arr) { s->env = NULL; return (*env)->NewIntArray(env, 0); }
    for (i = 0; i < n; i++) {
        const btni_t *b = &pci->hli.btnit[i];
        arr[i * 5 + 0] = i + 1;
        arr[i * 5 + 1] = b->x_start;
        arr[i * 5 + 2] = b->y_start;
        arr[i * 5 + 3] = b->x_end;
        arr[i * 5 + 4] = b->y_end;
    }
    out = (*env)->NewIntArray(env, n * 5);
    if (out) (*env)->SetIntArrayRegion(env, out, 0, n * 5, arr);
    free(arr);
    s->env = NULL;
    return out;
}

JNIEXPORT jint JNICALL FN(nativeMouseActivate)(JNIEnv *env, jclass c, jlong h, jint x, jint y) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    pci_t *pci;
    int ok;
    (void) c;
    if (!s || !s->nav) return 0;
    s->env = env;
    pci = dvdnav_get_current_nav_pci(s->nav);
    ok = (pci && dvdnav_mouse_activate(s->nav, pci, x, y) == DVDNAV_STATUS_OK) ? 1 : 0;
    s->env = NULL;
    return ok;
}

JNIEXPORT jint JNICALL FN(nativeActivateButton)(JNIEnv *env, jclass c, jlong h, jint button) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    pci_t *pci;
    int ok;
    (void) c;
    if (!s || !s->nav) return 0;
    s->env = env;
    pci = dvdnav_get_current_nav_pci(s->nav);
    ok = (pci && dvdnav_button_select_and_activate(s->nav, pci, button) == DVDNAV_STATUS_OK) ? 1 : 0;
    s->env = NULL;
    return ok;
}

JNIEXPORT jint JNICALL FN(nativeJumpMenu)(JNIEnv *env, jclass c, jlong h, jint menuId) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    int ok;
    (void) c;
    if (!s || !s->nav) return 0;
    s->env = env;
    ok = (dvdnav_menu_call(s->nav, (DVDMenuID_t) menuId) == DVDNAV_STATUS_OK) ? 1 : 0;
    s->env = NULL;
    return ok;
}

JNIEXPORT jint JNICALL FN(nativeClut)(JNIEnv *env, jclass c, jlong h, jintArray out) {
    LmpDvdNav *s = (LmpDvdNav *) (intptr_t) h;
    (void) c;
    if (!s || !s->has_clut || !out || (*env)->GetArrayLength(env, out) < 16) return 0;
    (*env)->SetIntArrayRegion(env, out, 0, 16, (const jint *) s->clut);
    return 1;
}
