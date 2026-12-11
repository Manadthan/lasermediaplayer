package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.CloudFile
import java.io.File

/**
 * FEAT-016 — gestion pure JVM (testable sans Android, API 23) des téléchargements hors-ligne partiels, de leur
 * reprise, de leur purge sélective et de la résolution des pistes audio issues des catalogues génériques (FEAT-011).
 */
object OfflineStore {
    const val META_FILE = "meta.tsv"
    const val PARTIAL_FILE = "partial.tsv"

    data class PartialDownload(
        val id: String,
        val isoKey: String,
        val title: String,
        val partFile: File,
        val bytesDone: Long,
        val bytesTotal: Long,
    ) {
        val percent: Int
            get() = if (bytesTotal > 0L) ((bytesDone * 100L) / bytesTotal).toInt().coerceIn(0, 99) else 0
    }

    /** Enregistre atomiquement l'état d'un téléchargement d'ISO en cours pour permettre la reprise et l'affichage. */
    fun writePartial(dir: File, isoKey: String, title: String, partFileName: String, bytesTotal: Long) {
        dir.mkdirs()
        val tmp = File(dir, "$PARTIAL_FILE.tmp")
        val target = File(dir, PARTIAL_FILE)
        val lines = listOf(
            "isoKey\t${isoKey.replace('\t', ' ')}",
            "title\t${title.replace('\t', ' ')}",
            "partFile\t${partFileName.replace('\t', ' ')}",
            "bytesTotal\t$bytesTotal",
        )
        tmp.writeText(lines.joinToString("\n"), Charsets.UTF_8)
        if (target.exists()) target.delete()
        tmp.renameTo(target)
    }

    /** Supprime le marqueur partiel une fois le téléchargement finalisé (`meta.tsv` écrit). */
    fun clearPartialMeta(dir: File) {
        File(dir, PARTIAL_FILE).delete()
        File(dir, "$PARTIAL_FILE.tmp").delete()
    }

    /**
     * Lit un téléchargement partiel dans [dir] ; renvoie null si le disque est déjà complet (`meta.tsv` présent)
     * ou si aucun fichier `.iso.part` valide n'est présent.
     */
    fun readPartial(dir: File): PartialDownload? {
        if (!dir.isDirectory || File(dir, META_FILE).isFile) return null
        val partialMeta = File(dir, PARTIAL_FILE)
        if (partialMeta.isFile) {
            val map = runCatching {
                partialMeta.readLines(Charsets.UTF_8).mapNotNull { line ->
                    val i = line.indexOf('\t')
                    if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
                }.toMap()
            }.getOrNull()
            if (map != null) {
                val isoKey = map["isoKey"]?.takeIf { it.isNotBlank() }
                val title = map["title"]?.takeIf { it.isNotBlank() }
                val partName = map["partFile"]?.takeIf { it.isNotBlank() }
                val total = map["bytesTotal"]?.toLongOrNull() ?: 0L
                if (isoKey != null && title != null && partName != null) {
                    val partFile = File(dir, partName)
                    if (partFile.isFile) {
                        return PartialDownload(
                            id = dir.name,
                            isoKey = isoKey,
                            title = title,
                            partFile = partFile,
                            bytesDone = partFile.length(),
                            bytesTotal = total,
                        )
                    }
                }
            }
        }
        // Repli : fichier .iso.part orphelin (avant FEAT-016 ou écriture interrompue)
        val orphan = dir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".iso.part", ignoreCase = true) }
            ?: return null
        return PartialDownload(
            id = dir.name,
            isoKey = dir.name,
            title = orphan.name.removeSuffix(".iso.part"),
            partFile = orphan,
            bytesDone = orphan.length(),
            bytesTotal = 0L,
        )
    }

    /** Liste tous les téléchargements partiels présents dans [roots] (stockage interne + microSD). */
    fun listPartials(roots: List<File>): List<PartialDownload> {
        val out = mutableListOf<PartialDownload>()
        val seen = mutableSetOf<String>()
        for (root in roots) {
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: continue
            for (dir in dirs) {
                val p = readPartial(dir) ?: continue
                if (seen.add(p.isoKey)) out += p
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }

    /** Espace total occupé par les téléchargements partiels (en octets). */
    fun partialBytes(roots: List<File>): Long {
        var sum = 0L
        for (root in roots) {
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: continue
            for (dir in dirs) {
                if (File(dir, META_FILE).isFile) continue
                if (readPartial(dir) != null) {
                    dir.walkTopDown().forEach { if (it.isFile) sum += it.length() }
                }
            }
        }
        return sum
    }

    /**
     * Supprime uniquement les dossiers de téléchargements partiels (sans `meta.tsv`), sans jamais toucher aux
     * volumes complets. Renvoie le nombre de dossiers partiels purgés.
     */
    fun purgePartials(roots: List<File>, skipIds: Set<String> = emptySet()): Int {
        var count = 0
        for (root in roots) {
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: continue
            for (dir in dirs) {
                if (dir.name in skipIds) continue
                if (File(dir, META_FILE).isFile) continue
                if (readPartial(dir) != null) {
                    if (dir.deleteRecursively()) count++
                }
            }
        }
        return count
    }

    /** Supprime un téléchargement partiel précis par [id] (refuse de supprimer un volume complet). */
    fun deletePartial(roots: List<File>, id: String): Boolean {
        var deleted = false
        for (root in roots) {
            val dir = File(root, id)
            if (dir.isDirectory && !File(dir, META_FILE).isFile) {
                if (dir.deleteRecursively()) deleted = true
            }
        }
        return deleted
    }

    /**
     * FEAT-011 + FEAT-016 — résout les fichiers cloud correspondant aux `audio_file` déclarés dans un catalogue
     * générique (correspondance exacte sur le chemin relatif, sinon sur le nom de fichier, insensible à la casse).
     */
    fun catalogAudioTargets(audioFiles: Collection<String>, cloudFiles: List<CloudFile>): List<CloudFile> {
        if (audioFiles.isEmpty() || cloudFiles.isEmpty()) return emptyList()
        val matched = mutableListOf<CloudFile>()
        val seenKeys = mutableSetOf<String>()
        for (wanted in audioFiles) {
            val trimmed = wanted.trim().trimStart('/')
            if (trimmed.isEmpty()) continue
            val base = trimmed.substringAfterLast('/')
            val found = cloudFiles.firstOrNull { it.path.equals(trimmed, ignoreCase = true) }
                ?: cloudFiles.firstOrNull { it.path.substringAfterLast('/').equals(base, ignoreCase = true) }
            if (found != null && seenKeys.add(found.key)) {
                matched += found
            }
        }
        return matched
    }
}
