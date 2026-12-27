package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.progress.ProgressCodec
import io.github.manadthan.lmpplus.progress.ProgressDoc
import io.github.manadthan.lmpplus.progress.ProgressKeys
import io.github.manadthan.lmpplus.progress.ProgressRemote
import io.github.manadthan.lmpplus.progress.ProgressSync
import java.util.UUID

/**
 * FEAT-033 — passerelle entre les préférences locales de LMP Light (`ResumeStore` + `WatchedStore`) et le moteur
 * `ProgressSync` / `ProgressMerge` de `plus-stream` (même fichier `lmpplus-progress.json` que LMP Plus, FEAT-020).
 *
 * - « Vu » : `watched|DVD_VIDEO|<discId>|<ep>` ; reprises : `resume|DVD_VIDEO|<discId>|<ep>` ;
 * - datation, marque-page de Plus et conflits : [LightProgressRules] (FEAT-085).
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
    fun readLocal(): Map<String, DiscPoints> {
        val out = LinkedHashMap<String, DiscPoints>()
        for (k in store.keys()) {
            val resume = k.startsWith(RESUME_PREFIX)
            if (!resume && !k.startsWith(WATCHED_PREFIX)) continue
            val rest = k.removePrefix(if (resume) RESUME_PREFIX else WATCHED_PREFIX)
            val disc = rest.substringBeforeLast('|', "").takeIf(ProgressKeys::isSynced) ?: continue
            val ep = rest.substringAfterLast('|').toIntOrNull() ?: continue
            val raw = store.get(k) ?: continue
            val d = out[disc] ?: DiscPoints()
            if (resume) out[disc] = d.copy(points = d.points + (ep to ((raw.substringBefore(';').toLongOrNull() ?: continue) to raw.substringAfter(';', ""))))
            else if (raw == "1") out[disc] = d.copy(seen = d.seen + ep)
        }
        return out
    }

    /** Applique le document fusionné [doc] dans [store] et le mémorise comme nouvelle base de datation. */
    fun applyMerged(doc: ProgressDoc) {
        for ((disc, want) in LightProgressRules.local(doc)) {
            val keep = want.points.entries.associate { (ep, p) -> "$RESUME_PREFIX$disc|$ep" to "${p.first};${p.second}" } +
                want.seen.associate { "$WATCHED_PREFIX$disc|$it" to "1" }
            for (k in store.keys().toList()) if ((k.startsWith("$RESUME_PREFIX$disc|") || k.startsWith("$WATCHED_PREFIX$disc|")) && k !in keep) store.remove(k)
            for ((k, v) in keep) if (store.get(k) != v) store.put(k, v)
        }
        store.put(K_BASELINE, ProgressCodec.encode(doc).toString(Charsets.UTF_8))
    }

    /** Exécute une synchronisation complète (lecture, fusion, écriture si [canWrite]) ; ne lève pas d'exception. */
    fun sync(remote: ProgressRemote, canWrite: Boolean, nowMs: Long = System.currentTimeMillis()): ProgressSync.Outcome {
        val local = LightProgressRules.stamp(baseline(), readLocal(), nowMs, deviceId, deviceName)
        val outcome = ProgressSync(remote, canWrite).sync(local)
        val merged = outcome.merged?.let(LightProgressRules::settle)
        merged?.let(::applyMerged)
        return outcome.copy(merged = merged)
    }

    companion object {
        const val K_DEVICE_ID = "progress_device_id"
        const val K_BASELINE = "progress_baseline"
        const val MIN_AUTO_INTERVAL_MS = 60_000L
        private const val RESUME_PREFIX = "resume|"
        private const val WATCHED_PREFIX = "watched|"
    }
}
