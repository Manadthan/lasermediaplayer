package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import io.github.manadthan.lmpplus.catalog.CatalogRepository
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.session.CloudMediaBridge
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
    private const val PREFS = "cloud_media"
    private const val KEY_SOURCE = "source"
    private const val KEY_FOLDER = "folder"

    enum class Source(val key: String, val label: String) {
        NONE("none", "Aucun (local seul)"),
        S3("s3", "S3 / Backblaze B2"),
        DRIVE("drive", "Google Drive");

        companion object {
            fun fromKey(key: String?): Source = entries.firstOrNull { it.key == key } ?: NONE
        }
    }

    private var cached: Pair<String, CloudMediaCache>? = null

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
        cached?.takeIf { it.first == store.storeId }?.let { return it.second }
        val dir = File(context.applicationContext.filesDir, "cloud/media")
        return CloudMediaCache(store, dir, CloudMediaCache.DEFAULT_MAX_BYTES).also {
            cached = store.storeId to it
        }
    }

    /** Jaquette dans le cloud (FEAT-014, A4), appelée hors du fil principal ; null si désactivé ou absente. */
    fun findCover(context: Context, discLabel: String, discId: String?): File? {
        val src = source(context)
        val store = storeFor(context, src) ?: return null
        val cache = cacheFor(context, store)
        return cache.findCover(folder(context), discLabel, discId)
    }

    /** Passerelle cloud pour une session de lecture DBZ (ou inactive si aucune source configurée). */
    fun bridge(context: Context): CloudMediaBridge {
        val app = context.applicationContext
        val src = source(app)
        val subfolder = folder(app)
        val store = storeFor(app, src)
        if (src == Source.NONE || store == null) return DisabledBridge
        val cache = cacheFor(app, store)
        val displayLabel = if (subfolder.isNotBlank()) "${src.label} · $subfolder" else src.label
        return ActiveBridge(cache, subfolder, displayLabel)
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

    private class ActiveBridge(
        private val cache: CloudMediaCache,
        private val subfolder: String,
        override val label: String,
    ) : CloudMediaBridge {
        private val flacFiles = ConcurrentHashMap<String, CloudFile>()
        private val subFiles = ConcurrentHashMap<String, CloudFile>()

        override fun discoverFlacs(episode: Int): List<ExternalAudioTrack> {
            val all = cache.listMedia(subfolder)
            val tracks = mutableListOf<ExternalAudioTrack>()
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
            flacFiles[audioFile]?.let { cache.cached(it) }

        override fun fetchFlac(audioFile: String): File {
            val cf = flacFiles[audioFile] ?: run {
                val listed = cache.listMedia(subfolder)
                listed.firstOrNull { it.path.equals(audioFile, ignoreCase = true) }
                    ?: listed.firstOrNull { it.path.substringAfterLast('/').equals(audioFile.substringAfterLast('/'), ignoreCase = true) }
                    ?: throw IOException("Fichier FLAC introuvable dans le cloud : $audioFile")
            }
            flacFiles[audioFile] = cf
            return cache.fetch(cf)
        }

        override fun discoverSubtitles(episode: Int): List<ExternalSubtitle> {
            val all = cache.listMedia(subfolder)
            val found = mutableListOf<ExternalSubtitle>()
            for (f in all) {
                val name = f.path.substringAfterLast('/')
                if (SubtitleNames.isSubtitle(name) && SubtitleNames.matchesEpisode(name, episode)) {
                    val sub = SubtitleNames.subtitleOf(f.path)
                    subFiles[sub.id] = f
                    found += sub
                }
            }
            return found.sortedWith(compareBy({ if (it.lang == "fr") 0 else 1 }, { it.id }))
        }

        override fun fetchSubtitle(subtitle: ExternalSubtitle): File? {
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
    }
}
