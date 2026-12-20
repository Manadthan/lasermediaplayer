package io.github.manadthan.lmpplus.stream

import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * FEAT-014 — index et cache disque LRU borné (défaut 1 Go, Q4) pour les fichiers auxiliaires du cloud (FLAC,
 * sous-titres, jaquettes), utilisables indifféremment avec un ISO local, un ISO cloud ou un disque physique.
 *
 * Clé de cache : `(storeId, key, size, etag)` — un fichier déjà reçu n'est jamais retéléchargé ; s'il change côté
 * cloud (ETag ou taille), l'ancienne copie est remplacée. Un instantané local de la liste (`index-*.tsv`) permet de
 * continuer à servir les fichiers déjà en cache hors-ligne.
 */
class CloudMediaCache(
    private val store: RemoteStore,
    private val dir: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val listed = HashMap<String, List<CloudFile>>()
    private val listedAt = HashMap<String, Long>()

    /**
     * Liste les fichiers auxiliaires (FLAC, sous-titres, jaquettes) sous [subfolder] ; repli hors-ligne sur le cache.
     * La liste en mémoire sert au plus [maxAgeMs] : au-delà, le cloud est relu (fichiers ajoutés depuis, ex. des
     * sous-titres déposés pendant que l'appli tournait). Si la relecture échoue, l'ancienne liste reste servie.
     */
    @Synchronized
    fun listMedia(subfolder: String = "", forceRefresh: Boolean = false, maxAgeMs: Long = LIST_MAX_AGE_MS): List<CloudFile> {
        val norm = subfolder.trim()
        val fresh = listed[norm]?.takeIf { clock() - (listedAt[norm] ?: Long.MIN_VALUE / 2) <= maxAgeMs }
        if (!forceRefresh && fresh != null) return fresh
        return try {
            val remote = store.listFiles(norm, ALL_EXT)
            listed[norm] = remote
            listedAt[norm] = clock()
            runCatching { saveIndex(norm, remote) }
            remote
        } catch (e: IOException) {
            listed[norm]?.let { return it }
            val offline = loadIndex(norm).filter { cached(it) != null }
            if (offline.isNotEmpty()) {
                listed[norm] = offline
                listedAt[norm] = clock()
                offline
            } else {
                throw e
            }
        }
    }

    /** Vide le cache mémoire de la liste (les fichiers déjà sur disque restent utilisables). */
    @Synchronized
    fun invalidateList() { listed.clear(); listedAt.clear() }

    /**
     * Marque à relire les listes lues il y a plus de [ageMs] (appelé à chaque nouvelle lecture) : le cache est
     * partagé par tout le processus, qu'Android garde parfois vivant des jours.
     */
    @Synchronized
    fun expireListsOlderThan(ageMs: Long) {
        val now = clock()
        listedAt.entries.removeAll { now - it.value > ageMs }
    }

    /** Le fichier en cache disque s'il y est déjà (0 requête réseau), sinon null. */
    fun cached(file: CloudFile): File? {
        val target = cacheFile(file)
        if (!target.isFile || target.length() <= 0L) return null
        if (file.size > 0L && target.length() != file.size) return null
        runCatching { target.setLastModified(System.currentTimeMillis()) }
        return target
    }

    /** Rend le fichier local : depuis le cache si déjà présent, sinon téléchargé puis éviction LRU si > [maxBytes]. */
    fun fetch(file: CloudFile, maxBytesLimit: Long = MAX_SINGLE_FILE_BYTES): File {
        cached(file)?.let { return it }
        val filesDir = filesDir().apply { mkdirs() }
        val id = idOf(file)
        val target = cacheFile(file)
        val tmp = File(filesDir, "${target.name}.${Thread.currentThread().id}.tmp")
        try {
            store.downloadTo(file, tmp, maxBytesLimit)
            if (!tmp.isFile || tmp.length() <= 0L) throw IOException("fichier vide")
            // Remplacer toute ancienne version (ancien ETag) de ce même objet
            filesDir.listFiles { f -> f.isFile && f.name.startsWith("$id-") && f.name != target.name && !f.name.endsWith(".tmp") }
                ?.forEach { it.delete() }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) throw IOException("enregistrement en cache impossible")
            runCatching { target.setLastModified(System.currentTimeMillis()) }
            evictLru(keep = target)
            return target
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * FEAT-014 S2/A4 — cherche une jaquette dans le cloud (par `discId` puis par `discLabel` normalisé) et la met
     * en cache disque (par ETag). Renvoie null si introuvable ou si le cloud échoue.
     */
    fun findCover(subfolder: String, discLabel: String, discId: String?): File? {
        val all = try { listMedia(subfolder) } catch (_: Exception) { return null }
        val images = all.filter { it.path.substringAfterLast('.', "").lowercase(Locale.ROOT) in COVER_EXT }
        if (images.isEmpty()) return null
        val match = matchCover(images, discLabel, discId) ?: return null
        return runCatching { fetch(match, S3Client.MAX_COVER_BYTES) }.getOrNull()
    }

    /** Taille totale actuellement occupée par les fichiers en cache (octets). */
    fun currentBytes(): Long =
        filesDir().listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }?.sumOf { it.length() } ?: 0L

    private fun filesDir(): File = File(dir, "files")

    private fun idOf(file: CloudFile): String =
        SigV4.hex(SigV4.sha256("${store.storeId}/${file.key}".toByteArray(Charsets.UTF_8))).take(24)

    private fun verOf(file: CloudFile): String =
        SigV4.hex(SigV4.sha256("${file.size}|${file.etag ?: ""}".toByteArray(Charsets.UTF_8))).take(12)

    private fun cacheFile(file: CloudFile): File {
        val ext = file.path.substringAfterLast('.', "bin").lowercase(Locale.ROOT).takeIf { it.length in 2..5 } ?: "bin"
        return File(filesDir(), "${idOf(file)}-${verOf(file)}.$ext")
    }

    @Synchronized
    private fun evictLru(keep: File) {
        val files = filesDir().listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= maxBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= maxBytes) break
            if (f == keep) continue
            val len = f.length()
            if (f.delete()) total -= len
        }
    }

    private fun indexFile(subfolder: String): File {
        val hash = SigV4.hex(SigV4.sha256("${store.storeId}|$subfolder".toByteArray(Charsets.UTF_8))).take(24)
        return File(dir, "index-$hash.tsv")
    }

    private fun saveIndex(subfolder: String, files: List<CloudFile>) {
        dir.mkdirs()
        val f = indexFile(subfolder)
        val tmp = File(dir, f.name + ".tmp")
        val content = buildString {
            for (c in files) {
                if ('\t' in c.key || '\n' in c.key || '\t' in c.path || '\n' in c.path) continue
                append(c.key).append('\t').append(c.path).append('\t').append(c.size).append('\t').append(c.etag ?: "").append('\n')
            }
        }
        tmp.writeText(content, Charsets.UTF_8)
        if (f.exists()) f.delete()
        if (!tmp.renameTo(f)) tmp.delete()
    }

    private fun loadIndex(subfolder: String): List<CloudFile> {
        val f = indexFile(subfolder)
        if (!f.isFile) return emptyList()
        return runCatching {
            f.readLines(Charsets.UTF_8).mapNotNull { line ->
                val p = line.split('\t')
                if (p.size < 4) return@mapNotNull null
                val size = p[2].toLongOrNull() ?: return@mapNotNull null
                CloudFile(p[0], p[1], size, p[3].takeIf { it.isNotEmpty() })
            }
        }.getOrDefault(emptyList())
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 1024L * 1024 * 1024      // Q4 : 1 Go
        const val MAX_SINGLE_FILE_BYTES = 512L * 1024 * 1024
        /** Durée de vie de la liste en mémoire pendant une lecture (une découverte par épisode). */
        const val LIST_MAX_AGE_MS = 10L * 60 * 1000
        /** À l'ouverture d'une lecture, une liste plus vieille que ça est relue. */
        const val SESSION_LIST_MAX_AGE_MS = 60L * 1000
        val FLAC_EXT = setOf("flac")
        val SUBTITLE_EXT = setOf("srt", "ass", "ssa", "vtt")
        val COVER_EXT = setOf("jpg", "jpeg", "png")
        val CATALOG_EXT = setOf("json")
        val ALL_EXT = FLAC_EXT + SUBTITLE_EXT + COVER_EXT + CATALOG_EXT

        private fun norm(s: String): String =
            s.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "")

        /** Associe une image au disque par `discId` (prioritaire) puis par `discLabel` normalisé (public : FEAT-030d, Light). */
        fun matchCover(images: List<CloudFile>, discLabel: String, discId: String?): CloudFile? {
            val idNorm = discId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            if (idNorm != null) {
                images.firstOrNull { baseName(it.path).lowercase(Locale.ROOT) == idNorm }?.let { return it }
            }
            val labelNorm = norm(discLabel)
            if (labelNorm.isEmpty()) return null
            return images.firstOrNull { norm(baseName(it.path)) == labelNorm }
        }

        private fun baseName(path: String): String =
            path.substringAfterLast('/').substringBeforeLast('.')
    }
}
