package io.github.manadthan.lmplight

import android.content.Context
import android.content.SharedPreferences
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.manadthan.lmplight.core.CachedListing
import io.github.manadthan.lmplight.core.CdDisc
import io.github.manadthan.lmplight.core.DvdAudioTrack
import io.github.manadthan.lmplight.core.DvdSpuTrack
import io.github.manadthan.lmplight.core.EpisodeChapters
import io.github.manadthan.lmplight.core.EpisodeRef
import io.github.manadthan.lmplight.core.EpisodeTrack
import io.github.manadthan.lmplight.core.FlacFile
import io.github.manadthan.lmplight.core.KeyValueStore
import io.github.manadthan.lmplight.core.SubtitleTrack
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudMediaCache

/**
 * FEAT-030d S1 / S4 / FEAT-097 S2 — ce qui reste en mémoire tant que le processus vit : la liste des ISO
 * (bibliothèque affichée sans attendre Drive), les caches de fichiers auxiliaires par dossier, les médias du dossier
 * des FLAC (relus après 60 s).
 */
object LibraryMemory {
    var media: FolderMedia? = null
    val caches = HashMap<String, CloudMediaCache>()
    /** FEAT-030d corrections 2 et 3 : contenu des dossiers (mémoire + disque), relectures en cours. */
    val listings = HashMap<String, CachedListing>()
    val refreshing: MutableSet<CachedListing> = java.util.Collections.synchronizedSet(HashSet())
    /** FEAT-061 : CD du dossier, montrés tout de suite au retour sur l'accueil. */
    var cds: List<CdDisc> = emptyList()
    var cdLoad = 0

    fun clear() {
        media = null
        cds = emptyList()
        cdLoad++
        caches.values.forEach { it.invalidateList() }
        listings.values.forEach { it.expire() }
    }
}

/**
 * FEAT-030b / 030d — catalogues fusionnés et FLAC du dossier des FLAC ([files] : la liste lue), sous-titres du leur
 * (FEAT-057 ; [subtitleFiles] : sa liste, [subtitlesError] : pourquoi elle n'a pas pu être lue).
 */
class FolderMedia(
    val catalog: DvdCatalog,
    val flacs: List<FlacFile>,
    val subtitles: List<CloudFile>,
    val files: List<CloudFile>,
    val folderId: String,
    val subtitleFiles: List<CloudFile> = files,
    val subtitlesError: Throwable? = null,
)

/** FEAT-030b / 030d / 037 — l'épisode en cours : reprise, pistes, sous-titres SRT et VOBSUB DVD. */
class Playing(
    val ref: EpisodeRef,
    val tracks: List<EpisodeTrack>,
    val subtitleFiles: Map<String, CloudFile>,
    val dvdSpuTracks: List<DvdSpuTrack> = emptyList(),
) {
    var chapters: EpisodeChapters? = null
    val failed = HashSet<String>()
    var lastSave = 0L
    var subtitleLang: String? = null
    var activeVobSub: DvdSpuTrack? = null
    val loaded = HashMap<String, SubtitleTrack>()
    val failedSubs = HashSet<String>()

    /** FEAT-056 : film avec une VF FLAC. */
    val isFilm: Boolean get() = tracks.any { it.film }

    /** Pistes du DVD proposées à côté des FLAC d'un film ou d'un épisode (FEAT-058) ; vide sans FLAC, sauf disque US (FEAT-062 : langue gardée). */
    fun dvdChoices(p: EpisodePlayer?): List<DvdAudioTrack> =
        if (tracks.isNotEmpty() || ref.us != null) p?.dvdAudioTracks.orEmpty() else emptyList()
}

/** Préférences Android vues comme [KeyValueStore] (points de reprise). */
class PrefsStore(private val p: SharedPreferences) : KeyValueStore {
    override fun get(key: String): String? = p.getString(key, null)
    override fun put(key: String, value: String) { p.edit().putString(key, value).apply() }
    override fun remove(key: String) { p.edit().remove(key).apply() }
    override fun keys(): Set<String> = p.all.keys.toSet()
}

/** Cadre au rapport largeur / hauteur contraint (4:3 par défaut, adaptable 16:9). */
class AspectFrame(context: Context, initialRatio: Float) : FrameLayout(context) {
    var ratio: Float = initialRatio
        set(value) {
            if (value != field && value in 0.5f..3.0f) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val (tw, th) = if (w > h * ratio) (h * ratio).toInt() to h else w to (w / ratio).toInt()
        super.onMeasure(MeasureSpec.makeMeasureSpec(tw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(th, MeasureSpec.EXACTLY))
    }
}

/** FEAT-097 S3 — ViewHolder typé pour les cartes d'épisodes (remplace les accès fragiles par `getChildAt`). */
class EpisodeCardHolder(
    val title: TextView,
    val badgeRow: LinearLayout,
    val progress: ThinProgressBar,
)
