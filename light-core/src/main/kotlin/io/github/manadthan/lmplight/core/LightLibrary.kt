package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.S3Client
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * FEAT-030d — ce que l'appareil sait d'un ISO déjà ouvert : volume reconnu (ou null), étiquette, `discId` (jaquette par
 * étiquette / `discId`, FEAT-014). Gardé dans les préférences, clé = identifiant Drive de l'ISO.
 */
data class KnownDisc(val volume: Int?, val label: String, val discId: String?, val plain: Boolean = false) {
    /** [plain] (FEAT-052 S7) : disque nommé GT, US (FEAT-062) ou coffret des films mais ouvert comme un DVD quelconque ; écrit seulement dans ce cas. */
    fun encode(): String = "${volume ?: ""}\u0001$label\u0001${discId ?: ""}" + if (plain) "\u0001plain" else ""

    companion object {
        fun decode(s: String?): KnownDisc? {
            val p = s?.split('\u0001') ?: return null
            if (p.size !in 3..4) return null
            return KnownDisc(p[0].toIntOrNull(), p[1], p[2].ifEmpty { null }, plain = p.getOrNull(3) == "plain")
        }
    }
}

/** FEAT-030d / FEAT-035 — une case de la bibliothèque : volume DBZ reconnu ou DVD générique ouvrable. */
data class LibraryItem(val iso: CloudIso, val title: String, val volume: Int?, val reason: String?, val known: KnownDisc?, val gt: Int? = null,
    /** Disque Dragon Box US (FEAT-062). */
    val us: UsBox.Disc? = null) {
    /** Disque à épisodes numérotés : volume DBZ, ou disque 1 à 11 de Dragon Ball GT ([gt], FEAT-052). */
    val recognized: Boolean get() = volume != null || !episodes.isEmpty()
    /** FEAT-035 — ISO hors catalogue DBZ, ouvrable comme DVD générique (titres + audio du DVD). */
    val generic: Boolean get() = !recognized

    /** Épisodes du volume (Pony Canyon), vide si DVD générique. */
    val episodes: IntRange get() = volume?.let { v ->
        val first = PonyCanyonLayout.firstEpisode(v)
        first until first + PonyCanyonLayout.episodesInVolume(v)
    } ?: gt?.let(GtBox::episodes) ?: us?.episodes ?: IntRange.EMPTY

    /** Disque du coffret des films ([MovieBox]), d'après le nom de l'ISO ou l'étiquette. */
    val box: MovieBox.Disc? get() = if (volume != null || gt != null || us != null) null else MovieBox.find(title) ?: MovieBox.find(known?.label)

    /** Clés de progression du disque ([ResumeStore], [WatchedStore]) : épisodes DBZ, titres DVD sinon. */
    val progressKeys: IntRange get() = when {
        volume != null -> episodes
        us != null -> us.keys
        recognized -> GtBox.titles(gt!!)
        else -> VolumeProgress.DVD_TITLES
    }

    /** L'épisode ou le titre de clé [key] ; [discId] : celui de l'historique si le disque n'a pas été ouvert sur cet appareil. */
    fun refOf(key: Int, discId: String? = known?.discId): EpisodeRef =
        if (us != null) (if (key in us.keys) UsBox.refOf(key) else EpisodeRef(key, key, generic = true))   // « Titre 14 » lu avant FEAT-062
        else if (recognized && volume == null) GtBox.refs(gt!!).firstOrNull { it.episode == key } ?: EpisodeRef(key, key, generic = true)
        else DiscTitles.of(discId)?.titles?.get(key).let { n ->
            EpisodeRef(key, key, generic = generic, name = n?.label ?: box?.takeIf { known?.plain != true }?.films?.getOrNull(key - 1), detail = n?.detail)
        }

    /** « Vol. 18 » / nom de l'ISO. */
    val caption: String get() = volume?.let { "Vol. $it" }
        ?: gt?.let { "Disque $it" + if (it == GtBox.BONUS_DISC) " — bonus" else "" } ?: us?.label ?: title

    /** « ép. 103-108 » ; DVD générique : « DVD ». */
    val subCaption: String get() = when {
        recognized -> "ép. ${episodes.first}-${episodes.last}"
        gt != null -> "téléfilm et bonus"
        else -> "DVD"
    }

    /** « Vol. 18 — ép. 103 à 108 » (journal, accessibilité). */
    val label: String get() = if (recognized) "${if (gt != null) "${GtBox.NAME}, disque $gt" else if (us != null) "${UsBox.NAME}, coffret ${us.box}, disque ${us.disc}" else "Vol. $volume"} — ép. ${episodes.first} à ${episodes.last}" else title
}

/**
 * FEAT-030d S1 / S7 / A1 — la bibliothèque : une case par ISO du dossier ; volume d'après le disque déjà ouvert sur
 * l'appareil ([KnownDisc], étiquette lue par [LightDisc]) sinon d'après le nom du fichier (« DBZ », « Dragon Ball » et un
 * numéro de volume, `PonyCanyonLayout.parseVolumeNumber`) — aucune lecture d'ISO pour afficher la grille. Triée par
 * numéro de volume (puis nom) ; les non reconnus à la fin, par nom, avec leur raison (FEAT-030 S8).
 */
object LightLibrary {
    private val DBZ = Regex("""(?i)(dbz|dragon[\s_.-]*ball)""")
    private val KAI = Regex("""(?i)(?<![a-z])(?:dbz)?kai(?![a-z])""")

    /** FEAT-066 — « Dragon Ball Z Kai » (`DBZ_KAI_C1D3`) est une autre série : jamais un volume DBZ Pony Canyon. */
    fun isKai(text: String?): Boolean = text != null && KAI.containsMatchIn(text)

    /** Volume d'après le nom de l'ISO (`DBZ_Vol_18.iso`, `Dragon Ball Z 18.iso`), ou null. */
    fun volumeOfName(name: String): Int? {
        val base = CloudLibrary.titleOf(name)
        if (!DBZ.containsMatchIn(base) || GtBox.mentions(base) || isKai(base)) return null
        return PonyCanyonLayout.parseVolumeNumber(base)
    }

    fun build(isos: List<CloudIso>, known: (CloudIso) -> KnownDisc?): List<LibraryItem> {
        val items = isos.map { iso ->
            val title = CloudLibrary.titleOf(iso.name)
            val k = runCatching { known(iso) }.getOrNull()?.let { if (isKai(it.label)) it.copy(volume = null) else it }
            // FEAT-052 S9 : l'étiquette gardée suffit, même si le disque a été ouvert avant que GT soit reconnu
            val gt = if (k?.plain == true) null
                else GtBox.discOf(k?.label) ?: GtBox.discOf(title).takeIf { k?.volume == null }
            val us = if (k?.plain == true || k?.volume != null) null else UsBox.find(k?.label) ?: UsBox.find(title)
            when {
                gt != null -> LibraryItem(iso, title, null, null, k, gt)
                us != null -> LibraryItem(iso, title, null, null, k, us = us)
                k != null && k.volume != null -> LibraryItem(iso, title, k.volume, null, k)
                k != null -> LibraryItem(iso, title, null,
                    "Étiquette du disque « ${k.label.ifEmpty { "vide" }} » absente des catalogues : pas un volume Dragon Ball Z Pony Canyon reconnu.", k)
                else -> when (val v = volumeOfName(iso.name)) {
                    null -> LibraryItem(iso, title, null,
                        "Nom sans « DBZ » ni numéro de volume : toucher « Ouvrir quand même » pour lire l'étiquette du disque.", null)
                    else -> LibraryItem(iso, title, v, null, null)
                }
            }
        }
        val (ok, ko) = items.partition { it.recognized }
        return ok.sortedWith(compareBy<LibraryItem>({ it.gt ?: 0 }, { it.us?.number ?: 0 }, { it.volume }).thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }) +
            ko.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    /**
     * FEAT-030d S1 — jaquette de [item] : l'image posée à côté de l'ISO, sinon une image du dossier au nom de l'ISO, puis
     * à l'étiquette ou au `discId` du disque déjà ouvert — ordre de Plus ([CloudLibrary.chooseCover]), recherche par
     * [CloudMediaCache.findCover] (FEAT-014) ; null : vignette sans image. Hors du fil principal (réseau).
     */
    fun cover(item: LibraryItem, cache: CloudMediaCache, images: List<CloudFile>? = null, subfolder: String = ""): File? {
        val c = CloudLibrary.chooseCover(
            CloudLibrary.Item(item.iso, item.title),
            item.known?.let { it.label to (it.discId ?: "") },
            beside = { iso -> iso.cover?.let { o -> cache.fetch(CloudFile(o.key, "cover.jpg", o.size, o.etag), S3Client.MAX_COVER_BYTES) } },
            // [images] (FEAT-030d correction 2) : images de la liste du dossier déjà lue — même règle que `findCover`
            // (`CloudMediaCache.matchCover`), sans relire le dossier
            folder = { label, discId ->
                if (images == null) cache.findCover(subfolder, label ?: "", discId?.ifEmpty { null })
                else CloudMediaCache.matchCover(images, label ?: "", discId?.ifEmpty { null })?.let { cache.fetch(it, S3Client.MAX_COVER_BYTES) }
            },
        )
        return c.image
    }
}

/** FEAT-042 S2 — filtres rapides de la bibliothèque. */
enum class LibraryFilter(val label: String) {
    ALL("Tous"),
    OFFLINE("Hors-ligne"),
    IN_PROGRESS("En cours"),
    UNWATCHED("Non vus"),
}

/**
 * FEAT-042 S3 / A1 — avancement d'un volume calculé localement depuis `KnownDisc`, `WatchedStore` et `ResumeStore`
 * (0 ouverture d'ISO, 0 requête réseau).
 */
data class VolumeProgress(
    val watchedCount: Int,
    val totalCount: Int,
    val hasResume: Boolean,
    /** FEAT-109 — DVD quelconque : un de ses titres est vu ([watchedCount] ne compte que des épisodes, dans la page web aussi). */
    val titleSeen: Boolean = false,
) {
    /** FEAT-109 — déjà ouvert pour de bon : un épisode ou un titre vu ou commencé. */
    val isTouched: Boolean get() = !isUnwatched || titleSeen
    val isComplete: Boolean get() = totalCount > 0 && watchedCount >= totalCount
    val isInProgress: Boolean get() = hasResume || (totalCount > 0 && watchedCount in 1 until totalCount)
    val isUnwatched: Boolean get() = watchedCount == 0 && !hasResume

    companion object {
        val UNKNOWN = VolumeProgress(0, 0, false)
        /** Un DVD-Video a au plus 99 titres. */
        val DVD_TITLES = 1..99

        fun compute(item: LibraryItem, store: KeyValueStore): VolumeProgress {
            val eps = item.episodes
            val total = if (eps.isEmpty()) 0 else (eps.last - eps.first + 1)
            val discId = item.known?.discId ?: return VolumeProgress(0, total, false)
            val watchedStore = WatchedStore(store, discId)
            val resumeStore = ResumeStore(store, discId)
            if (total == 0) {
                // DVD générique : vérifie si au moins un titre a une reprise
                val anyResume = item.progressKeys.any { resumeStore.get(it) != null }
                return VolumeProgress(0, 0, anyResume, titleSeen = item.progressKeys.any(watchedStore::isWatched))
            }
            var w = 0
            var r = false
            for (ep in item.progressKeys) {
                if (watchedStore.isWatched(ep)) w++
                if (!r && resumeStore.get(ep) != null) r = true
            }
            return VolumeProgress(w, total, r)
        }
    }
}

/**
 * FEAT-042 S1 / S2 / A1 — recherche instantanée en mémoire (numéro de volume, numéro d'épisode inclus dans le volume,
 * titre ou nom d'ISO, insensible à la casse et aux accents) + filtres rapides et compteurs.
 */
object LibrarySearch {
    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val SPACES = Regex("\\s+")

    fun normalize(s: String): String =
        DIACRITICS.replace(Normalizer.normalize(s.trim(), Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

    /** [extra] : autres mots de la case (FEAT-047 : série et nom du disque). */
    fun matchesQuery(item: LibraryItem, rawQuery: String, extra: String = ""): Boolean {
        val q = normalize(rawQuery)
        if (q.isEmpty()) return true
        val haystack = normalize(
            buildString {
                append(item.caption).append(' ')
                append(item.subCaption).append(' ')
                append(item.title).append(' ')
                append(item.iso.name)
                if (item.generic) append(" dvd")
                if (item.gt != null) append(' ').append(GtBox.NAME)
                if (item.us != null) append(' ').append(UsBox.NAME)
                append(' ').append(extra)
            }
        )
        val tokens = q.split(SPACES).filter { it.isNotEmpty() }
        return tokens.all { tok ->
            val num = tok.toIntOrNull()
            if (num != null) {
                item.volume == num || num in item.episodes || haystack.contains(tok)
            } else {
                haystack.contains(tok)
            }
        }
    }

    fun matchesFilter(
        item: LibraryItem,
        filter: LibraryFilter,
        pinned: Boolean,
        progress: VolumeProgress,
    ): Boolean = when (filter) {
        LibraryFilter.ALL -> true
        LibraryFilter.OFFLINE -> pinned
        LibraryFilter.IN_PROGRESS -> progress.isInProgress
        LibraryFilter.UNWATCHED -> progress.isUnwatched
    }

    fun filter(
        items: List<LibraryItem>,
        query: String,
        filter: LibraryFilter,
        isPinned: (LibraryItem) -> Boolean,
        progressOf: (LibraryItem) -> VolumeProgress,
    ): List<LibraryItem> = items.filter { item ->
        matchesFilter(item, filter, isPinned(item), progressOf(item)) && matchesQuery(item, query)
    }

    fun counts(
        items: List<LibraryItem>,
        isPinned: (LibraryItem) -> Boolean,
        progressOf: (LibraryItem) -> VolumeProgress,
    ): Map<LibraryFilter, Int> {
        val map = LinkedHashMap<LibraryFilter, Int>(LibraryFilter.values().size)
        for (f in LibraryFilter.values()) {
            map[f] = items.count { matchesFilter(it, f, isPinned(it), progressOf(it)) }
        }
        return map
    }
}

