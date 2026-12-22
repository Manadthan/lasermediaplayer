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

/* Surface EGL courante : 1 si l'écran donne ses heures d'affichage. */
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
    if (!sup(d, s, EGL_DISPLAY_PRESENT_TIME_ANDROID)) { eglGetError(); return 0; }
    return 1;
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

/* Heure d'affichage (ns, CLOCK_MONOTONIC) de l'image [id] ; -2 : pas encore connue ; -1 : inconnue ou jamais affichée. */
JNIEXPORT jlong JNICALL FN(nativePresentTime)(JNIEnv *env, jclass c, jlong id) {
    (void) env; (void) c;
#ifdef __ANDROID__
    const EGLint names[1] = { EGL_DISPLAY_PRESENT_TIME_ANDROID };
    EGLnsecsANDROID v[1] = { -1 };
    if (!p_times || !p_times(eglGetCurrentDisplay(), eglGetCurrentSurface(EGL_DRAW), (EGLuint64KHR) id, 1, names, v)) {
        eglGetError();
        return -1;
    }
    return v[0] == EGL_TIMESTAMP_PENDING_ANDROID ? -2 : v[0] <= 0 ? -1 : (jlong) v[0];
#else
    (void) id;
    return -1;
#endif
}
