package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.progress.BookmarkData
import io.github.manadthan.lmpplus.progress.DiscValues
import io.github.manadthan.lmpplus.progress.ProgressCodec
import io.github.manadthan.lmpplus.progress.ProgressDoc
import io.github.manadthan.lmpplus.progress.ProgressKeys
import io.github.manadthan.lmpplus.progress.ProgressMerge
import io.github.manadthan.lmpplus.progress.ProgressRemote
import io.github.manadthan.lmpplus.progress.ProgressSync
import io.github.manadthan.lmpplus.progress.ResumeData
import java.util.UUID

/**
 * FEAT-033 — passerelle entre les préférences locales de LMP Light (`ResumeStore` + `WatchedStore`) et le moteur
 * `ProgressSync` / `ProgressMerge` de `plus-stream` (même fichier `lmpplus-progress.json` que LMP Plus, FEAT-020).
 *
 * - Les épisodes « Vu » (`watched|DVD_VIDEO|<discId>|<ep>`) correspondent 1-pour-1 à `DiscValues.watched`.
 * - Les points de reprise (`resume|DVD_VIDEO|<discId>|<ep>`) sont stockés dans `DiscValues.resume["ep<N>"]` (avec
 *   `trackId` dans `mode`) ET le dernier épisode repris du disque est aussi exposé comme `DiscValues.bookmark` afin que
 *   LMP Plus retrouve la reprise directement (et inversement, un `BookmarkData` écrit par Plus est importé dans Light).
 */
class LightProgressBridge(
    private val store: KeyValueStore,
    private val deviceName: String,
) {
    val deviceId: String
        get() = store.get(K_DEVICE_ID)?.ifEmpty { null }
            ?: UUID.randomUUID().toString().also { store.put(K_DEVICE_ID, it) }

    /** Lit la base de datation (dernier état synchronisé), ou [ProgressDoc.EMPTY] à la 1re synchro. */
    fun baseline(): ProgressDoc =
        store.get(K_BASELINE)?.let { runCatching { ProgressCodec.decode(it.toByteArray(Charsets.UTF_8)) }.getOrNull() }
            ?: ProgressDoc.EMPTY

    /** Lit l'état local actuel de tous les disques `DVD_VIDEO|<discId>` dans [store]. */
    fun readLocalValues(): Map<String, DiscValues> {
        val resumes = LinkedHashMap<String, MutableMap<Int, Pair<Long, String>>>()
        val watched = LinkedHashMap<String, MutableSet<Int>>()
        for (k in store.keys()) {
            when {
                k.startsWith(RESUME_PREFIX) -> {
                    val rest = k.removePrefix(RESUME_PREFIX)
                    val epStr = rest.substringAfterLast('|', "")
                    val discKey = rest.substringBeforeLast('|', "")
                    val ep = epStr.toIntOrNull() ?: continue
                    if (!ProgressKeys.isSynced(discKey)) continue
                    val raw = store.get(k) ?: continue
                    val pos = raw.substringBefore(';').toLongOrNull() ?: continue
                    val track = raw.substringAfter(';', "")
                    resumes.getOrPut(discKey) { LinkedHashMap() }[ep] = pos to track
                }
                k.startsWith(WATCHED_PREFIX) -> {
                    val rest = k.removePrefix(WATCHED_PREFIX)
                    val epStr = rest.substringAfterLast('|', "")
                    val discKey = rest.substringBeforeLast('|', "")
                    val ep = epStr.toIntOrNull() ?: continue
                    if (!ProgressKeys.isSynced(discKey)) continue
                    if (store.get(k) == "1") watched.getOrPut(discKey) { LinkedHashSet() }.add(ep)
                }
            }
        }
        val allDiscs = (resumes.keys + watched.keys).toSortedSet()
        return allDiscs.associateWith { discKey ->
            val eps = resumes[discKey].orEmpty()
            val resumeMap = eps.entries.associate { (ep, v) ->
                "ep$ep" to ResumeData(title = ep, timeMs = v.first, lengthMs = 0L, mode = v.second)
            }
            val latestEp = store.get("$LAST_RESUME_PREFIX$discKey")?.toIntOrNull()?.takeIf { it in eps }
                ?: eps.keys.maxOrNull()
            val bookmark = latestEp?.let { ep -> BookmarkData(episode = ep, dvdTitle = 0, timeMs = eps[ep]!!.first) }
            DiscValues(resume = resumeMap, bookmark = bookmark, watched = watched[discKey].orEmpty())
        }.filterValues { !it.isEmpty }
    }

    /** Applique le document fusionné [doc] dans [store] et mémorise [doc] comme nouvelle base de datation. */
    fun applyMerged(doc: ProgressDoc) {
        val values = ProgressMerge.values(doc)
        val syncedDiscs = (doc.discs.keys + readLocalValues().keys).filter(ProgressKeys::isSynced).toSet()
        for (discKey in syncedDiscs) {
            val target = values[discKey] ?: DiscValues()
            // 1. Points de reprise : fusion de resume["ep<N>"] et bookmark (venant de Plus)
            val desiredResumes = LinkedHashMap<Int, Pair<Long, String>>()
            for ((slot, data) in target.resume) {
                val ep = slot.removePrefix("ep").toIntOrNull() ?: continue
                if (data.timeMs >= ResumeStore.MIN_MS) desiredResumes[ep] = data.timeMs to data.mode
            }
            target.bookmark?.let { bm ->
                if (bm.timeMs >= ResumeStore.MIN_MS && bm.episode !in desiredResumes) {
                    desiredResumes[bm.episode] = bm.timeMs to ""
                }
            }
            // Nettoie les anciens resume| de ce disque qui ne sont plus dans target
            for (k in store.keys().toList()) {
                if (k.startsWith("$RESUME_PREFIX$discKey|")) {
                    val ep = k.substringAfterLast('|').toIntOrNull()
                    if (ep == null || ep !in desiredResumes) store.remove(k)
                }
            }
            for ((ep, pair) in desiredResumes) {
                store.put("$RESUME_PREFIX$discKey|$ep", "${pair.first};${pair.second}")
            }
            val bm = target.bookmark
            if (bm != null) store.put("$LAST_RESUME_PREFIX$discKey", bm.episode.toString())
            else if (desiredResumes.isEmpty()) store.remove("$LAST_RESUME_PREFIX$discKey")

            // 2. Épisodes « Vu »
            for (k in store.keys().toList()) {
                if (k.startsWith("$WATCHED_PREFIX$discKey|")) {
                    val ep = k.substringAfterLast('|').toIntOrNull()
                    if (ep == null || ep !in target.watched) store.remove(k)
                }
            }
            for (ep in target.watched) {
                store.put("$WATCHED_PREFIX$discKey|$ep", "1")
            }
        }
        store.put(K_BASELINE, ProgressCodec.encode(doc).toString(Charsets.UTF_8))
    }

    /** Exécute une synchronisation complète (lecture, fusion, écriture si [canWrite]) ; ne lève pas d'exception. */
    fun sync(remote: ProgressRemote, canWrite: Boolean, nowMs: Long = System.currentTimeMillis()): ProgressSync.Outcome {
        val local = ProgressMerge.stamp(baseline(), readLocalValues(), nowMs, deviceId, deviceName)
        val outcome = ProgressSync(remote, canWrite).sync(local)
        outcome.merged?.let { applyMerged(it) }
        return outcome
    }

    companion object {
        const val K_DEVICE_ID = "progress_device_id"
        const val K_BASELINE = "progress_baseline"
        const val MIN_AUTO_INTERVAL_MS = 60_000L
        private const val RESUME_PREFIX = "resume|"
        private const val WATCHED_PREFIX = "watched|"
        private const val LAST_RESUME_PREFIX = "last_resume|"
    }
}
