/*
 * Laser Media Player Plus — FEAT-007b : lecture des secteurs d'un DVD du lecteur USB pour la copie (DiscCopier).
 *
 * Le libvlc.so de l'AAR exporte liblaser (laser_*) et le libdvdcss du fork (dvdcss_*), qui ouvre une session CSS sur
 * le jeton du lecteur (dvdcss_open_stream2) et obtient les clés de titre par authentification. Ce fichier ne fait
 * que relier Kotlin à ces fonctions, trouvées à l'exécution (dlsym) : aucun lien à la compilation, aucun nouvel AAR.
 * Les secteurs arrivent par laser_read_blocks (callbacks de flux de libdvdcss) ; libdvdcss les déchiffre sur demande.
 * Aucune clé n'est journalisée ni renvoyée à Kotlin.
 *
 * Licence : GPL v2 (celle de LMP).
 */
#include <dlfcn.h>
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/uio.h>
#include <android/log.h>

#define TAG "LmpPlus/Disc"
#define BLOCK 2048

/* dvdcss.h (libdvdcss 1.6 + patch laser du fork) */
typedef struct dvdcss_s *dvdcss_t;
typedef struct {
    int (*pf_seek)(void *p_stream, uint64_t i_pos);
    int (*pf_read)(void *p_stream, void *buffer, int i_read);
    int (*pf_readv)(void *p_stream, const void *p_iovec, int i_blocks);
} dvdcss_stream_cb;
#define DVDCSS_NOFLAGS      0
#define DVDCSS_READ_DECRYPT (1 << 0)
#define DVDCSS_SEEK_KEY     (1 << 1)

/* laser.h */
#define LASER_OK 0

static struct {
    int ready;
    int (*laser_acquire)(int);
    void (*laser_release)(int);
    int (*laser_read_blocks)(int, uint32_t, int, uint8_t *);
    int (*laser_capacity)(int, uint32_t *);
    dvdcss_t (*dvdcss_open_stream2)(const char *, void *, dvdcss_stream_cb *);
    int (*dvdcss_close)(dvdcss_t);
    int (*dvdcss_seek)(dvdcss_t, int, int);
    int (*dvdcss_read)(dvdcss_t, void *, int, int);
    int (*dvdcss_is_scrambled)(dvdcss_t);
} api;

typedef struct {
    int token;
    uint64_t pos;          /* position du flux, en octets (callbacks de libdvdcss) */
    dvdcss_t css;
    uint8_t *buf;
    int buf_blocks;
} disc_t;

static int load(void) {
    if (api.ready) return 1;
    void *h = dlopen("libvlc.so", RTLD_NOW | RTLD_GLOBAL);
    if (!h) { __android_log_print(ANDROID_LOG_ERROR, TAG, "libvlc.so : %s", dlerror()); return 0; }
#define SYM(n) if (!(*(void **)&api.n = dlsym(h, #n))) { \
        __android_log_print(ANDROID_LOG_ERROR, TAG, "symbole absent : %s", #n); return 0; }
    SYM(laser_acquire) SYM(laser_release) SYM(laser_read_blocks) SYM(laser_capacity)
    SYM(dvdcss_open_stream2) SYM(dvdcss_close) SYM(dvdcss_seek) SYM(dvdcss_read) SYM(dvdcss_is_scrambled)
#undef SYM
    api.ready = 1;
    return 1;
}

/* --- flux de libdvdcss : les secteurs du lecteur --- */
static int cb_seek(void *p, uint64_t pos) { ((disc_t *)p)->pos = pos; return 0; }

static int cb_read(void *p, void *buffer, int size) {
    disc_t *d = p;
    int n = api.laser_read_blocks(d->token, (uint32_t)(d->pos / BLOCK), size / BLOCK, buffer);
    if (n < 0) return n;
    d->pos += (uint64_t)n * BLOCK;
    return n * BLOCK;
}

static int cb_readv(void *p, const void *iov, int blocks) {
    const struct iovec *v = iov;
    int total = 0;
    while (blocks > 0) {
        int n = (int)(v->iov_len / BLOCK);
        if (n > blocks) n = blocks;
        int r = cb_read(p, v->iov_base, n * BLOCK);
        if (r < 0) return total > 0 ? total : r;
        total += r;
        if (r < n * BLOCK) break;
        blocks -= n; v++;
    }
    return total;
}

static dvdcss_stream_cb callbacks = { cb_seek, cb_read, cb_readv };

#define JNI(name) Java_io_github_manadthan_lmpplus_copy_NativeDisc_##name

/* Ouvre le disque du lecteur [token] (déjà réclamé par l'appli) : claim liblaser + session CSS de libdvdcss.
 * Renvoie un pointeur opaque, ou 0. */
JNIEXPORT jlong JNICALL JNI(nativeOpen)(JNIEnv *env, jclass cls, jint token) {
    (void)env; (void)cls;
    if (!load()) return 0;
    if (api.laser_acquire(token) != LASER_OK) return 0;
    disc_t *d = calloc(1, sizeof *d);
    if (!d) { api.laser_release(token); return 0; }
    d->token = token;
    char name[16];
    snprintf(name, sizeof name, "%d", token);
    d->css = api.dvdcss_open_stream2(name, d, &callbacks);
    if (!d->css) {
        __android_log_print(ANDROID_LOG_ERROR, TAG, "libdvdcss : ouverture impossible");
        api.laser_release(token); free(d); return 0;
    }
    return (jlong)(intptr_t)d;
}

/* Taille du disque en secteurs, ou un statut négatif. */
JNIEXPORT jlong JNICALL JNI(nativeCapacity)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    disc_t *d = (disc_t *)(intptr_t)h;
    uint32_t n = 0;
    int st = api.laser_capacity(d->token, &n);
    return st == LASER_OK ? (jlong)n : (jlong)st;
}

/* Le disque est-il chiffré CSS (d'après libdvdcss) ? */
JNIEXPORT jboolean JNICALL JNI(nativeScrambled)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    return api.dvdcss_is_scrambled(((disc_t *)(intptr_t)h)->css) ? JNI_TRUE : JNI_FALSE;
}

/*
 * Lit [count] secteurs à [lba] dans out[0..count*2048[. [keyAt] ≥ 0 : demande d'abord la clé de titre de l'ensemble de
 * VOB qui commence à ce secteur (dvdcss_seek DVDCSS_SEEK_KEY). [decrypt] : secteurs brouillés déchiffrés par libdvdcss.
 * Renvoie le nombre de secteurs lus (lecture courte possible), ou un statut négatif (-1 : libdvdcss).
 */
JNIEXPORT jint JNICALL JNI(nativeRead)(JNIEnv *env, jclass cls, jlong h, jint lba, jint count, jbyteArray out,
                                         jint keyAt, jboolean decrypt) {
    (void)cls;
    disc_t *d = (disc_t *)(intptr_t)h;
    if (count <= 0) return 0;
    if (d->buf_blocks < count) {
        uint8_t *b = realloc(d->buf, (size_t)count * BLOCK);
        if (!b) return -1;
        d->buf = b; d->buf_blocks = count;
    }
    if (keyAt >= 0 && api.dvdcss_seek(d->css, keyAt, DVDCSS_SEEK_KEY) < 0) return -1;
    if (api.dvdcss_seek(d->css, lba, DVDCSS_NOFLAGS) < 0) return -1;
    int n = api.dvdcss_read(d->css, d->buf, count, decrypt ? DVDCSS_READ_DECRYPT : DVDCSS_NOFLAGS);
    if (n > 0) (*env)->SetByteArrayRegion(env, out, 0, n * BLOCK, (const jbyte *)d->buf);
    return n;
}

JNIEXPORT void JNICALL JNI(nativeClose)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    disc_t *d = (disc_t *)(intptr_t)h;
    if (!d) return;
    api.dvdcss_close(d->css);
    api.laser_release(d->token);
    free(d->buf);
    free(d);
}

/* --- FEAT-060 : CD audio. Pas de session CSS ; symboles cherchés à part, la copie de DVD n'en dépend pas. --- */
#define CD_SECTOR 2352
#define LASER_CD_SECTOR_AUDIO 0

static struct {
    int ready;
    int (*laser_read_cd_blocks)(int, uint32_t, int, int, uint8_t *);
    int (*laser_scsi_cdb)(int, const uint8_t *, int, uint8_t *, int, int, int *);
} cd_api;

typedef struct {
    int token;
    uint8_t *buf;
    int buf_blocks;
} cd_t;

static int load_cd(void) {
    if (cd_api.ready) return 1;
    if (!load()) return 0;
    void *h = dlopen("libvlc.so", RTLD_NOW | RTLD_GLOBAL);
    if (!h) return 0;
#define SYM(n) if (!(*(void **)&cd_api.n = dlsym(h, #n))) { \
        __android_log_print(ANDROID_LOG_ERROR, TAG, "symbole absent : %s", #n); return 0; }
    SYM(laser_read_cd_blocks) SYM(laser_scsi_cdb)
#undef SYM
    cd_api.ready = 1;
    return 1;
}

#define JNI_CD(name) Java_io_github_manadthan_lmpplus_copy_NativeCd_##name

JNIEXPORT jlong JNICALL JNI_CD(nativeOpen)(JNIEnv *env, jclass cls, jint token) {
    (void)env; (void)cls;
    if (!load_cd()) return 0;
    if (api.laser_acquire(token) != LASER_OK) return 0;
    cd_t *d = calloc(1, sizeof *d);
    if (!d) { api.laser_release(token); return 0; }
    d->token = token;
    return (jlong)(intptr_t)d;
}

/* READ TOC, format 0 (pistes) ou 1 (sessions), adresses en secteurs ; null si le lecteur ne répond pas. */
JNIEXPORT jbyteArray JNICALL JNI_CD(nativeToc)(JNIEnv *env, jclass cls, jlong h, jint format) {
    (void)cls;
    cd_t *d = (cd_t *)(intptr_t)h;
    uint8_t toc[4 + 100 * 8] = { 0 };
    const uint8_t cdb[10] = { 0x43, 0, (uint8_t)(format & 0x0F), 0, 0, 0, 0, sizeof toc >> 8, sizeof toc & 0xFF, 0 };
    int got = 0;
    if (cd_api.laser_scsi_cdb(d->token, cdb, sizeof cdb, toc, sizeof toc, 1, &got) != LASER_OK || got < 4) return NULL;
    if (got > (int)sizeof toc) got = sizeof toc;
    jbyteArray out = (*env)->NewByteArray(env, got);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, got, (const jbyte *)toc);
    return out;
}

/* [count] secteurs audio à [lba] ; nombre lu (lecture courte possible) ou statut négatif de liblaser. */
JNIEXPORT jint JNICALL JNI_CD(nativeRead)(JNIEnv *env, jclass cls, jlong h, jint lba, jint count, jbyteArray out) {
    (void)cls;
    cd_t *d = (cd_t *)(intptr_t)h;
    if (count <= 0) return 0;
    if (d->buf_blocks < count) {
        uint8_t *b = realloc(d->buf, (size_t)count * CD_SECTOR);
        if (!b) return -1;
        d->buf = b; d->buf_blocks = count;
    }
    int n = cd_api.laser_read_cd_blocks(d->token, (uint32_t)lba, count, LASER_CD_SECTOR_AUDIO, d->buf);
    if (n > 0) (*env)->SetByteArrayRegion(env, out, 0, n * CD_SECTOR, (const jbyte *)d->buf);
    return n;
}

JNIEXPORT void JNICALL JNI_CD(nativeClose)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    cd_t *d = (cd_t *)(intptr_t)h;
    if (!d) return;
    api.laser_release(d->token);
    free(d->buf);
    free(d);
}
