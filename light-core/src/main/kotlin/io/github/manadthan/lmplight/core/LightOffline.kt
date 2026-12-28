package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.library.OfflineStore
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * FEAT-034 — [RangeFetcher] sur un fichier local (ISO ou FLAC épinglé hors-ligne). Thread-safe via [FileChannel.read]
 * positionné : zéro serveur HTTP, zéro requête réseau, même pipeline que le streaming Drive.
 */
class FileRangeFetcher(private val file: File) : RangeFetcher, AutoCloseable {
    private val raf = RandomAccessFile(file, "r")
    private val ch: FileChannel = raf.channel

    override fun fetch(position: Long, length: Long, sink: (ByteArray, Int, Int) -> Unit) {
        if (length <= 0L) return
        val avail = (file.length() - position).coerceAtLeast(0L)
        var rem = minOf(length, avail)
        if (rem <= 0L) return
        val bufArr = ByteArray(minOf(rem, 65536L).toInt())
        var pos = position
        while (rem > 0L) {
            val want = minOf(rem, bufArr.size.toLong()).toInt()
            val bb = ByteBuffer.wrap(bufArr, 0, want)
            var read = 0
            while (read < want) {
                val n = ch.read(bb, pos + read)
                if (n <= 0) break
                read += n
            }
            if (read <= 0) break
            sink(bufArr, 0, read)
            pos += read
            rem -= read
        }
    }

    override fun close() = raf.close()
}

/** FEAT-034 S6 — espace disque insuffisant pour épingler le volume. */
class InsufficientSpaceException(val neededBytes: Long, val freeBytes: Long) :
    IOException("Espace libre insuffisant (${freeBytes shr 20} Mo libres, ${neededBytes shr 20} Mo requis)")

/** FEAT-034 — téléchargement annulé par l'utilisateur (le fichier `.iso.part` est gardé pour la reprise). */
class DownloadCancelledException : IOException("Téléchargement annulé")

/** FEAT-034 — un volume épinglé complet (ISO + dossier `media/` protégé du cache LRU). */
data class PinnedVolume(
    val id: String,
    val isoKey: String,
    val title: String,
    val isoFile: File,
    val mediaDir: File,
    val bytesTotal: Long,
)

/**
 * FEAT-034 — gestionnaire pur JVM du mode hors-ligne de LMP Light (réutilise [OfflineStore] de `plus-stream` pour
 * `meta.tsv`, `partial.tsv`, reprise à l'octet par `Range` et purge sélective des partiels).
 */
class LightOfflineStore(
    private val roots: () -> List<File>,
    private val targetRoot: () -> File,
) {
    fun listPinned(): List<PinnedVolume> {
        val out = ArrayList<PinnedVolume>()
        val seen = HashSet<String>()
        for (root in roots()) {
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: continue
            for (dir in dirs) {
                val p = readPinned(dir) ?: continue
                if (seen.add(p.isoKey)) out += p
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }

    fun findPinned(isoKey: String): PinnedVolume? = listPinned().firstOrNull { it.isoKey == isoKey }

    fun listPartials(): List<OfflineStore.PartialDownload> = OfflineStore.listPartials(roots())

    fun findPartial(isoKey: String): OfflineStore.PartialDownload? = listPartials().firstOrNull { it.isoKey == isoKey }

    fun pinnedBytes(): Long = listPinned().sumOf { p ->
        p.isoFile.parentFile?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    fun partialBytes(): Long = OfflineStore.partialBytes(roots())

    fun purgePartials(skipIds: Set<String> = emptySet()): Int = OfflineStore.purgePartials(roots(), skipIds)

    fun deletePartial(id: String): Boolean = OfflineStore.deletePartial(roots(), id)

    fun deletePinned(isoKey: String): Boolean {
        val p = findPinned(isoKey) ?: return false
        return p.isoFile.parentFile?.deleteRecursively() ?: false
    }

    /**
     * Télécharge (ou reprend à l'octet depuis `*.iso.part`) un volume complet + ses fichiers auxiliaires (FLAC, SRT,
     * jaquette, catalogue) dans `dir/media/`. Met automatiquement en pause tant que [paused] renvoie vrai (S3 : zéro
     * impact pendant la lecture d'un épisode).
     */
    fun download(
        isoKey: String,
        title: String,
        isoName: String,
        totalBytes: Long,
        fetcher: RangeFetcher,
        auxFiles: List<Pair<String, Pair<Long, RangeFetcher>>> = emptyList(),
        freeBytes: () -> Long = { targetRoot().apply { mkdirs() }.usableSpace },
        paused: () -> Boolean = { false },
        cancelled: () -> Boolean = { false },
        chunkBytes: Int = DEFAULT_CHUNK,
        version: String? = null,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): PinnedVolume {
        val id = dirId(isoKey)
        val existingPartial = findPartial(isoKey)
        val existingPartialDir = existingPartial?.partFile?.parentFile
        val dir = existingPartialDir ?: File(targetRoot(), id)
        dir.mkdirs()
        val safeName = isoName.substringAfterLast('/').ifBlank { "$id.iso" }
        val partName = "$safeName.part"
        val partFile = File(dir, partName)
        val versionFile = File(dir, PARTIAL_VERSION_FILE)
        val finalIso = File(dir, safeName)
        val versionMatches = version == null || (versionFile.isFile && runCatching { versionFile.readText(Charsets.UTF_8).trim() }.getOrNull() == version)
        val sizeMatches = existingPartial == null || existingPartial.bytesTotal == totalBytes
        val already = if (partFile.isFile && partFile.length() <= totalBytes && sizeMatches && versionMatches) {
            partFile.length()
        } else {
            if (partFile.exists()) partFile.delete()
            0L
        }
        val auxTotal = auxFiles.sumOf { it.second.first }
        val needed = (totalBytes - already).coerceAtLeast(0L) + auxTotal + SPACE_MARGIN_BYTES
        val avail = freeBytes()
        if (avail < needed) throw InsufficientSpaceException(needed, avail)

        OfflineStore.writePartial(dir, isoKey, title, partName, totalBytes)
        if (version != null) versionFile.writeText(version, Charsets.UTF_8) else if (versionFile.exists()) versionFile.delete()
        var done = already
        onProgress(done, totalBytes)
        RandomAccessFile(partFile, "rw").use { raf ->
            raf.seek(done)
            while (done < totalBytes) {
                while (paused() && !cancelled()) Thread.sleep(150)
                if (cancelled()) throw DownloadCancelledException()
                val want = minOf(chunkBytes.toLong(), totalBytes - done)
                var got = 0L
                fetcher.fetch(done, want) { b, off, len ->
                    raf.write(b, off, len)
                    got += len
                }
                if (got <= 0L) throw IOException("fin de flux prématurée à $done / $totalBytes")
                done += got
                onProgress(done, totalBytes)
            }
        }
        // Fichiers auxiliaires protégés (FLAC, SRT, jaquette, catalogue) dans dir/media/
        val mediaDir = File(dir, "media").apply { mkdirs() }
        for ((name, pair) in auxFiles) {
            val (size, auxFetcher) = pair
            val out = File(mediaDir, name.substringAfterLast('/'))
            if (out.isFile && out.length() == size) continue
            val tmp = File(mediaDir, "${out.name}.part")
            var off = 0L
            try {
                tmp.outputStream().use { os ->
                    while (off < size) {
                        while (paused() && !cancelled()) Thread.sleep(150)
                        if (cancelled()) throw DownloadCancelledException()
                        val want = minOf(chunkBytes.toLong(), size - off)
                        var got = 0L
                        auxFetcher.fetch(off, want) { b, o, len ->
                            os.write(b, o, len)
                            got += len
                        }
                        if (got <= 0L) throw IOException("fichier auxiliaire tronqué : ${out.name} ($off / $size)")
                        off += got
                    }
                }
                if (off != size) throw IOException("fichier auxiliaire incomplet : ${out.name} ($off / $size)")
                if (out.exists()) out.delete()
                if (!tmp.renameTo(out)) throw IOException("impossible de finaliser ${out.name}")
            } catch (e: Throwable) {
                tmp.delete()
                throw e
            }
        }
        // Finalisation atomique : renomme .part → .iso, écrit meta.tsv, supprime partial.tsv
        if (finalIso.exists()) finalIso.delete()
        if (!partFile.renameTo(finalIso)) throw IOException("impossible de finaliser ${finalIso.name}")
        writeMeta(dir, isoKey, title, safeName, totalBytes)
        OfflineStore.clearPartialMeta(dir)
        if (versionFile.exists()) versionFile.delete()
        return PinnedVolume(id, isoKey, title, finalIso, mediaDir, totalBytes)
    }

    private fun readPinned(dir: File): PinnedVolume? {
        val meta = File(dir, OfflineStore.META_FILE)
        if (!meta.isFile) return null
        val map = runCatching {
            meta.readLines(Charsets.UTF_8).mapNotNull { line ->
                val i = line.indexOf('\t')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }.toMap()
        }.getOrNull() ?: return null
        val isoKey = map["isoKey"]?.takeIf { it.isNotBlank() } ?: return null
        val title = map["title"]?.takeIf { it.isNotBlank() } ?: return null
        val isoName = map["isoFile"]?.takeIf { it.isNotBlank() } ?: return null
        val total = map["bytesTotal"]?.toLongOrNull() ?: 0L
        val isoFile = File(dir, isoName)
        // S6 : dossier corrompu ou ISO tronqué ignoré proprement
        if (!isoFile.isFile || (total > 0L && isoFile.length() < total)) return null
        return PinnedVolume(dir.name, isoKey, title, isoFile, File(dir, "media"), isoFile.length())
    }

    private fun writeMeta(dir: File, isoKey: String, title: String, isoName: String, bytesTotal: Long) {
        val tmp = File(dir, "${OfflineStore.META_FILE}.tmp")
        val target = File(dir, OfflineStore.META_FILE)
        val lines = listOf(
            "isoKey\t${isoKey.replace('\t', ' ')}",
            "title\t${title.replace('\t', ' ')}",
            "isoFile\t${isoName.replace('\t', ' ')}",
            "bytesTotal\t$bytesTotal",
        )
        tmp.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) throw IOException("impossible d'écrire ${OfflineStore.META_FILE}")
    }

    companion object {
        const val DEFAULT_CHUNK = 1024 * 1024
        const val SPACE_MARGIN_BYTES = 200L * 1024 * 1024
        const val PARTIAL_VERSION_FILE = "partial.version"

        fun dirId(isoKey: String): String =
            isoKey.replace(Regex("[^A-Za-z0-9._-]"), "_").take(48).ifEmpty { "vol" } + "_" + isoKey.hashCode().toUInt().toString(16)
    }
}
