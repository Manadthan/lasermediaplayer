package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.CatalogRepository
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout
import io.github.manadthan.lmpplus.cover.LocalCoverStore
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.OfflineStore
import io.github.manadthan.lmpplus.session.CatalogDiscMatch
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.subtitles.ExternalSubtitle
import io.github.manadthan.lmpplus.subtitles.SubtitleNames
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class OfflineDisc(
    val id: String,
    val isoKey: String,
    val title: String,
    val discId: String?,
    val volumeNumber: Int?,
    val isoFile: File,
    val coverFile: File?,
    val mediaDir: File,
    val totalBytes: Long,
    val flacCount: Int,
    val subCount: Int,
)

internal data class OfflineDownloadState(
    val isoKey: String,
    val title: String,
    val phase: String,
    val bytesDone: Long,
    val bytesTotal: Long,
    val error: String? = null,
)

/**
 * Téléchargement complet hors-ligne d'un volume du cloud : ISO + pistes FLAC + sous-titres + jaquette.
 * Stocké dans `filesDir/offline/<id>/` (indépendant des caches LRU, jamais évincé automatiquement) et
 * supprimable en un clic pour libérer l'espace disque.
 */
internal object OfflineLibrary {
    private const val PREFS = "offline_library"
    private const val KEY_STORAGE = "storage_location"

    enum class StorageLocation(val key: String, val label: String) {
        INTERNAL("internal", "Stockage interne"),
        SDCARD("sdcard", "Carte microSD");

        companion object {
            fun fromKey(key: String?): StorageLocation = entries.firstOrNull { it.key == key } ?: INTERNAL
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "LmpPlus-offline-dl").apply { isDaemon = true } }
    private val cancelFlag = AtomicBoolean(false)

    /** État du téléchargement en cours (observé par l'UI Compose), ou null. */
    val download = mutableStateOf<OfflineDownloadState?>(null)
    /** Incrémenté à chaque fin de téléchargement ou suppression pour rafraîchir la grille et les options. */
    val version = mutableIntStateOf(0)

    private fun internalRoot(context: Context): File = File(context.applicationContext.filesDir, "offline")

    /** Dossier privé sur la carte microSD amovible (aucune permission SAF requise), ou null si absente. */
    fun sdCardRoot(context: Context): File? {
        val dirs = context.applicationContext.getExternalFilesDirs(null)
        // Index 0 = stockage interne émulé ; index 1+ = carte microSD / stockage amovible.
        for (i in 1 until dirs.size) {
            val d = dirs[i] ?: continue
            if (d.exists() || d.mkdirs()) return File(d, "offline")
        }
        return null
    }

    fun hasSdCard(context: Context): Boolean = sdCardRoot(context) != null

    fun storageLocation(context: Context): StorageLocation {
        val saved = StorageLocation.fromKey(
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_STORAGE, null),
        )
        return if (saved == StorageLocation.SDCARD && !hasSdCard(context)) StorageLocation.INTERNAL else saved
    }

    fun setStorageLocation(context: Context, loc: StorageLocation) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_STORAGE, loc.key).apply()
    }

    private fun activeRootDir(context: Context): File =
        if (storageLocation(context) == StorageLocation.SDCARD) sdCardRoot(context) ?: internalRoot(context)
        else internalRoot(context)

    private fun allRootDirs(context: Context): List<File> =
        listOfNotNull(internalRoot(context), sdCardRoot(context)).distinctBy { it.absolutePath }

    fun storageSummary(context: Context): String {
        val loc = storageLocation(context)
        val free = CloudMediaHost.formatBytes(availableBytes(context))
        return "${loc.label} ($free libres)"
    }

    fun idForKey(isoKey: String): String {
        val md = MessageDigest.getInstance("SHA-256").digest(isoKey.toByteArray(Charsets.UTF_8))
        return md.take(12).joinToString("") { "%02x".format(it) }
    }

    private fun safeFileName(title: String): String =
        title.replace(Regex("""[^A-Za-z0-9._ -]"""), "_").trim().ifBlank { "disc" }

    /** Liste tous les DVD téléchargés hors-ligne (stockage interne + carte microSD). */
    fun list(context: Context): List<OfflineDisc> {
        val out = mutableListOf<OfflineDisc>()
        val seen = mutableSetOf<String>()
        for (root in allRootDirs(context)) {
            val dirs = root.listFiles()?.filter { it.isDirectory } ?: continue
            for (dir in dirs) {
                val disc = readMeta(dir) ?: continue
                if (seen.add(disc.isoKey)) out += disc
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }

    fun hasAny(context: Context): Boolean = list(context).isNotEmpty()

    fun findByKey(context: Context, isoKey: String): OfflineDisc? {
        val id = idForKey(isoKey)
        for (root in allRootDirs(context)) {
            val dir = File(root, id)
            if (dir.isDirectory) readMeta(dir)?.let { return it }
        }
        return null
    }

    fun totalBytes(context: Context): Long {
        var sum = 0L
        for (root in allRootDirs(context)) {
            if (!root.exists()) continue
            root.walkTopDown().forEach { if (it.isFile) sum += it.length() }
        }
        return sum
    }

    fun delete(context: Context, id: String) {
        for (root in allRootDirs(context)) {
            val dir = File(root, id)
            if (dir.exists()) dir.deleteRecursively()
        }
        main.post { version.intValue++ }
    }

    /** FEAT-016 — téléchargements partiels (interrompus ou annulés) présents sur l'appareil. */
    fun listPartials(context: Context): List<OfflineStore.PartialDownload> =
        OfflineStore.listPartials(allRootDirs(context))

    fun findPartialByKey(context: Context, isoKey: String): OfflineStore.PartialDownload? =
        listPartials(context).firstOrNull { it.isoKey == isoKey }

    fun partialBytes(context: Context): Long =
        OfflineStore.partialBytes(allRootDirs(context))

    /** Supprime uniquement les téléchargements partiels (en protégeant celui éventuellement en cours). */
    fun purgePartials(context: Context): Int {
        val skip = synchronized(queueLock) {
            buildSet {
                activeKey?.let { add(idForKey(it)) }
                pendingQueue.forEach { add(idForKey(it.item.iso.key)) }
            }
        }
        val count = OfflineStore.purgePartials(allRootDirs(context), skipIds = skip)
        if (count > 0) main.post { version.intValue++ }
        return count
    }

    fun deletePartial(context: Context, id: String): Boolean {
        val ok = OfflineStore.deletePartial(allRootDirs(context), id)
        if (ok) main.post { version.intValue++ }
        return ok
    }

    private data class QueuedDownload(val item: CloudLibrary.Item, val copy: CloudLibrary.Copy)

    private val queueLock = Any()
    private val pendingQueue = ArrayDeque<QueuedDownload>()
    private var activeKey: String? = null
    private var workerRunning = false

    /** Clés des ISO en attente dans la file de téléchargement. */
    val queuedKeys = mutableStateOf<Set<String>>(emptySet())
    /** Nombre de volumes en attente après le téléchargement en cours. */
    val queueCount = mutableIntStateOf(0)

    private fun syncQueueUiLocked() {
        val keys = pendingQueue.map { it.item.iso.key }.toSet()
        val count = pendingQueue.size
        main.post {
            queuedKeys.value = keys
            queueCount.intValue = count
        }
    }

    fun deleteAll(context: Context) {
        cancelAllDownloads()
        for (root in allRootDirs(context)) {
            if (root.exists()) root.deleteRecursively()
        }
        main.post { version.intValue++ }
    }

    fun cancelDownload() {
        cancelFlag.set(true)
    }

    fun cancelAllDownloads() {
        synchronized(queueLock) {
            pendingQueue.clear()
            syncQueueUiLocked()
        }
        cancelFlag.set(true)
    }

    fun dismissError() {
        if (download.value?.error != null) download.value = null
    }

    /** Espace disque libre (octets) sur l'emplacement choisi (interne ou microSD). */
    fun availableBytes(context: Context): Long = try {
        val root = activeRootDir(context).apply { mkdirs() }
        StatFs(root.path).availableBytes
    } catch (_: Exception) {
        0L
    }

    /** Ajoute un volume à la file de téléchargement hors-ligne (ISO + jaquette + FLAC + sous-titres). */
    fun startDownload(context: Context, item: CloudLibrary.Item, copy: CloudLibrary.Copy) {
        val app = context.applicationContext
        val key = item.iso.key
        val shouldStart = synchronized(queueLock) {
            if (activeKey == key || pendingQueue.any { it.item.iso.key == key }) return
            pendingQueue.addLast(QueuedDownload(item, copy))
            syncQueueUiLocked()
            if (workerRunning) false else { workerRunning = true; true }
        }
        if (!shouldStart) return
        io.execute { drainQueue(app) }
    }

    private fun drainQueue(app: Context) {
        try {
            while (true) {
                val next = synchronized(queueLock) {
                    val polled = pendingQueue.removeFirstOrNull()
                    activeKey = polled?.item?.iso?.key
                    syncQueueUiLocked()
                    if (polled == null) workerRunning = false
                    polled
                } ?: break
                cancelFlag.set(false)
                runSingleDownload(app, next.item, next.copy)
            }
        } finally {
            synchronized(queueLock) {
                activeKey = null
                workerRunning = false
            }
            OfflineDownloadService.stop(app)
        }
    }

    private fun runSingleDownload(app: Context, item: CloudLibrary.Item, copy: CloudLibrary.Copy) {
        val isoKey = item.iso.key
        val title = item.title
        val total = copy.iso.size
        val dir = File(activeRootDir(app), idForKey(isoKey)).apply { mkdirs() }
        var lastNotifAt = 0L
        fun report(phase: String, done: Long, forceNotif: Boolean = false) {
            postState(OfflineDownloadState(isoKey, title, phase, done, total))
            val now = System.currentTimeMillis()
            if (forceNotif || now - lastNotifAt >= 1000L) {
                lastNotifAt = now
                val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else -1
                val rem = synchronized(queueLock) { pendingQueue.size }
                val suffix = if (rem > 0) " (+$rem en attente)" else ""
                val detail = if (total > 0L && done < total) {
                    "$phase $pct % (${CloudMediaHost.formatBytes(done)} / ${CloudMediaHost.formatBytes(total)})$suffix"
                } else "$phase$suffix"
                OfflineDownloadService.update(app, title, detail, pct)
            }
        }
        report("Préparation…", 0L, forceNotif = true)
        try {
                CloudLibraryHost.get(app)
                val store = CloudLibraryHost.storeOf(copy.kind)
                    ?: throw IOException("Source cloud non configurée")
                val known = runCatching { CloudLibraryHost.openerOf(store).knownIdentity(copy.iso) }.getOrNull()
                val discLabel = known?.first?.takeIf { it.isNotBlank() } ?: title
                val discId = known?.second?.takeIf { it.isNotBlank() }
                val safeTitle = safeFileName(discLabel)
                val finalIso = File(dir, "$safeTitle.iso")
                val partIso = File(dir, "$safeTitle.iso.part")

                // 1. Téléchargement de l'ISO (reprenable si .part existe)
                val alreadyBytes = if (finalIso.isFile && finalIso.length() == total) total
                else if (partIso.isFile && partIso.length() < total) partIso.length()
                else 0L
                val needed = (total - alreadyBytes).coerceAtLeast(0L) + 64L * 1024 * 1024
                val free = availableBytes(app)
                if (free in 1 until needed) {
                    throw IOException("Espace insuffisant (${CloudMediaHost.formatBytes(free)} libre, ${CloudMediaHost.formatBytes(needed)} requis)")
                }

                if (!finalIso.isFile || finalIso.length() != total) {
                    OfflineStore.writePartial(dir, isoKey, title, partIso.name, total)
                    var pos = if (partIso.isFile && partIso.length() < total) partIso.length() else 0L
                    var lastReport = 0L
                    report("Téléchargement ISO…", pos, forceNotif = true)
                    store.rangeSource(copy.iso).use { src ->
                        FileOutputStream(partIso, pos > 0L).use { out ->
                            val chunkMax = 16 * 1024 * 1024
                            val piece = 256 * 1024
                            while (pos < total) {
                                if (cancelFlag.get()) throw CancelledDownloadException()
                                val len = minOf(chunkMax.toLong(), total - pos).toInt()
                                src.readPieces(pos, len, piece) { _, data ->
                                    if (cancelFlag.get()) throw CancelledDownloadException()
                                    out.write(data)
                                    pos += data.size
                                    val now = System.currentTimeMillis()
                                    if (now - lastReport >= 250L || pos >= total) {
                                        lastReport = now
                                        report("Téléchargement ISO…", pos)
                                    }
                                }
                            }
                            out.fd.sync()
                        }
                    }
                    if (finalIso.exists()) finalIso.delete()
                    if (!partIso.renameTo(finalIso)) {
                        throw IOException("Impossible de finaliser le fichier ISO")
                    }
                }

                if (cancelFlag.get()) throw CancelledDownloadException()

                // 2. Jaquette (à côté de l'ISO, puis locale FEAT-002, puis cloud FEAT-014)
                report("Téléchargement jaquette…", total, forceNotif = true)
                val coverSrc = runCatching { store.fetchCover(copy.iso, CloudLibraryHost.coversDir()) }.getOrNull()
                    ?: runCatching { LocalCoverStore.find(app, discLabel, discId) }.getOrNull()
                    ?: runCatching { CloudMediaHost.findCover(app, discLabel, discId) }.getOrNull()
                var savedCoverName = ""
                if (coverSrc != null && coverSrc.isFile) {
                    val ext = coverSrc.extension.lowercase().ifBlank { "jpg" }
                    val dst = File(dir, "cover.$ext")
                    runCatching { coverSrc.copyTo(dst, overwrite = true); savedCoverName = dst.name }
                }

                if (cancelFlag.get()) throw CancelledDownloadException()

                // 3. FLAC + sous-titres + catalogues génériques (FEAT-011 + FEAT-016)
                val mediaDir = File(dir, "media").apply { mkdirs() }
                val volume = CatalogDiscMatch.labelVolume(discLabel) ?: CatalogDiscMatch.labelVolume(title)
                var flacCount = 0
                var subCount = 0
                val mediaStore = CloudMediaHost.activeStore(app) ?: store
                val subfolder = CloudMediaHost.folder(app)
                val listed = runCatching {
                    mediaStore.listFiles(subfolder, setOf("flac", "srt", "ass", "ssa", "vtt", "json"))
                }.getOrDefault(emptyList())

                val targets = mutableListOf<CloudFile>()
                val seenTargetKeys = mutableSetOf<String>()
                fun addTarget(cf: CloudFile) {
                    if (seenTargetKeys.add(cf.key)) targets += cf
                }

                // 3a. Catalogues génériques (*.catalog.json) : télécharger le catalogue qui décrit ce disque + ses pistes
                val catalogFiles = listed.filter { CatalogMerger.isCatalogFileName(it.path.substringAfterLast('/')) }
                val genericEpisodes = mutableSetOf<Int>()
                val genericAudioFiles = mutableListOf<String>()
                for (cf in catalogFiles) {
                    if (cancelFlag.get()) throw CancelledDownloadException()
                    val name = cf.path.substringAfterLast('/')
                    val tmpCat = File(mediaDir, "$name.tmp")
                    try {
                        mediaStore.downloadTo(cf, tmpCat, 4L * 1024 * 1024)
                        val raw = tmpCat.readText(Charsets.UTF_8)
                        val merged = CatalogMerger.merge(
                            listOf(CatalogMerger.CatalogSource(name, raw, CatalogMerger.defaultLayoutForFileName(name))),
                        ).catalog
                        val matched = merged.findDisc(discId, discLabel) ?: merged.findDisc(discId, title)
                        if (matched != null) {
                            val dstCat = File(mediaDir, name)
                            if (dstCat.exists()) dstCat.delete()
                            tmpCat.renameTo(dstCat)
                            for (ep in matched.episodes) {
                                genericEpisodes += ep.episode
                                ep.externalAudioTracks.forEach { genericAudioFiles += it.audioFile }
                            }
                        } else {
                            tmpCat.delete()
                        }
                    } catch (_: Exception) {
                        tmpCat.delete()
                    }
                }
                OfflineStore.catalogAudioTargets(genericAudioFiles, listed).forEach(::addTarget)

                // 3b. Pistes DBZ Pony Canyon (ou épisodes du catalogue générique pour sous-titres)
                val episodes = buildSet {
                    addAll(genericEpisodes)
                    if (volume != null) {
                        addAll((3..8).mapNotNull { PonyCanyonLayout.episodeNumber(volume, it) })
                    }
                }
                if (episodes.isNotEmpty()) {
                    for (cf in listed) {
                        val name = cf.path.substringAfterLast('/')
                        val isFlac = volume != null && name.endsWith(".flac", ignoreCase = true) &&
                            episodes.any { CatalogRepository.matchesEpisode(name, it) } &&
                            CatalogRepository.classifyTrack(cf.path) != null
                        val isSub = SubtitleNames.isSubtitle(name) &&
                            episodes.any { SubtitleNames.matchesEpisode(name, it) }
                        if (isFlac || isSub) addTarget(cf)
                    }
                }

                var done = 0
                for (cf in targets) {
                    if (cancelFlag.get()) throw CancelledDownloadException()
                    done++
                    report("FLAC & sous-titres ($done/${targets.size})…", total, forceNotif = true)
                    val name = cf.path.substringAfterLast('/')
                    val dst = File(mediaDir, name)
                    if (!dst.isFile || (cf.size > 0L && dst.length() != cf.size)) {
                        val tmp = File(mediaDir, "$name.part")
                        try {
                            mediaStore.downloadTo(cf, tmp, CloudMediaCache.MAX_SINGLE_FILE_BYTES)
                            if (dst.exists()) dst.delete()
                            tmp.renameTo(dst)
                        } catch (e: Exception) {
                            tmp.delete()
                            Log.w(LASER_TAG, "offline media download failed for $name", e)
                        }
                    }
                    if (dst.isFile) {
                        if (name.endsWith(".flac", ignoreCase = true)) flacCount++
                        else if (SubtitleNames.isSubtitle(name)) subCount++
                    }
                }

                // 4. Écriture atomique des métadonnées et nettoyage du marqueur partiel
                val metaTmp = File(dir, "meta.tsv.tmp")
                val meta = File(dir, "meta.tsv")
                val lines = listOf(
                    "isoKey\t${isoKey.replace('\t', ' ')}",
                    "title\t${title.replace('\t', ' ')}",
                    "discId\t${discId.orEmpty()}",
                    "volume\t${volume?.toString().orEmpty()}",
                    "isoFile\t${finalIso.name}",
                    "coverFile\t$savedCoverName",
                    "flacCount\t$flacCount",
                    "subCount\t$subCount",
                )
                metaTmp.writeText(lines.joinToString("\n"), Charsets.UTF_8)
                if (meta.exists()) meta.delete()
                metaTmp.renameTo(meta)
                OfflineStore.clearPartialMeta(dir)

                main.post {
                    download.value = null
                    version.intValue++
                }
            } catch (_: CancelledDownloadException) {
                main.post {
                    download.value = null
                    version.intValue++
                }
            } catch (e: Exception) {
                Log.w(LASER_TAG, "offline download failed", e)
                postState(OfflineDownloadState(isoKey, title, "Erreur", 0L, total, error = e.message ?: e.javaClass.simpleName))
                main.post { version.intValue++ }
            }
    }

    private fun postState(state: OfflineDownloadState) {
        main.post { download.value = state }
    }

    private fun readMeta(dir: File): OfflineDisc? {
        val meta = File(dir, "meta.tsv")
        if (!meta.isFile) return null
        val map = runCatching {
            meta.readLines(Charsets.UTF_8).mapNotNull { line ->
                val i = line.indexOf('\t')
                if (i <= 0) null else line.substring(0, i) to line.substring(i + 1)
            }.toMap()
        }.getOrNull() ?: return null
        val isoKey = map["isoKey"]?.takeIf { it.isNotBlank() } ?: return null
        val title = map["title"]?.takeIf { it.isNotBlank() } ?: return null
        val isoFileName = map["isoFile"]?.takeIf { it.isNotBlank() } ?: return null
        val isoFile = File(dir, isoFileName)
        if (!isoFile.isFile) return null
        val coverFile = map["coverFile"]?.takeIf { it.isNotBlank() }?.let { File(dir, it) }?.takeIf { it.isFile }
        val mediaDir = File(dir, "media")
        var total = 0L
        dir.walkTopDown().forEach { if (it.isFile) total += it.length() }
        return OfflineDisc(
            id = dir.name,
            isoKey = isoKey,
            title = title,
            discId = map["discId"]?.takeIf { it.isNotBlank() },
            volumeNumber = map["volume"]?.toIntOrNull(),
            isoFile = isoFile,
            coverFile = coverFile,
            mediaDir = mediaDir,
            totalBytes = total,
            flacCount = map["flacCount"]?.toIntOrNull() ?: 0,
            subCount = map["subCount"]?.toIntOrNull() ?: 0,
        )
    }

    /* ---- Lecture des FLAC / sous-titres / jaquettes téléchargés hors-ligne (0 réseau) ---- */

    fun discoverFlacs(context: Context, episode: Int): List<ExternalAudioTrack> {
        val tracks = mutableListOf<ExternalAudioTrack>()
        for (disc in list(context)) {
            val files = disc.mediaDir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile || !f.name.endsWith(".flac", ignoreCase = true)) continue
                if (!CatalogRepository.matchesEpisode(f.name, episode)) continue
                when (CatalogRepository.classifyTrack(f.name)) {
                    "jp_broadcast_tv" -> if (tracks.none { it.id == "jp_broadcast_tv" }) {
                        tracks += ExternalAudioTrack(
                            id = "jp_broadcast_tv",
                            label = "Japonais Broadcast TV (FLAC · hors-ligne)",
                            lang = "ja",
                            audioFile = f.name,
                            offsetMs = CatalogRepository.DEFAULT_JP_TV_OFFSET_MS,
                        )
                    }
                    "fr_vf" -> if (tracks.none { it.id == "fr_vf" }) {
                        tracks += ExternalAudioTrack(
                            id = "fr_vf",
                            label = "Français (VF FLAC · hors-ligne)",
                            lang = "fr",
                            audioFile = f.name,
                            offsetMs = CatalogRepository.DEFAULT_FR_VF_OFFSET_MS,
                        )
                    }
                }
            }
        }
        return tracks.sortedBy { if (it.id == "fr_vf") 0 else 1 }
    }

    fun findFlac(context: Context, audioFile: String): File? {
        val targetName = audioFile.substringAfterLast('/')
        for (disc in list(context)) {
            val files = disc.mediaDir.listFiles() ?: continue
            files.firstOrNull { it.isFile && it.name.equals(targetName, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    fun discoverSubtitles(context: Context, episode: Int): List<ExternalSubtitle> {
        val found = mutableListOf<ExternalSubtitle>()
        for (disc in list(context)) {
            val files = disc.mediaDir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                if (SubtitleNames.isSubtitle(f.name) && SubtitleNames.matchesEpisode(f.name, episode)) {
                    val sub = SubtitleNames.subtitleOf(f.name)
                    if (found.none { it.id == sub.id }) found += sub
                }
            }
        }
        return found.sortedWith(compareBy({ if (it.lang == "fr") 0 else 1 }, { it.id }))
    }

    fun findSubtitle(context: Context, subtitle: ExternalSubtitle): File? {
        val targetName = subtitle.id.substringAfterLast('/')
        for (disc in list(context)) {
            val files = disc.mediaDir.listFiles() ?: continue
            files.firstOrNull { it.isFile && it.name.equals(targetName, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    fun findCover(context: Context, discLabel: String, discId: String?): File? {
        val normLabel = discLabel.trim().lowercase()
        for (disc in list(context)) {
            val cover = disc.coverFile ?: continue
            if (discId != null && disc.discId != null && disc.discId.equals(discId, ignoreCase = true)) return cover
            if (disc.title.trim().lowercase() == normLabel || disc.isoFile.nameWithoutExtension.trim().lowercase() == normLabel) return cover
        }
        return null
    }

    /** FEAT-011 / FEAT-016 — lit les fichiers `*.catalog.json` embarqués dans les volumes hors-ligne. */
    fun loadCatalogs(context: Context): List<CatalogMerger.CatalogSource> {
        val out = mutableListOf<CatalogMerger.CatalogSource>()
        for (disc in list(context)) {
            val files = disc.mediaDir.listFiles()
                ?.filter { it.isFile && CatalogMerger.isCatalogFileName(it.name) }
                ?.sortedBy { it.name.lowercase() }
                ?: continue
            for (f in files) {
                runCatching {
                    out += CatalogMerger.CatalogSource(
                        name = "offline:${disc.id}/${f.name}",
                        rawJson = f.readText(Charsets.UTF_8),
                        defaultLayout = CatalogMerger.defaultLayoutForFileName(f.name),
                    )
                }
            }
        }
        return out
    }

    private class CancelledDownloadException : IOException("Téléchargement annulé")
}
