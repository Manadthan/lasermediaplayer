package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * FEAT-051 — dos de la boîte d'un DVD : une image du dossier des ISO, nommée comme la jaquette avant avec [SUFFIX] à la
 * fin (`DBZ_Vol_18-back.jpg`). Recherche dans la liste du dossier déjà lue ; aucune requête de liste.
 */
object BackCover {
    const val SUFFIX = "-back"
    /** Une numérisation lisible dépasse souvent les 5 Mo admis pour une jaquette avant. */
    const val MAX_BYTES = 15L * 1024 * 1024
    private val LOCAL_COVER_EXT = CloudMediaCache.COVER_EXT + "webp"

    fun isBack(path: String): Boolean = base(path).endsWith(SUFFIX, ignoreCase = true)

    /**
     * Dos du disque parmi [images], ou null : au nom de l'ISO dans son dossier, puis au [discId], puis au nom de l'ISO ou
     * à l'étiquette [label] dans n'importe quel sous-dossier (majuscules et ponctuation ignorées, comme la jaquette avant).
     */
    fun find(images: List<CloudFile>, isoPath: String, label: String, discId: String?): CloudFile? {
        val backs = images.filter { it.size > 0 && isBack(it.path) && ext(it.path) in CloudMediaCache.COVER_EXT }
        if (backs.isEmpty()) return null
        fun stem(f: CloudFile) = base(f.path).dropLast(SUFFIX.length)
        val isoBase = base(isoPath)
        backs.firstOrNull { folder(it.path) == folder(isoPath) && stem(it).equals(isoBase, ignoreCase = true) }?.let { return it }
        val id = discId?.trim().orEmpty()
        if (id.isNotEmpty()) backs.firstOrNull { stem(it).equals(id, ignoreCase = true) }?.let { return it }
        for (name in listOf(isoBase, label)) {
            val n = norm(name)
            if (n.isNotEmpty()) backs.firstOrNull { norm(stem(it)) == n }?.let { return it }
        }
        return null
    }

    /** Le dos téléchargé avec le disque (dossier `media/` hors-ligne), ou null. */
    fun findLocal(files: List<File>, isoName: String, label: String, discId: String?): File? {
        val byName = files.filter { it.isFile }.associateBy { it.name }
        val images = byName.values.map { CloudFile(it.name, it.name, it.length(), null) }
        return find(images, isoName.substringAfterLast('/'), label, discId)?.let { byName[it.path] }
    }

    /** Jaquette avant d'un dossier `media/` hors-ligne : première image qui n'est pas un dos (S5). */
    fun frontOf(files: List<File>): File? = files.firstOrNull { ext(it.name) in LOCAL_COVER_EXT && !isBack(it.name) }

    /** S8 — le fichier du dos (cache disque, sinon téléchargé) ; trop lourd ou en erreur : null et la cause à [onError]. */
    fun fetch(file: CloudFile, cache: CloudMediaCache, onError: (Throwable) -> Unit): File? = runCatching {
        if (file.size > MAX_BYTES) throw IOException("image de ${(file.size + (1 shl 20) - 1) shr 20} Mo, maximum ${MAX_BYTES shr 20} Mo")
        cache.fetch(file, MAX_BYTES)
    }.onFailure(onError).getOrNull()

    /** Réduction (puissance de 2) pour que le plus grand côté tienne dans [maxSide]. */
    fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        var s = 1
        while (maxOf(width, height) / s > maxSide) s *= 2
        return s
    }

    /** Taille affichée : la plus grande qui tient dans [maxW] × [maxH], proportions gardées. */
    fun fit(width: Int, height: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
        val k = minOf(maxW.toDouble() / width, maxH.toDouble() / height)
        return (width * k).toInt().coerceAtLeast(1) to (height * k).toInt().coerceAtLeast(1)
    }

    private fun base(path: String) = path.substringAfterLast('/').substringBeforeLast('.')
    private fun folder(path: String) = path.substringBeforeLast('/', "")
    private fun ext(path: String) = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
    private fun norm(s: String) = s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "")
}

/**
 * FEAT-051 S2 — zoom d'une image dans une vue : [zoom] de 1 (image entière) à [MAX_ZOOM] ; l'image reste centrée tant
 * qu'elle est plus petite que la vue, sinon ses bords ne quittent jamais ceux de la vue.
 */
class ZoomGeometry(private val viewW: Float, private val viewH: Float, private val imageW: Float, private val imageH: Float) {
    private val fit = minOf(viewW / imageW, viewH / imageH)
    var zoom = 1f; private set
    var left = 0f; private set
    var top = 0f; private set
    /** Pixels d'écran par pixel d'image. */
    val scale get() = fit * zoom
    val width get() = imageW * scale
    val height get() = imageH * scale

    init { clamp() }

    /** Agrandit de [factor] ; le point de l'image sous ([x], [y]) y reste, sauf au bord. */
    fun zoomBy(factor: Float, x: Float, y: Float) {
        if (!factor.isFinite() || factor <= 0f) return
        val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val k = next / zoom
        left = x - (x - left) * k
        top = y - (y - top) * k
        zoom = next
        clamp()
    }

    fun pan(dx: Float, dy: Float) { left += dx; top += dy; clamp() }

    /** Double toucher : image entière → agrandie sur le point touché ; agrandie → image entière. */
    fun toggle(x: Float, y: Float) = zoomBy(if (zoom > 1.01f) 1f / zoom else DOUBLE_TAP_ZOOM, x, y)

    private fun clamp() {
        left = if (width <= viewW) (viewW - width) / 2 else left.coerceIn(viewW - width, 0f)
        top = if (height <= viewH) (viewH - height) / 2 else top.coerceIn(viewH - height, 0f)
    }

    companion object {
        const val MAX_ZOOM = 4f
        const val DOUBLE_TAP_ZOOM = 2.5f
    }
}
