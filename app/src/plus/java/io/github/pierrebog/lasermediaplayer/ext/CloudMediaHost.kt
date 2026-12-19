package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import io.github.manadthan.lmpplus.catalog.CatalogRepository
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.session.CloudMediaBridge
import io.github.manadthan.lmpplus.storage.SessionLog
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.RemoteStore
import io.github.manadthan.lmpplus.subtitles.ExternalSubtitle
import io.github.manadthan.lmpplus.subtitles.SubtitleNames
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * FEAT-014 — source cloud des médias auxiliaires (FLAC, sous-titres, jaquettes) : préférences,
 * cache disque borné (1 Go LRU) et passerelle [CloudMediaBridge] pour [io.github.manadthan.lmpplus.session.PlusPlaybackController].
 */
internal object CloudMediaHost {
    /** FLAC en cours de téléchargement ([CloudMediaBridge.fetchFlac]) : le préchargement au lancement les attend. */
    val flacDownloads = java.util.concurrent.atomic.AtomicInteger()

    private const val PREFS = "cloud_media"
    private const val KEY_SOURCE = "source"
    private const val KEY_FOLDER = "folder"
    private const val KEY_ISO_CACHE_MB = "iso_cache_max_mb"
    private const val KEY_MEDIA_CACHE_MB = "media_cache_max_mb"
    /** Attente maximale des catalogues cloud à l'ouverture d'un disque (thread principal, sous le seuil ANR). */
    private const val CATALOG_WAIT_MS = 3000L

    val ISO_CACHE_CHOICES_MB = listOf(1024L, 2048L, 4096L)
    val MEDIA_CACHE_CHOICES_MB = listOf(512L, 1024L, 2048L, 4096L)

    enum class Source(val key: String, val label: String) {
        NONE("none", "Aucun (local seul)"),
        S3("s3", "S3 / Backblaze B2"),
        DRIVE("drive", "Google Drive");

        companion object {
            fun fromKey(key: String?): Source = entries.firstOrNull { it.key == key } ?: NONE
        }
    }

    private var cached: Triple<String, Long, CloudMediaCache>? = null

    fun source(context: Context): Source =
        Source.fromKey(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SOURCE, null))

    fun setSource(context: Context, source: Source) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SOURCE, source.key).apply()
    }

    fun folder(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_FOLDER, "")?.trim().orEmpty()

    fun setFolder(context: Context, folder: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_FOLDER, folder.trim().trim('/')).apply()
    }

    fun isoCacheMaxMb(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_ISO_CACHE_MB, 2048L).coerceIn(512L, 8192L)

    fun setIsoCacheMaxMb(context: Context, mb: Long) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_ISO_CACHE_MB, mb).apply()
    }

    fun mediaCacheMaxMb(context: Context): Long =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_MEDIA_CACHE_MB, 1024L).coerceIn(256L, 8192L)

    @Synchronized
    fun setMediaCacheMaxMb(context: Context, mb: Long) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putLong(KEY_MEDIA_CACHE_MB, mb).apply()
        cached = null
    }

    private fun isoBlocksDir(context: Context): File = File(context.applicationContext.filesDir, "cloud/blocks")
    private fun isoIndexDir(context: Context): File = File(context.applicationContext.filesDir, "cloud/index")
    private fun mediaDir(context: Context): File = File(context.applicationContext.filesDir, "cloud/media")

    private fun dirBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var sum = 0L
        dir.walkTopDown().forEach { if (it.isFile) sum += it.length() }
        return sum
    }

    fun isoCacheBytes(context: Context): Long = dirBytes(isoBlocksDir(context)) + dirBytes(isoIndexDir(context))
    fun mediaCacheBytes(context: Context): Long = dirBytes(mediaDir(context))

    fun mediaCacheFlacCount(context: Context): Int {
        val dir = mediaDir(context)
        if (!dir.exists()) return 0
        return dir.walkTopDown().count { it.isFile && it.name.endsWith(".flac", ignoreCase = true) }
    }

    fun clearIsoCache(context: Context) {
        isoBlocksDir(context).deleteRecursively()
        isoIndexDir(context).deleteRecursively()
    }

    @Synchronized
    fun clearMediaCache(context: Context) {
        mediaDir(context).deleteRecursively()
        cached = null
    }

    fun formatBytes(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return when {
            mb >= 1024.0 -> "%.1f Go".format(mb / 1024.0)
            mb >= 1.0 -> "${mb.toInt()} Mo"
            bytes > 0L -> "< 1 Mo"
            else -> "0 Mo"
        }
    }

    fun formatMaxMb(mb: Long): String = if (mb >= 1024L && mb % 1024L == 0L) "${mb / 1024L} Go" else "$mb Mo"

    private fun storeFor(context: Context, src: Source): RemoteStore? {
        if (src == Source.NONE) return null
        // Initialise CloudLibraryHost.app et GoogleAccount si la bibliothèque cloud n'a pas encore été ouverte.
        CloudLibraryHost.get(context.applicationContext)
        return when (src) {
            Source.NONE -> null
            Source.S3 -> CloudLibraryHost.source()?.let { CloudLibraryHost.clientFor(it) }
            Source.DRIVE -> CloudLibraryHost.drive()?.let { CloudLibraryHost.driveFor(it) }
        }
    }

    @Synchronized
    private fun cacheFor(context: Context, store: RemoteStore): CloudMediaCache {
        val maxBytes = mediaCacheMaxMb(context) * 1024L * 1024L
        cached?.takeIf { it.first == store.storeId && it.second == maxBytes }?.let { return it.third }
        val dir = mediaDir(context)
        return CloudMediaCache(store, dir, maxBytes).also {
            cached = Triple(store.storeId, maxBytes, it)
        }
    }

    fun activeStore(context: Context): RemoteStore? = storeFor(context, source(context))

    /** Jaquette dans le cloud ou hors-ligne (FEAT-014, A4), appelée hors du fil principal ; null si absente. */
    fun findCover(context: Context, discLabel: String, discId: String?): File? {
        OfflineLibrary.findCover(context, discLabel, discId)?.let { return it }
        val src = source(context)
        val store = storeFor(context, src) ?: return null
        val cache = cacheFor(context, store)
        return cache.findCover(folder(context), discLabel, discId)
    }

    /** Passerelle cloud + hors-ligne pour une session de lecture DBZ. */
    fun bridge(context: Context): CloudMediaBridge {
        val app = context.applicationContext
        val src = source(app)
        val subfolder = folder(app)
        val store = storeFor(app, src)
        if (src == Source.NONE || store == null) {
            return if (OfflineLibrary.hasAny(app)) OfflineOnlyBridge(app) else DisabledBridge
        }
        val cache = cacheFor(app, store)
        // Nouvelle lecture : relire le cloud si la liste a plus d'une minute (fichiers ajoutés depuis le lancement).
        cache.expireListsOlderThan(CloudMediaCache.SESSION_LIST_MAX_AGE_MS)
        val displayLabel = if (subfolder.isNotBlank()) "${src.label} · $subfolder" else src.label
        return ActiveBridge(app, cache, subfolder, displayLabel)
    }

    private object DisabledBridge : CloudMediaBridge {
        override val label: String? = null
        override fun discoverFlacs(episode: Int) = emptyList<ExternalAudioTrack>()
        override fun cachedFlac(audioFile: String): File? = null
        override fun fetchFlac(audioFile: String): File = throw IOException("Source cloud désactivée")
        override fun discoverSubtitles(episode: Int) = emptyList<ExternalSubtitle>()
        override fun fetchSubtitle(subtitle: ExternalSubtitle): File? = null
        override fun preloadEpisodes(episodes: List<Int>, onProgress: (Int, Int) -> Unit) = 0
    }

    /** Passerelle 100 % hors-ligne quand des volumes sont téléchargés sans source cloud active. */
    private class OfflineOnlyBridge(private val app: Context) : CloudMediaBridge {
        override val label: String = "Hors-ligne"
        override fun discoverFlacs(episode: Int) = OfflineLibrary.discoverFlacs(app, episode)
        override fun cachedFlac(audioFile: String): File? = OfflineLibrary.findFlac(app, audioFile)
        override fun fetchFlac(audioFile: String): File =
            OfflineLibrary.findFlac(app, audioFile) ?: throw IOException("FLAC hors-ligne introuvable : $audioFile")
        override fun discoverSubtitles(episode: Int) = OfflineLibrary.discoverSubtitles(app, episode)
        override fun fetchSubtitle(subtitle: ExternalSubtitle): File? = OfflineLibrary.findSubtitle(app, subtitle)
        override fun preloadEpisodes(episodes: List<Int>, onProgress: (Int, Int) -> Unit) = 0
        override fun loadCatalogs() = OfflineLibrary.loadCatalogs(app)
    }

    private class ActiveBridge(
        private val app: Context,
        private val cache: CloudMediaCache,
        private val subfolder: String,
        override val label: String,
    ) : CloudMediaBridge {
        private val flacFiles = ConcurrentHashMap<String, CloudFile>()
        private val subFiles = ConcurrentHashMap<String, CloudFile>()

        override fun discoverFlacs(episode: Int): List<ExternalAudioTrack> {
            val offline = OfflineLibrary.discoverFlacs(app, episode)
            val all = runCatching { cache.listMedia(subfolder) }.getOrDefault(emptyList())
            val tracks = offline.toMutableList()
            for (f in all) {
                val name = f.path.substringAfterLast('/')
                if (!name.endsWith(".flac", ignoreCase = true)) continue
                if (!CatalogRepository.matchesEpisode(name, episode)) continue
                val trackId = CatalogRepository.classifyTrack(f.path) ?: continue
                flacFiles[f.path] = f
                when (trackId) {
                    "jp_broadcast_tv" -> if (tracks.none { it.id == "jp_broadcast_tv" }) {
                        tracks += ExternalAudioTrack(
                            id = "jp_broadcast_tv",
                            label = "Japonais Broadcast TV (FLAC · cloud)",
                            lang = "ja",
                            audioFile = f.path,
                            offsetMs = CatalogRepository.DEFAULT_JP_TV_OFFSET_MS,
                        )
                    }
                    "fr_vf" -> if (tracks.none { it.id == "fr_vf" }) {
                        tracks += ExternalAudioTrack(
                            id = "fr_vf",
                            label = "Français (VF FLAC · cloud)",
                            lang = "fr",
                            audioFile = f.path,
                            offsetMs = CatalogRepository.DEFAULT_FR_VF_OFFSET_MS,
                        )
                    }
                }
            }
            return tracks.sortedBy { if (it.id == "fr_vf") 0 else 1 }
        }

        override fun cachedFlac(audioFile: String): File? =
            OfflineLibrary.findFlac(app, audioFile) ?: flacFiles[audioFile]?.let { cache.cached(it) }

        override fun fetchFlac(audioFile: String): File {
            OfflineLibrary.findFlac(app, audioFile)?.let { return it }
            val cf = flacFiles[audioFile] ?: run {
                val listed = cache.listMedia(subfolder)
                listed.firstOrNull { it.path.equals(audioFile, ignoreCase = true) }
                    ?: listed.firstOrNull { it.path.substringAfterLast('/').equals(audioFile.substringAfterLast('/'), ignoreCase = true) }
                    ?: throw IOException("Fichier FLAC introuvable dans le cloud : $audioFile")
            }
            flacFiles[audioFile] = cf
            cache.cached(cf)?.let { return it }
            flacDownloads.incrementAndGet()
            try { return cache.fetch(cf) } finally { flacDownloads.decrementAndGet() }
        }

        override fun discoverSubtitles(episode: Int): List<ExternalSubtitle> {
            val offline = OfflineLibrary.discoverSubtitles(app, episode)
            val all = runCatching { cache.listMedia(subfolder) }.getOrDefault(emptyList())
            val found = offline.toMutableList()
            for (f in all) {
                val name = f.path.substringAfterLast('/')
                if (SubtitleNames.isSubtitle(name) && SubtitleNames.matchesEpisode(name, episode)) {
                    val sub = SubtitleNames.subtitleOf(f.path)
                    subFiles[sub.id] = f
                    if (found.none { it.id == sub.id }) found += sub
                }
            }
            return found.sortedWith(compareBy({ if (it.lang == "fr") 0 else 1 }, { it.id }))
        }

        override fun fetchSubtitle(subtitle: ExternalSubtitle): File? {
            OfflineLibrary.findSubtitle(app, subtitle)?.let { return it }
            val cf = subFiles[subtitle.id] ?: return null
            return cache.fetch(cf)
        }

        override fun preloadEpisodes(episodes: List<Int>, onProgress: (Int, Int) -> Unit): Int {
            val all = cache.listMedia(subfolder)
            val targets = mutableListOf<CloudFile>()
            for (ep in episodes) {
                for (f in all) {
                    val name = f.path.substringAfterLast('/')
                    if (!name.endsWith(".flac", ignoreCase = true)) continue
                    if (!CatalogRepository.matchesEpisode(name, ep)) continue
                    if (CatalogRepository.classifyTrack(f.path) == null) continue
                    flacFiles[f.path] = f
                    if (targets.none { it.key == f.key }) targets += f
                }
            }
            if (targets.isEmpty()) return 0
            var done = 0
            onProgress(0, targets.size)
            for (cf in targets) {
                cache.fetch(cf)
                done++
                onProgress(done, targets.size)
            }
            return done
        }

        /**
         * Appelé à l'ouverture du lecteur, donc sur le thread principal : Android y interdit le réseau
         * (NetworkOnMainThreadException, avalée jusqu'ici → catalogues cloud jamais chargés pour un disque).
         * Liste + téléchargement sur un thread dédié, attente bornée ; au-delà, catalogues hors-ligne seuls,
         * et le thread finit de remplir le cache (liste en mémoire, fichiers sur disque) pour l'ouverture suivante.
         */
        override fun loadCatalogs(): List<io.github.manadthan.lmpplus.catalog.CatalogMerger.CatalogSource> {
            val task = java.util.concurrent.FutureTask { loadCatalogsBlocking() }
            Thread(task, "plus-cloud-catalogs").apply { isDaemon = true }.start()
            return try {
                task.get(CATALOG_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS).also { list ->
                    SessionLog.i(app, "catalogues cloud : ${list.count { it.name.startsWith("cloud:") }} lu(s)")
                }
            } catch (e: java.util.concurrent.TimeoutException) {
                SessionLog.i(app, "catalogues cloud : délai de ${CATALOG_WAIT_MS} ms dépassé, prêts à la prochaine ouverture")
                OfflineLibrary.loadCatalogs(app)
            } catch (e: Exception) {
                SessionLog.e(app, "catalogues cloud", e)
                OfflineLibrary.loadCatalogs(app)
            }
        }

        private fun loadCatalogsBlocking(): List<io.github.manadthan.lmpplus.catalog.CatalogMerger.CatalogSource> {
            val out = OfflineLibrary.loadCatalogs(app).toMutableList()
            val all = runCatching { cache.listMedia(subfolder) }.getOrDefault(emptyList())
            val catalogFiles = all
                .filter { io.github.manadthan.lmpplus.catalog.CatalogMerger.isCatalogFileName(it.path.substringAfterLast('/')) }
                .sortedBy { it.path.lowercase() }
            for (cf in catalogFiles) {
                val name = cf.path.substringAfterLast('/')
                runCatching {
                    val local = cache.fetch(cf, 4L * 1024 * 1024)
                    out += io.github.manadthan.lmpplus.catalog.CatalogMerger.CatalogSource(
                        name = "cloud:${cf.path}",
                        rawJson = local.readText(Charsets.UTF_8),
                        defaultLayout = io.github.manadthan.lmpplus.catalog.CatalogMerger.defaultLayoutForFileName(name),
                    )
                }.onFailure { SessionLog.e(app, "catalogue cloud ${cf.path}", it) }
            }
            return out
        }
    }
}
