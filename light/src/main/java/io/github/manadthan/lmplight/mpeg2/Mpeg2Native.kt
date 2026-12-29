package io.github.manadthan.lmplight.mpeg2

import io.github.manadthan.lmplight.core.IntegratedDecoder
import java.nio.ByteBuffer

/**
 * FEAT-030a2 — bibliothèque native de Light (`liblmplight.so` : FFmpeg réduit au décodeur `mpeg2video` + JNI).
 * Sur Android : `System.loadLibrary("lmplight")` ; dans les tests JVM : la bibliothèque hôte de la propriété
 * `light.native` (même code C, FFmpeg de la même version). Absente ou refusée (ABI) → [status] dit pourquoi (S4).
 */
object Mpeg2Native {
    /** Taille du tableau `info` de [nativeDecode] / [nativeDrain]. */
    const val INFO = 15
    const val FLAG_KEY = 1L
    const val FLAG_INTERLACED = 2L
    const val FLAG_TFF = 4L
    const val FLAG_BT709 = 8L

    /** État du décodeur intégré, établi au premier usage. */
    val status: IntegratedDecoder by lazy { load() }

    private fun load(): IntegratedDecoder {
        val host = System.getProperty("light.native")
        val loaded = runCatching { if (host != null) System.load(host) else System.loadLibrary("lmplight") }
        loaded.exceptionOrNull()?.let { return IntegratedDecoder(null, cause(it)) }
        return runCatching { IntegratedDecoder(nativeVersion(), null, nativeDecoders(), nativeLicense()) }
            .getOrElse { IntegratedDecoder(null, cause(it)) }
    }

    private fun cause(t: Throwable): String = when (t) {
        is UnsatisfiedLinkError -> "bibliothèque liblmplight.so absente ou refusée par l'appareil : " +
            (t.message ?: "").substringAfterLast(": ").take(160).ifEmpty { "UnsatisfiedLinkError" }
        else -> "${t.javaClass.simpleName} : ${t.message}"
    }

    @JvmStatic external fun nativeVersion(): String
    @JvmStatic external fun nativeConfiguration(): String
    @JvmStatic external fun nativeLicense(): String
    @JvmStatic external fun nativeDecoders(): String
    @JvmStatic external fun nativeOpenCount(): Int
    @JvmStatic external fun nativeMallocBytes(): Long
    /** Poignée, ou 0 (cause dans `err[0]`). */
    @JvmStatic external fun nativeOpen(threads: Int, extradata: ByteArray?, err: Array<String?>?): Long
    /** 1 : une image est prête (`info` : largeur, hauteur, PTS, drapeaux, champs répétés, paquets, images, erreurs ;
     * FEAT-045 : votes de l'image précédente — même image, à cheval, blocs détaillés ou -1 — et durée en ns). */
    @JvmStatic external fun nativeDecode(handle: Long, data: ByteBuffer, offset: Int, size: Int, pts: Long, info: LongArray?): Int
    @JvmStatic external fun nativeDrain(handle: Long, info: LongArray?): Int
    /** Copie l'image prête en Y, U, V contigus dans le tampon direct [dst] ; 0 si copiée. */
    @JvmStatic external fun nativeCopy(handle: Long, dst: ByteBuffer, yStride: Int, uvStride: Int): Int
    /** FEAT-100 : quantificateur de chaque macrobloc de l'image prête, dans le tampon direct [dst] ; nombre d'octets, -1 : pas de mesure. */
    @JvmStatic external fun nativeQuant(handle: Long, dst: ByteBuffer): Int
    /** FEAT-065 : largeurs des contours de l'image prête, ajoutées à [edges] (verticale puis horizontale) ; durée en ns, -1 : pas de mesure. */
    @JvmStatic external fun nativeEdges(handle: Long, edges: IntArray): Long
    @JvmStatic external fun nativeFlush(handle: Long)
    @JvmStatic external fun nativeClose(handle: Long)
    @JvmStatic external fun nativeRenderSurface(surface: Any, data: ByteBuffer, width: Int, height: Int, yStride: Int, uvStride: Int): Int

    // FEAT-045b S5 — heure réelle d'affichage (fil GL, surface EGL courante)
    /** Heures annoncées par Android : bit 0 affichage, bit 1 composition, bit 2 prise en compte ; 0 : aucune. */
    @JvmStatic external fun nativeDisplayInit(): Int
    /** Numéro de l'image du prochain échange de tampons, ou -1. */
    @JvmStatic external fun nativeNextFrameId(): Long
    /** Heure [which] (n° de bit) : `System.nanoTime`, -2 : pas encore connue, -1 : inconnue, -3 : demande refusée. */
    @JvmStatic external fun nativePresentTime(frameId: Long, which: Int): Long
}
