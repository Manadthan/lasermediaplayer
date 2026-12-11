package io.github.manadthan.lmpplus.catalog

import kotlinx.serialization.json.Json

/**
 * FEAT-011 — parsing résilient et fusion de plusieurs catalogues DVD (utilisateur local, cloud, hors-ligne, embarqué).
 *
 * Les sources sont fournies par ordre décroissant de priorité : un disque (`disc_id` ou `volume_id`) présent dans
 * plusieurs catalogues conserve la définition de la source prioritaire. Tout fichier JSON invalide ou portant une
 * version de schéma non prise en charge est ignoré avec un message d'erreur dans [MergeResult.errors], sans bloquer
 * les autres catalogues.
 */
object CatalogMerger {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Une source JSON brute de catalogue avec son nom d'origine et sa disposition par défaut. */
    data class CatalogSource(
        val name: String,
        val rawJson: String,
        val defaultLayout: String = DvdCatalog.LAYOUT_GENERIC,
    )

    data class MergeResult(
        val catalog: DvdCatalog,
        val loadedSources: List<String>,
        val errors: List<String>,
    )

    fun isCatalogFileName(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.endsWith(".catalog.json") || lower == "pony_canyon_catalog.json"
    }

    fun defaultLayoutForFileName(fileName: String): String =
        if (fileName.equals("pony_canyon_catalog.json", ignoreCase = true) ||
            fileName.equals("default_catalog.json", ignoreCase = true)
        ) DvdCatalog.LAYOUT_PONY_CANYON else DvdCatalog.LAYOUT_GENERIC

    fun merge(sources: List<CatalogSource>): MergeResult {
        val mergedDiscs = mutableListOf<DiscEntry>()
        val seenDiscIds = mutableSetOf<String>()
        val seenVolumeIds = mutableSetOf<String>()
        val loaded = mutableListOf<String>()
        val errors = mutableListOf<String>()
        var trackPreference: List<String>? = null

        for (source in sources) {
            val parsed = try {
                json.decodeFromString<DvdCatalog>(source.rawJson)
            } catch (e: Exception) {
                errors += "${source.name} : JSON invalide (${e.message ?: e.javaClass.simpleName})"
                continue
            }
            if (parsed.schemaVersion != DvdCatalog.CURRENT_SCHEMA_VERSION) {
                errors += "${source.name} : version de schéma non supportée (${parsed.schemaVersion})"
                continue
            }
            loaded += source.name
            if (trackPreference == null && parsed.defaultTrackPreference.isNotEmpty()) {
                trackPreference = parsed.defaultTrackPreference
            }
            val catalogLayout = normalizeLayout(parsed.layout) ?: normalizeLayout(source.defaultLayout)
                ?: DvdCatalog.LAYOUT_GENERIC
            for (disc in parsed.discs) {
                val idKey = disc.discId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                val volKey = disc.volumeId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                if (idKey != null && idKey in seenDiscIds) continue
                if (volKey != null && volKey in seenVolumeIds) continue
                if (idKey != null) seenDiscIds += idKey
                if (volKey != null) seenVolumeIds += volKey
                val effectiveLayout = normalizeLayout(disc.layout) ?: catalogLayout
                mergedDiscs += disc.copy(layout = effectiveLayout)
            }
        }

        val finalCatalog = DvdCatalog(
            schemaVersion = DvdCatalog.CURRENT_SCHEMA_VERSION,
            defaultTrackPreference = trackPreference ?: DvdCatalog().defaultTrackPreference,
            discs = mergedDiscs,
        )
        return MergeResult(finalCatalog, loaded, errors)
    }

    private fun normalizeLayout(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        DvdCatalog.LAYOUT_PONY_CANYON -> DvdCatalog.LAYOUT_PONY_CANYON
        DvdCatalog.LAYOUT_GENERIC -> DvdCatalog.LAYOUT_GENERIC
        else -> null
    }
}
