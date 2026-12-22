/* FEAT-045b S5 — heure réelle d'affichage de chaque image (EGL_ANDROID_get_frame_timestamps, Android 8+), sur le fil GL.
 * Sans l'extension : nativeDisplayInit rend 0 et l'application garde son estimation. */
#include <jni.h>
#include <stdint.h>

#ifdef __ANDROID__
#include <EGL/egl.h>
#include <EGL/eglext.h>

static PFNEGLGETNEXTFRAMEIDANDROIDPROC p_next;
static PFNEGLGETFRAMETIMESTAMPSANDROIDPROC p_times;
#endif

#define FN(name) Java_io_github_manadthan_lmplight_mpeg2_Mpeg2Native_##name

#ifdef __ANDROID__
/* Par ordre de préférence : affichage, début de composition, prise de l'image par le compositeur (décalage constant). */
static const EGLint k_names[3] = { EGL_DISPLAY_PRESENT_TIME_ANDROID, EGL_FIRST_COMPOSITION_START_TIME_ANDROID,
                                   EGL_COMPOSITION_LATCH_TIME_ANDROID };
#endif

/* Surface EGL courante : masque des heures annoncées (bit i : k_names[i]), 0 si aucune. */
JNIEXPORT jint JNICALL FN(nativeDisplayInit)(JNIEnv *env, jclass c) {
    (void) env; (void) c;
#ifdef __ANDROID__
    EGLDisplay d = eglGetCurrentDisplay();
    EGLSurface s = eglGetCurrentSurface(EGL_DRAW);
    PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC sup =
        (PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC) eglGetProcAddress("eglGetFrameTimestampSupportedANDROID");
    p_next = (PFNEGLGETNEXTFRAMEIDANDROIDPROC) eglGetProcAddress("eglGetNextFrameIdANDROID");
    p_times = (PFNEGLGETFRAMETIMESTAMPSANDROIDPROC) eglGetProcAddress("eglGetFrameTimestampsANDROID");
    if (d == EGL_NO_DISPLAY || s == EGL_NO_SURFACE || !sup || !p_next || !p_times) return 0;
    if (!eglSurfaceAttrib(d, s, EGL_TIMESTAMPS_ANDROID, EGL_TRUE)) { eglGetError(); return 0; }
    int i, mask = 0;
    for (i = 0; i < 3; i++) if (sup(d, s, k_names[i])) mask |= 1 << i;
    eglGetError();
    return mask;
#else
    return 0;
#endif
}

/* Numéro de l'image du prochain échange de tampons, ou -1. */
JNIEXPORT jlong JNICALL FN(nativeNextFrameId)(JNIEnv *env, jclass c) {
    (void) env; (void) c;
#ifdef __ANDROID__
    EGLuint64KHR id = 0;
    if (!p_next || !p_next(eglGetCurrentDisplay(), eglGetCurrentSurface(EGL_DRAW), &id)) { eglGetError(); return -1; }
    return (jlong) id;
#else
    return -1;
#endif
}

/* Heure [which] (0 à 2, voir k_names ; ns, CLOCK_MONOTONIC) de l'image [id] ; -2 : pas encore connue ; -1 : inconnue ;
 * -3 : demande refusée (image trop ancienne, surface sans relevé). */
JNIEXPORT jlong JNICALL FN(nativePresentTime)(JNIEnv *env, jclass c, jlong id, jint which) {
    (void) env; (void) c;
#ifdef __ANDROID__
    EGLnsecsANDROID v[1] = { -1 };
    if (which < 0 || which > 2) return -1;
    if (!p_times || !p_times(eglGetCurrentDisplay(), eglGetCurrentSurface(EGL_DRAW), (EGLuint64KHR) id, 1, &k_names[which], v)) {
        eglGetError();
        return -3;
    }
    return v[0] == EGL_TIMESTAMP_PENDING_ANDROID ? -2 : v[0] <= 0 ? -1 : (jlong) v[0];
#else
    (void) id; (void) which;
    return -1;
#endif
}
