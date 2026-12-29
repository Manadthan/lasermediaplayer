package io.github.manadthan.lmplight

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import io.github.manadthan.lmplight.core.Ac3Rule
import io.github.manadthan.lmplight.core.DecoderInfo
import io.github.manadthan.lmplight.core.DecoderRule
import io.github.manadthan.lmplight.core.VideoDecoderRule
import io.github.manadthan.lmplight.dvdnav.DvdNavNative
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import java.util.Locale

/** FEAT-030a S2 / S5 — décodeurs MediaCodec de l'appareil, GPU, et `info.txt` de l'export des journaux. */
object Diagnostics {
    fun decoders(): List<DecoderInfo> {
        val out = ArrayList<DecoderInfo>()
        for (ci in MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos) {
            if (ci.isEncoder) continue
            for (t in ci.supportedTypes) {
                val mime = t.lowercase(Locale.ROOT)
                if (mime !in DecoderRule.MIMES) continue
                val caps: MediaCodecInfo.CodecCapabilities? = runCatching { ci.getCapabilitiesForType(t) }.getOrNull()
                val v = caps?.videoCapabilities
                out += DecoderInfo(
                    name = ci.name,
                    mime = mime,
                    maxWidth = v?.supportedWidths?.upper,
                    maxHeight = v?.supportedHeights?.upper,
                    hardwareFlag = if (Build.VERSION.SDK_INT >= 29) ci.isHardwareAccelerated else null,
                    maxChannels = caps?.audioCapabilities?.maxInputChannelCount,
                )
            }
        }
        return DecoderRule.sorted(out)
    }

    /** Écran « Décodeurs » et `info.txt` : décodeurs MediaCodec + décodeur intégré + libdvdnav (GPLv2, FEAT-031a). */
    fun decodersText(): String {
        val list = decoders()
        return DecoderRule.render(list) + "\n" +
            VideoDecoderRule.render(list, Mpeg2Native.status, EpisodePlayer.THREADS, Tv.on) + Ac3Rule.render(list, Mpeg2Native.status) +
            "\nMenus DVD : ${DvdNavNative.version()} (assets/licenses/DVDNAV-SOURCES.txt)\n"
    }

    @Volatile private var gpuCache: String? = null

    /** Fabricant, modèle et version OpenGL ES du GPU (contexte EGL hors écran, une fois). */
    fun gpu(): String = gpuCache ?: runCatching {
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        EGL14.eglInitialize(d, v, 0, v, 1)
        val cfg = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        EGL14.eglChooseConfig(d, intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE,
            EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE), 0, cfg, 0, 1, n, 0)
        val ctx = EGL14.eglCreateContext(d, cfg[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val s = EGL14.eglCreatePbufferSurface(d, cfg[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        EGL14.eglMakeCurrent(d, s, s, ctx)
        val r = "${GLES20.glGetString(GLES20.GL_VENDOR)} ${GLES20.glGetString(GLES20.GL_RENDERER)} (${GLES20.glGetString(GLES20.GL_VERSION)})"
        EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(d, s); EGL14.eglDestroyContext(d, ctx); EGL14.eglTerminate(d)
        r
    }.getOrDefault("inconnu").also { gpuCache = it }

    fun version(context: Context): String {
        val p = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION") return "${p.versionName} (${p.versionCode})"
    }

    /** Contenu de `info.txt` (S5) ; la 1re ligne est lue par `rp6-report` (`application : <id> <version>`). */
    fun info(context: Context): String = buildString {
        val p = context.packageManager.getPackageInfo(context.packageName, 0)
        append("application : lmplight ").append(p.versionName).append('\n')
        @Suppress("DEPRECATION") append("versionCode : ").append(p.versionCode).append('\n')
        append("paquet : ").append(context.packageName).append('\n')
        append("appareil : ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n")
        append("Android : ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        append("ABI : ").append(Build.SUPPORTED_ABIS.joinToString()).append('\n')
        append("GPU : ").append(gpu()).append('\n')
        append("\n== Décodeurs (FEAT-030a S2 ; matériel / logiciel d'après le nom avant Android 10)\n")
        append(decodersText())
    }
}
