package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import java.io.File
import java.io.IOException
import java.util.Locale

/** Images de la page d'un DVD, dans l'ordre d'affichage : dos de la boîte (FEAT-051), disque (FEAT-053) ; fins de nom admises. */
enum class BoxImage(val title: String, val suffixes: List<String>) {
    BACK("Dos de la boîte", listOf("-back")),
    DISK("Image du disque", listOf("-disk", "-disc")),
}

/**
 * FEAT-051 / FEAT-053 — dos de la boîte et image du disque : images du dossier des ISO, nommées comme la jaquette avant
 * avec `-back` ou `-disk` à la fin (`DBZ_Vol_18-back.jpg`). Recherche dans la liste du dossier déjà lue ; aucune requête de liste.
 */
object BackCover {
    /** Une numérisation lisible dépasse souvent les 5 Mo admis pour une jaquette avant. */
    const val MAX_BYTES = 15L * 1024 * 1024
    private val LOCAL_COVER_EXT = CloudMediaCache.COVER_EXT + "webp"

    /** Nom sans la fin propre à [kind], ou null si ce n'est pas une image de cette sorte. */
    private fun stem(path: String, kind: BoxImage): String? {
        val b = base(path)
        return kind.suffixes.firstOrNull { b.endsWith(it, ignoreCase = true) }?.let { b.dropLast(it.length) }
    }

    /** Dos ou disque : jamais une jaquette avant. */
    fun isBoxImage(path: String): Boolean = BoxImage.entries.any { stem(path, it) != null }

    /**
     * Image [kind] du disque parmi [images], ou null : au nom de l'ISO dans son dossier, puis au [discId], puis au nom de l'ISO ou
     * à l'étiquette [label] dans n'importe quel sous-dossier (majuscules et ponctuation ignorées, comme la jaquette avant).
     */
    fun find(images: List<CloudFile>, isoPath: String, label: String, discId: String?, kind: BoxImage = BoxImage.BACK): CloudFile? {
        val backs = images.filter { it.size > 0 && stem(it.path, kind) != null && ext(it.path) in CloudMediaCache.COVER_EXT }
        if (backs.isEmpty()) return null
        fun stem(f: CloudFile) = stem(f.path, kind).orEmpty()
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

    /** L'image [kind] téléchargée avec le disque (dossier `media/` hors-ligne), ou null. */
    fun findLocal(files: List<File>, isoName: String, label: String, discId: String?, kind: BoxImage = BoxImage.BACK): File? {
        val byName = files.filter { it.isFile }.associateBy { it.name }
        val images = byName.values.map { CloudFile(it.name, it.name, it.length(), null) }
        return find(images, isoName.substringAfterLast('/'), label, discId, kind)?.let { byName[it.path] }
    }

    /** Jaquette avant d'un dossier `media/` hors-ligne : première image qui n'est ni un dos ni un disque (S5). */
    fun frontOf(files: List<File>): File? = files.firstOrNull { ext(it.name) in LOCAL_COVER_EXT && !isBoxImage(it.name) }

    /** S8 — le fichier de l'image (cache disque, sinon téléchargé) ; trop lourd ou en erreur : null et la cause à [onError]. */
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
    private fun norm(s: String) = GtBox.sameDisc(s.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), ""))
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
