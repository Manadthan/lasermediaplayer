package io.github.manadthan.lmpplus.session

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.manadthan.lmpplus.audio.FlacSyncEngine
import io.github.manadthan.lmpplus.audio.FlacSyncTelemetry
import io.github.manadthan.lmpplus.audio.VideoClockFilter
import android.os.SystemClock
import io.github.manadthan.lmpplus.catalog.CatalogRepository
import io.github.manadthan.lmpplus.catalog.DiscEntry
import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout
import io.github.manadthan.lmpplus.storage.EpisodeBookmarkStore
import io.github.manadthan.lmpplus.storage.MediaFolder
import io.github.manadthan.lmpplus.storage.SessionLog
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.manadthan.lmpplus.subtitles.ExternalSubtitle
import io.github.manadthan.lmpplus.video.CustomVideoProfile
import io.github.manadthan.lmpplus.video.DeinterlaceMode
import io.github.manadthan.lmpplus.video.SmpteCrop
import io.github.manadthan.lmpplus.video.VideoFilterConfig
import io.github.manadthan.lmpplus.video.VideoFilterPreset
import io.github.manadthan.lmpplus.video.VideoFilterToggles
import io.github.manadthan.lmpplus.video.VideoPrefs
import io.github.manadthan.lmpplus.subtitles.SubtitleNames
import io.github.manadthan.lmpplus.subtitles.SubtitlePrefs
import io.github.manadthan.lmpplus.subtitles.SubtitleRepository
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val TAG = "LmpPlus/Session"
/** = DvdPlayerController (v4.0.2) : on ignore les micro-Buffering libVLC (changement de cellule DVD). */
private const val BUFFERING_PAUSE_DEBOUNCE_MS = 600L
/** Trace VS : écart minimal (ms) de la position brute libVLC à la progression attendue pour être écrit. */
private const val TRACE_JUMP_MS = 40L
const val DVD_ORIGINAL_ID = "dvd_original"

/** Le lecteur vidéo vu par la session DBZ (libVLC dans Laser Media Player). */
interface DiscPlayer {
    /** Titre courant tel que libVLC le numérote (voir [PlusPlaybackController.menusNumbering]). */
    val title: Int
    val timeMs: Long
    val isPlaying: Boolean
    /** Début de chaque chapitre du titre courant, en ms dans le titre (vide si inconnu). */
    val chapterStartsMs: List<Long>
    fun setVolume(volume: Int)
    /** Ajoute et affiche un fichier de sous-titres local ; false si refusé. */
    fun addSubtitle(file: java.io.File): Boolean
    fun hideSubtitles()
    fun setSubtitleDelayMs(ms: Long)
}

data class AudioOption(val id: String, val label: String, val isExternalFlac: Boolean, val available: Boolean)

data class PlusSessionState(
    val volumeNumber: Int?,
    val episode: Int? = null,
    val inMenu: Boolean = true,
    val options: List<AudioOption> = listOf(DVD_ORIGINAL),
    val selectedId: String = DVD_ORIGINAL_ID,
    val flacActive: Boolean = false,
    val userOffsetMs: Long = 0L,
    val flacFolderSet: Boolean = false,
    /** Épisode pour les sous-titres : connu même sans FLAC (catalogue ou disposition Pony Canyon). */
    val subtitleEpisode: Int? = null,
    val subtitles: List<ExternalSubtitle> = emptyList(),
    val selectedSubtitleId: String? = null,
    val subtitleOffsetMs: Long = 0L,
    /** Vidéo (M6) : réglages actuels, et ceux de la lecture en cours (appliqués à l'ouverture du média). */
    val videoPreset: VideoFilterPreset = VideoFilterPreset.defaultFor(isDbz = true),
    val deinterlace: DeinterlaceMode = DeinterlaceMode.YADIF,
    val softwareMpeg2: Boolean = true,
    /** Aucune option vidéo : image identique à Laser Media Player (défaut). */
    val lmpVideo: Boolean = true,
    /** Shader GL : réglage enregistré (lecture suivante) et état de la lecture en cours. */
    val glShader: Boolean = false,
    val glShaderActive: Boolean = false,
    val filterToggles: VideoFilterToggles = VideoFilterToggles.ALL_ON,
    val customProfile: CustomVideoProfile = CustomVideoProfile(),
    /** FEAT-022 : écran partagé avant/après (non mémorisé : désactivé à chaque lecture). */
    val compareSplit: Boolean = false,
    /** Diagnostic : ce que la session voit (affiché dans le panneau). */
    val discLabel: String = "",
    val inCatalog: Boolean = false,
    val menusNumbering: Boolean = true,
    val libvlcTitle: Int = -1,
    val dvdTitle: Int? = null,
    val folderName: String? = null,
    val flacFound: Int = 0,
    val lastError: String? = null,
    val videoChangedSinceStart: Boolean = false,
    /** FEAT-014 : source cloud des médias auxiliaires (FLAC, sous-titres) et état de téléchargement/préchargement. */
    val cloudMediaLabel: String? = null,
    val cloudStatus: String? = null,
    val preloadingVolume: Boolean = false,
) {
    companion object {
        val DVD_ORIGINAL = AudioOption(DVD_ORIGINAL_ID, "DVD Original (JP)", isExternalFlac = false, available = true)
    }
}

/**
 * Logique DBZ d'une lecture de DVD Pony Canyon, portée de DvdPlayerController (dbz-dvd-player v4.0.2) :
 * résolution de l'épisode joué (catalogue, puis découverte des FLAC), choix de la piste (DVD original / VF /
 * JP TV), son du DVD coupé seulement pendant un épisode dont le FLAC est actif, offsets utilisateur,
 * anti-rebond des Buffering libVLC, et transmission des événements vidéo à [FlacSyncEngine] dans le même
 * ordre que l'original. Le lecteur DVD, ses menus et son cycle de vie restent ceux de Laser Media Player.
 *
 * Différences voulues avec l'original : le changement de chapitre est transmis comme un seek
 * (décision 11, via [onJump]) ; l'état « menu » est celui de Laser Media Player (titre marqué menu par libVLC).
 */
class PlusPlaybackController private constructor(
    context: Context,
    private val discLabel: String,
    private val discKey: String,
    private val discEntry: DiscEntry?,
    private val volumeNumber: Int?,
    private val isPonyCanyon: Boolean,
    /** true : titres numérotés comme le DVD (dvdnav, menus ; 0 = menus) ; false : depuis 0 (dvdread, sans menus). */
    private val menusNumbering: Boolean,
    private val player: DiscPlayer,
    private val catalogRepository: CatalogRepository,
    private val prefs: UserPrefsStore,
    private val subtitleRepository: SubtitleRepository,
    private val subtitlePrefs: SubtitlePrefs,
    private val videoPrefs: VideoPrefs,
    private val cloudMedia: CloudMediaBridge? = null,
) {
    private val appContext: Context = context.applicationContext
    /** Configuration vidéo de la lecture, figée à l'ouverture (libVLC ne change pas ces options en cours). */
    private val videoAtStart: VideoFilterConfig = videoConfig()

    /**
     * Options libVLC du média (v4.0.2 : VideoFilterConfig.toVlcMediaOptions) : désentrelacement, MPEG-2 logiciel
     * (le lecteur l'ajoute à ses propres codecs logiciels). Sans :laser-speed : Laser Media Player a son réglage.
     */
    /** Shader GL de cette lecture (M7), fixé à l'ouverture. */
    val glShaderActive: Boolean = videoPrefs.glShader

    val mediaOptions: List<String> = mediaOptionsOf(videoAtStart, videoPrefs.lmpDefaults, glShaderActive)

    /**
     * Shader GL : MPEG-2 logiciel imposé (comme v4.0.2) — libVLC dessine alors lui-même dans la surface GL, avec
     * les surbrillances des menus DVD et les sous-titres ; décodées par MediaCodec, ces incrustations exigeraient
     * une surface séparée, non alignée sur l'image du shader.
     */
    private fun mediaOptionsOf(v: VideoFilterConfig, lmp: Boolean, gl: Boolean): List<String> =
        Companion.mediaOptionsOf(v, lmp, gl)

    /** Reçoit la configuration du shader (préréglage ; réglage sûr dans les menus) : la vue GL de la lecture. */
    var filterSink: ((VideoFilterConfig) -> Unit)? = null
        set(value) { field = value; pushFilterConfig() }

    private fun pushFilterConfig() {
        val v = videoConfig().copy(compareSplit = _state.value.compareSplit)
        filterSink?.invoke(if (inMenu) v.forDvdMenu() else v)
    }

    private fun videoConfig(): VideoFilterConfig = videoPrefs.buildConfig(prefs.videoPreset)
    private val flacEngine = FlacSyncEngine(context)

    /* ---- sous-titres externes (M5) ---- */
    private var subtitleEpisode: EpisodeMapping? = null
    private var subtitleUris: Map<String, Uri> = emptyMap()
    private var cloudSubtitlesById: Map<String, ExternalSubtitle> = emptyMap()
    private var subtitleCache = mutableMapOf<String, File>()
    private var activeSubtitle: ExternalSubtitle? = null
    private var subtitleShown = false
    private val mainHandler = Handler(Looper.getMainLooper())

    /* ---- médias auxiliaires cloud (FEAT-014) ---- */
    private val cloudIo = Executors.newSingleThreadExecutor { r -> Thread(r, "LmpPlus-cloud-media").apply { isDaemon = true } }
    private val cloudScannedEpisodes = mutableSetOf<Int>()
    private val cloudDiscoveredFlacs = mutableMapOf<Int, List<ExternalAudioTrack>>()
    private val cloudDiscoveredSubs = mutableMapOf<Int, List<ExternalSubtitle>>()
    private var cloudTrackFiles: Map<String, String> = emptyMap()
    private val downloadingTracks = mutableSetOf<String>()
    private val downloadingSubs = mutableSetOf<String>()
    private val nextEpisodePreloaded = mutableSetOf<Int>()

    /* ---- marque-page d'épisode par disque ---- */
    private val bookmarkStore = EpisodeBookmarkStore(appContext)
    private var lastBookmarkSaveMs = 0L

    private var currentEpisode: EpisodeMapping? = null
    private var resolvedTrackUris: Map<String, Uri> = emptyMap()
    private var selectedTrackId: String = prefs.preferredTrackId
    private var inMenu = true
    private var closed = false

    /** Cache de l'auto-découverte FLAC par (titre, épisode) (scan SAF hors de chaque TimeChanged, cf. v4.0.2). */
    private var autoDiscoveryCache: Pair<Pair<Int, Int>, List<ExternalAudioTrack>>? = null
    /** Chapitres du titre Play All, lus une fois par titre (appel JNI hors de chaque TimeChanged). */
    private var chaptersCache: Pair<Int, List<Long>>? = null
    /** Dernière situation journalisée (titre DVD, épisode, FLAC) : une ligne par changement. */
    private var lastLogged: String? = null

    /**
     * Position vidéo filtrée avant le moteur (VideoClockFilter : TimeChanged figés / aberrants des lecteurs USB ;
     * laboratoire, documentation/SYNC-GIGUE-RP6.md). Null = désactivé (Options › Avancé). Moteur V2.1 inchangé.
     */
    private val clockFilter: VideoClockFilter? = if (prefs.videoClockFilter) VideoClockFilter() else null
    private fun resetClockFilter(seekTargetMs: Long? = null) =
        clockFilter?.reset(SystemClock.elapsedRealtime(), seekTargetMs)

    private var bufferingPausePending = false
    private val bufferingPause = Runnable {
        bufferingPausePending = false
        resetClockFilter()
        flacEngine.onVideoPlayStateChanged(false)
    }

    private val _state = MutableStateFlow(
        PlusSessionState(
            volumeNumber = volumeNumber,
            selectedId = selectedTrackId,
            flacFolderSet = prefs.flacTreeUri != null || cloudMedia?.label != null,
            videoPreset = videoAtStart.preset,
            deinterlace = videoAtStart.deinterlace,
            softwareMpeg2 = videoAtStart.softwareMpeg2,
            lmpVideo = videoPrefs.lmpDefaults,
            glShader = videoPrefs.glShader,
            glShaderActive = videoPrefs.glShader,
            filterToggles = videoPrefs.toggles,
            customProfile = videoPrefs.customProfile,
            discLabel = discLabel,
            inCatalog = discEntry != null,
            menusNumbering = menusNumbering,
            folderName = prefs.flacTreeUri?.let { MediaFolder.displayName(context, it) } ?: cloudMedia?.label,
            cloudMediaLabel = cloudMedia?.label,
        ),
    )

    init { Log.i(TAG, "options vidéo du média : $mediaOptions") }
    val state: StateFlow<PlusSessionState> = _state.asStateFlow()
    val telemetry: StateFlow<FlacSyncTelemetry> get() = flacEngine.telemetry

    private fun saveBookmark(timeMs: Long, force: Boolean = false) {
        if (inMenu || timeMs < EpisodeBookmarkStore.MIN_SAVE_MS) return
        val ep = currentEpisode ?: subtitleEpisode ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastBookmarkSaveMs < 5_000L) return
        lastBookmarkSaveMs = now
        val relTime = (timeMs - ep.titleStartMs).coerceAtLeast(0L)
        bookmarkStore.save(discKey, ep.episode, ep.dvdTitle, relTime)
        if (relTime >= EpisodeBookmarkStore.WATCHED_THRESHOLD_MS) {
            bookmarkStore.markEpisodeWatched(discKey, ep.episode)
        }
        if (discKey != discLabel && discLabel.isNotBlank()) {
            bookmarkStore.save(discLabel, ep.episode, ep.dvdTitle, relTime)
            if (relTime >= EpisodeBookmarkStore.WATCHED_THRESHOLD_MS) {
                bookmarkStore.markEpisodeWatched(discLabel, ep.episode)
            }
        }
    }

    /* ---- événements de lecture (même ordre que DvdPlayerController.onVlcEvent) ---- */

    fun onPlaying() {
        if (closed) return
        resetClockFilter()
        flacEngine.onVideoPlayStateChanged(true)
    }

    fun onPaused() {
        if (closed) return
        SessionLog.i(appContext, "lecture fermée (retour, fin ou éjection) à ${player.timeMs} ms")
        saveBookmark(player.timeMs.coerceAtLeast(0L), force = true)
        flushTimeTrace()
        resetClockFilter()
        flacEngine.onVideoPlayStateChanged(false)
    }

    fun onBuffering(percent: Float) {
        if (closed) return
        if (percent < 100f) {
            if (!bufferingPausePending) {
                bufferingPausePending = true
                mainHandler.postDelayed(bufferingPause, BUFFERING_PAUSE_DEBOUNCE_MS)
            }
        } else {
            cancelBufferingPause()
            if (player.isPlaying) { resetClockFilter(); flacEngine.onVideoPlayStateChanged(true) }
        }
    }

    fun onTime(timeMs: Long) {
        if (closed) return
        cancelBufferingPause()
        val now = SystemClock.elapsedRealtime()
        val sent = clockFilter?.filter(timeMs, now) ?: timeMs
        traceTime(now, timeMs, sent)
        flacEngine.onVideoTimeChanged(sent)
        checkEpisodeTransition(timeMs)
        saveBookmark(timeMs)
    }

    /** = refreshDvdState() de v4.0.2, sur l'état menu de Laser Media Player. */
    fun onTitle(menu: Boolean) {
        if (closed) return
        if (menu != inMenu) {
            inMenu = menu
            _state.update { it.copy(inMenu = menu) }
            resetClockFilter()
            flacEngine.onMenuStateChanged(menu)
            pushFilterConfig()
        }
        if (menu) {
            // Dans les menus japonais : toujours le son natif du DVD.
            player.setVolume(100)
            _state.update { it.copy(flacActive = false) }
            if (subtitleShown) { player.hideSubtitles(); subtitleShown = false }
        } else {
            checkEpisodeTransition(player.timeMs.coerceAtLeast(0L))
            if (!subtitleShown) applySubtitleSelection()
        }
    }

    fun onJump(timeMs: Long) {
        if (closed || inMenu) return
        resetClockFilter(seekTargetMs = timeMs)
        flacEngine.onVideoSeeked(timeMs)
    }

    fun onEnded() {
        if (closed) return
        flacEngine.onVideoPlayStateChanged(false)
    }

    /**
     * Trace allégée des positions vidéo dans sync.log : « <elapsedRealtime> VS v=<libVLC> o=<transmis> ».
     * Avant (APK 89-93, « VT ») : une ligne à chaque TimeChanged (≈ 450 lignes/s sur RP6), si bien que sync.log + .1
     * ne couvraient que ≈ 2,5 min. Maintenant : seulement les ruptures de la position brute (écart ≥ [TRACE_JUMP_MS] à la
     * progression attendue depuis l'échantillon précédent : saut, fin de gel, recul), avec l'échantillon qui précède,
     * plus un témoin par seconde. Analysé par le laboratoire (rp6-report). Écrit par paquets.
     */
    private val timeTrace = StringBuilder()
    private var timeTraceLines = 0
    private var traceLastFlushMs = 0L
    private var tracePrevT = -1L
    private var tracePrevRaw = 0L
    private var tracePrevSent = 0L
    private var tracePrevWritten = false
    private var traceLastWriteMs = 0L
    private fun traceTime(now: Long, raw: Long, sent: Long) {
        if (tracePrevT >= 0) {
            val expected = tracePrevRaw + (now - tracePrevT)
            if (kotlin.math.abs(raw - expected) >= TRACE_JUMP_MS) {
                if (!tracePrevWritten) traceLine(tracePrevT, tracePrevRaw, tracePrevSent)
                traceLine(now, raw, sent)
                tracePrevWritten = true
            } else if (now - traceLastWriteMs >= 1000L) {
                traceLine(now, raw, sent)
                tracePrevWritten = true
            } else {
                tracePrevWritten = false
            }
        } else {
            traceLine(now, raw, sent)
            tracePrevWritten = true
        }
        tracePrevT = now; tracePrevRaw = raw; tracePrevSent = sent
        if (timeTraceLines >= 40 || (timeTraceLines > 0 && now - traceLastFlushMs >= 5000L)) flushTimeTrace()
    }
    private fun traceLine(t: Long, raw: Long, sent: Long) {
        timeTrace.append(t).append(" VS v=").append(raw).append(" o=").append(sent).append('\n')
        timeTraceLines++
        traceLastWriteMs = t
    }
    private fun flushTimeTrace() {
        traceLastFlushMs = android.os.SystemClock.elapsedRealtime()
        if (timeTraceLines == 0) return
        io.github.manadthan.lmpplus.storage.DiagnosticLogs.append(appContext, io.github.manadthan.lmpplus.storage.DiagnosticLogs.SYNC_LOG,
            timeTrace.toString().trimEnd('\n'))
        timeTrace.setLength(0); timeTraceLines = 0
    }

    /** Diagnostic du filtre de position vidéo (panneau) : null si désactivé. */
    val clockFilterStats: Pair<Int, Int>? get() = clockFilter?.let { it.rejected to it.jumpsAccepted }

    fun close() {
        if (closed) return
        SessionLog.i(appContext, "lecture fermée (retour, fin ou éjection) à ${player.timeMs} ms")
        saveBookmark(player.timeMs.coerceAtLeast(0L), force = true)
        closed = true
        flushTimeTrace()
        clockFilter?.let { SessionLog.i(appContext, "filtre d'horloge vidéo : ${it.rejected} positions ignorées, ${it.jumpsAccepted} sauts acceptés") }
        cancelBufferingPause()
        cloudIo.shutdownNow()
        flacEngine.release()
    }

    /* ---- actions de l'utilisateur ---- */

    fun selectAudioTrack(trackId: String) {
        selectedTrackId = trackId
        prefs.preferredTrackId = trackId
        _state.update { it.copy(selectedId = trackId) }
        applyActiveAudioSelection()
    }

    /** Piste suivante parmi les disponibles (DVD original -> VF -> JP TV -> ...). */
    fun cycleAudioTrack() {
        val available = _state.value.options.filter { it.available }
        if (available.isEmpty()) return
        val i = available.indexOfFirst { it.id == selectedTrackId }
        selectAudioTrack(available[(i + 1) % available.size].id)
    }

    fun nudgeOffsetMs(deltaMs: Long) {
        val ep = currentEpisode ?: return
        if (selectedTrackId == DVD_ORIGINAL_ID) return
        val newOffset = _state.value.userOffsetMs + deltaMs
        prefs.saveUserOffsetMs(discKey, ep.episode, selectedTrackId, newOffset)
        _state.update { it.copy(userOffsetMs = newOffset) }
        flacEngine.setUserOffsetAdjustmentMs(newOffset)
    }

    /** Dossier des FLAC choisi par l'utilisateur (SAF, permission persistante déjà prise). */
    fun setFlacFolder(treeUri: Uri) {
        prefs.flacTreeUri = treeUri
        catalogRepository.invalidateCache()
        autoDiscoveryCache = null
        lastLogged = null
        currentEpisode = null
        _state.update { it.copy(flacFolderSet = true) }
        subtitleEpisode = null
        _state.update { it.copy(folderName = MediaFolder.displayName(appContext, treeUri), lastError = null) }
        SessionLog.i(appContext, "dossier DBZ choisi : ${_state.value.folderName}")
        if (!inMenu) checkEpisodeTransition(player.timeMs.coerceAtLeast(0L))
    }

    /** Sous-titre de l'épisode : null = aucun. Retenu pour les épisodes suivants (même langue). */
    fun selectSubtitle(subtitleId: String?) {
        val sub = _state.value.subtitles.firstOrNull { it.id == subtitleId }
        subtitlePrefs.preferredLang = sub?.let { it.lang ?: "" }
        activeSubtitle = sub
        _state.update { it.copy(selectedSubtitleId = sub?.id) }
        player.hideSubtitles()
        subtitleShown = false
        applySubtitleSelection()
    }

    /* ---- vidéo (M6) : appliquée à la prochaine lecture ---- */

    fun setVideoPreset(preset: VideoFilterPreset) { prefs.videoPreset = preset; refreshVideoState() }
    fun setFilterToggles(toggles: VideoFilterToggles) { videoPrefs.toggles = toggles; refreshVideoState() }
    fun setCustomProfile(profile: CustomVideoProfile) { videoPrefs.customProfile = profile; refreshVideoState() }
    fun setDeinterlace(mode: DeinterlaceMode) { videoPrefs.deinterlace = mode; videoPrefs.lmpDefaults = false; refreshVideoState() }
    fun setSoftwareMpeg2(on: Boolean) { videoPrefs.softwareMpeg2 = on; videoPrefs.lmpDefaults = false; refreshVideoState() }
    /** Revient à l'image de Laser Media Player : aucune option vidéo DBZ. */
    fun useLmpVideo() { videoPrefs.lmpDefaults = true; refreshVideoState() }
    fun setGlShader(on: Boolean) { videoPrefs.glShader = on; refreshVideoState() }
    /** FEAT-022 : écran partagé avant/après, appliqué à chaud, non mémorisé. */
    fun setCompareSplit(on: Boolean) { _state.update { it.copy(compareSplit = on) }; pushFilterConfig() }

    private fun refreshVideoState() {
        val v = videoConfig()
        _state.update {
            it.copy(videoPreset = v.preset, deinterlace = v.deinterlace, softwareMpeg2 = v.softwareMpeg2,
                    lmpVideo = videoPrefs.lmpDefaults, glShader = videoPrefs.glShader,
                    filterToggles = videoPrefs.toggles, customProfile = videoPrefs.customProfile,
                    videoChangedSinceStart = mediaOptionsOf(v, videoPrefs.lmpDefaults, videoPrefs.glShader) != mediaOptions ||
                        videoPrefs.glShader != glShaderActive)
        }
        // Préréglage, profil personnalisé et interrupteurs : appliqués à chaud par le shader s'il est actif.
        pushFilterConfig()
    }

    fun nudgeSubtitleOffsetMs(deltaMs: Long) {
        val ep = subtitleEpisode ?: return
        val sub = activeSubtitle ?: return
        val newOffset = _state.value.subtitleOffsetMs + deltaMs
        subtitlePrefs.saveOffsetMs(discKey, ep.episode, sub.id, newOffset)
        _state.update { it.copy(subtitleOffsetMs = newOffset) }
        player.setSubtitleDelayMs(SubtitleNames.delayMs(ep, newOffset))
    }

    /** FEAT-014 (Q5) — précharge dans le cache disque local les FLAC de tous les épisodes du volume courant. */
    fun preloadVolumeFlacs() {
        val bridge = cloudMedia ?: return
        if (bridge.label == null || closed || _state.value.preloadingVolume) return
        val vol = volumeNumber
        val episodes = discEntry?.episodes?.map { it.episode }?.distinct()?.sorted()?.takeIf { it.isNotEmpty() }
            ?: if (isPonyCanyon && vol != null) (3..8).mapNotNull { PonyCanyonLayout.episodeNumber(vol, it) } else emptyList()
        if (episodes.isEmpty()) return
        val label = if (vol != null) "Vol. $vol" else discEntry?.title?.takeIf { it.isNotBlank() } ?: discLabel
        _state.update { it.copy(preloadingVolume = true, cloudStatus = "Préchargement $label (0/${episodes.size})…", lastError = null) }
        cloudIo.execute {
            try {
                val count = bridge.preloadEpisodes(episodes) { done, total ->
                    mainHandler.post {
                        if (!closed) _state.update { it.copy(cloudStatus = "Préchargement $label ($done/$total)…") }
                    }
                }
                mainHandler.post {
                    if (closed) return@post
                    _state.update { it.copy(preloadingVolume = false, cloudStatus = "$label préchargé ($count FLAC)") }
                    SessionLog.i(appContext, "préchargement cloud $label : $count FLAC prêts")
                    if (!inMenu) applyActiveAudioSelection()
                }
            } catch (e: Exception) {
                mainHandler.post {
                    if (closed) return@post
                    SessionLog.e(appContext, "préchargement cloud Vol. $vol", e)
                    _state.update { it.copy(preloadingVolume = false, cloudStatus = null, lastError = "Préchargement : ${e.message}") }
                }
            }
        }
    }

    /** FEAT-014 — lance une découverte cloud unique (hors fil principal) pour [episode]. */
    private fun scheduleCloudDiscovery(episode: Int) {
        val bridge = cloudMedia ?: return
        if (bridge.label == null || closed || !cloudScannedEpisodes.add(episode)) return
        cloudIo.execute {
            val flacs = runCatching { bridge.discoverFlacs(episode) }
            val subs = runCatching { bridge.discoverSubtitles(episode) }
            mainHandler.post {
                if (closed) return@post
                val err = flacs.exceptionOrNull() ?: subs.exceptionOrNull()
                if (err != null) {
                    SessionLog.e(appContext, "découverte cloud épisode $episode", err)
                    _state.update { it.copy(lastError = "Cloud : ${err.message}") }
                }
                val foundFlacs = flacs.getOrDefault(emptyList())
                val foundSubs = subs.getOrDefault(emptyList())
                cloudDiscoveredFlacs[episode] = foundFlacs
                cloudDiscoveredSubs[episode] = foundSubs
                if (autoDiscoveryCache?.first?.second == episode) autoDiscoveryCache = null
                if (!inMenu) {
                    if (subtitleEpisode?.episode == episode && foundSubs.isNotEmpty()) {
                        refreshSubtitlesForCurrentEpisode()
                    }
                    if (foundFlacs.isNotEmpty()) {
                        val dvdTitle = dvdTitle()
                        if (dvdTitle != null) {
                            val resolved = resolveWithTracks(dvdTitle, player.timeMs.coerceAtLeast(0L))
                            if (resolved?.episode == episode) {
                                currentEpisode = resolved
                                refreshAvailableTracksForCurrentEpisode()
                                applyActiveAudioSelection()
                                logSituation(dvdTitle)
                            }
                        }
                    }
                }
            }
        }
    }

    /* ---- sous-titres : épisode, choix, affichage ---- */

    /** Épisode du titre pour les sous-titres, indépendamment des FLAC (catalogue, puis disposition Pony Canyon). */
    private fun checkSubtitleEpisode(dvdTitle: Int, timeMs: Long) {
        val ep = episodeAt(dvdTitle, timeMs)
        if (ep?.episode == subtitleEpisode?.episode && ep?.dvdTitle == subtitleEpisode?.dvdTitle) return
        subtitleEpisode = ep
        if (subtitleShown) { player.hideSubtitles(); subtitleShown = false }
        if (ep != null) scheduleCloudDiscovery(ep.episode)
        refreshSubtitlesForCurrentEpisode()
    }

    private fun refreshSubtitlesForCurrentEpisode() {
        val ep = subtitleEpisode
        val localFound = ep?.let { subtitleRepository.discover(prefs.flacTreeUri, it.episode) }.orEmpty()
        subtitleUris = localFound.associate { it.first.id to it.second }
        val localIds = subtitleUris.keys
        val cloudFound = ep?.let { cloudDiscoveredSubs[it.episode] }.orEmpty().filter { it.id !in localIds }
        cloudSubtitlesById = cloudFound.associateBy { it.id }
        val subs = (localFound.map { it.first } + cloudFound)
            .sortedWith(compareBy({ if (it.lang == "fr") 0 else 1 }, { it.id }))
        // Même langue qu'avant (choix de l'utilisateur, ou dernier choix enregistré), sinon rien.
        val wanted = activeSubtitle ?: subtitlePrefs.preferredLang?.let { lang ->
            subs.firstOrNull { (it.lang ?: "") == lang } ?: return@let null
        }
        activeSubtitle = if (activeSubtitle != null) SubtitleNames.pickLike(activeSubtitle, subs) else wanted
        Log.i(TAG, "sous-titres épisode ${ep?.episode} : ${subs.size} fichier(s), choisi ${activeSubtitle?.id}")
        _state.update { it.copy(subtitleEpisode = ep?.episode, subtitles = subs, selectedSubtitleId = activeSubtitle?.id) }
        applySubtitleSelection()
    }

    private fun applySubtitleSelection() {
        val ep = subtitleEpisode
        val sub = activeSubtitle
        if (inMenu || ep == null || sub == null) {
            _state.update { it.copy(subtitleOffsetMs = 0L) }
            return
        }
        val cached = subtitleCache[sub.id]
        val file = cached ?: subtitleUris[sub.id]?.let { uri ->
            subtitleRepository.localCopy(sub, uri)?.also { subtitleCache[sub.id] = it }
        }
        if (file == null) {
            val cloudSub = cloudSubtitlesById[sub.id]
            val bridge = cloudMedia
            if (cloudSub != null && bridge != null && downloadingSubs.add(sub.id)) {
                cloudIo.execute {
                    val downloaded = runCatching { bridge.fetchSubtitle(cloudSub) }
                    mainHandler.post {
                        downloadingSubs.remove(sub.id)
                        if (closed) return@post
                        downloaded.getOrNull()?.let { f ->
                            subtitleCache[sub.id] = f
                            if (!inMenu && activeSubtitle?.id == sub.id && subtitleEpisode?.episode == ep.episode) {
                                applySubtitleSelection()
                            }
                        } ?: downloaded.exceptionOrNull()?.let { e ->
                            SessionLog.e(appContext, "sous-titre cloud ${sub.id}", e)
                        }
                    }
                }
            }
            return
        }
        val offset = subtitlePrefs.offsetMs(discKey, ep.episode, sub.id)
        player.setSubtitleDelayMs(SubtitleNames.delayMs(ep, offset))
        subtitleShown = player.addSubtitle(file)
        _state.update { it.copy(subtitleOffsetMs = offset) }
        Log.i(TAG, "sous-titre ${sub.id} affiché=$subtitleShown délai=${SubtitleNames.delayMs(ep, offset)} ms")
    }

    /* ---- épisode et piste (portés de v4.0.2) ---- */

    /** Numéro de titre DVD (depuis 1) du titre courant, ou null (menus, inconnu). */
    private fun dvdTitle(): Int? {
        val t = player.title
        return (if (menusNumbering) t else t + 1).takeIf { t >= 0 && it > 0 }
    }

    private fun checkEpisodeTransition(timeMs: Long) {
        if (inMenu) return
        val raw = player.title
        val dvdTitle = dvdTitle()
        if (raw != _state.value.libvlcTitle || dvdTitle != _state.value.dvdTitle) {
            _state.update { it.copy(libvlcTitle = raw, dvdTitle = dvdTitle) }
            SessionLog.i(appContext, "titre libVLC $raw -> titre DVD $dvdTitle (numérotation ${if (menusNumbering) "menus/dvdnav" else "sans menus/dvdread"})")
        }
        dvdTitle ?: return
        // Une erreur (dossier SAF illisible...) ne doit pas faire disparaître la session : elle est journalisée et affichée.
        try {
            checkSubtitleEpisode(dvdTitle, timeMs)
            val resolved = resolveWithTracks(dvdTitle, timeMs)
            if (resolved?.episode != currentEpisode?.episode || resolved?.dvdTitle != currentEpisode?.dvdTitle ||
                resolved?.titleStartMs != currentEpisode?.titleStartMs) {
                currentEpisode = resolved
                refreshAvailableTracksForCurrentEpisode()
                applyActiveAudioSelection()
            }
            logSituation(dvdTitle)
        } catch (e: Exception) {
            SessionLog.e(appContext, "épisode du titre $dvdTitle", e)
            _state.update { it.copy(lastError = "${e.javaClass.simpleName}: ${e.message}") }
        }
    }

    /** Une ligne de journal (et le résumé des options) à chaque changement de titre, d'épisode ou de FLAC trouvés. */
    private fun logSituation(dvdTitle: Int) {
        val s = _state.value
        val episode = currentEpisode?.episode ?: s.subtitleEpisode
        val where = when {
            isPonyCanyon && dvdTitle == PonyCanyonLayout.PLAY_ALL_TITLE -> " (Play All, épisode à ${(currentEpisode?.titleStartMs ?: 0L) / 1000} s du titre, " +
                "${chaptersCache?.second?.size ?: 0} chapitres)"
            isPonyCanyon && dvdTitle == PonyCanyonLayout.MARATHON_TITLE -> " (Marathon sans OP/ED : non pris en charge, lancer l'épisode seul)"
            else -> ""
        }
        val summary = "$discLabel (vol. ${volumeNumber ?: "?"}) · titre DVD $dvdTitle$where · épisode " +
            "${episode ?: "non identifié"} · FLAC trouvés : ${resolvedTrackUris.size + cloudTrackFiles.size} · " +
            "sous-titres : ${s.subtitles.size} · dossier : ${s.folderName ?: "aucun"}"
        if (summary == lastLogged) return
        lastLogged = summary
        SessionLog.i(appContext, summary)
        SessionLog.saveSummary(appContext, summary)
    }

    /** Chapitres du titre courant (Play All), relus quand le titre change ou tant qu'ils sont inconnus. */
    private fun chapterStarts(dvdTitle: Int): List<Long> {
        chaptersCache?.let { (title, starts) -> if (title == dvdTitle && starts.isNotEmpty()) return starts }
        val starts = player.chapterStartsMs
        chaptersCache = dvdTitle to starts
        return starts
    }

    /**
     * Épisode (sans pistes) au point [timeMs] du titre [dvdTitle] : catalogue, sinon disposition Pony Canyon
     * (uniquement si [isPonyCanyon]), sinon repli générique « 1 titre = 1 épisode » si le catalogue ne liste aucun
     * épisode explicitement.
     */
    private fun episodeAt(dvdTitle: Int, timeMs: Long): EpisodeMapping? {
        discEntry?.resolveEpisode(dvdTitle, timeMs)?.let { return it }
        if (!isPonyCanyon) {
            return if (discEntry != null && discEntry.episodes.isEmpty() && dvdTitle >= 1) {
                EpisodeMapping(episode = dvdTitle, dvdTitle = dvdTitle)
            } else null
        }
        val volume = discEntry?.volumeNumber ?: volumeNumber ?: return null
        if (dvdTitle == PonyCanyonLayout.PLAY_ALL_TITLE) {
            return PonyCanyonLayout.playAllEpisode(volume, chapterStarts(dvdTitle), timeMs)
        }
        return PonyCanyonLayout.episodeNumber(volume, dvdTitle)?.let { EpisodeMapping(episode = it, dvdTitle = dvdTitle) }
    }

    /**
     * [episodeAt] avec ses pistes FLAC : catalogue, complété par le dossier local puis le cloud (FEAT-014) pour les types
     * de piste que le catalogue ne déclare pas (ex. JP TV absente des catalogues des Vol. 21 et 42).
     */
    private fun resolveWithTracks(dvdTitle: Int, timeMs: Long): EpisodeMapping? {
        val ep = episodeAt(dvdTitle, timeMs) ?: return null
        scheduleCloudDiscovery(ep.episode)
        val key = dvdTitle to ep.episode
        autoDiscoveryCache?.let { (k, tracks) -> if (k == key) return ep.copy(externalAudioTracks = tracks).takeIf { tracks.isNotEmpty() } }
        // Play All : mêmes pistes (et décalages calibrés) que l'épisode seul du catalogue.
        val catalogTracks = ep.externalAudioTracks.ifEmpty {
            discEntry?.episodes?.firstOrNull { it.episode == ep.episode && it.externalAudioTracks.isNotEmpty() }
                ?.externalAudioTracks.orEmpty()
        }
        val tracks = CatalogRepository.mergeTracks(
            catalog = catalogTracks,
            local = catalogRepository.discoverTracksForEpisode(prefs.flacTreeUri, ep.episode),
            cloud = cloudDiscoveredFlacs[ep.episode].orEmpty(),
        )
        if (tracks.size > catalogTracks.size && catalogTracks.isNotEmpty()) {
            SessionLog.i(appContext, "ép. ${ep.episode} : piste(s) hors catalogue ajoutée(s) : " +
                tracks.drop(catalogTracks.size).joinToString { it.id })
        }
        autoDiscoveryCache = key to tracks
        return ep.copy(externalAudioTracks = tracks).takeIf { tracks.isNotEmpty() }
    }

    private fun refreshAvailableTracksForCurrentEpisode() {
        val ep = currentEpisode
        val uriMap = mutableMapOf<String, Uri>()
        val cloudMap = mutableMapOf<String, String>()
        val options = mutableListOf(PlusSessionState.DVD_ORIGINAL)
        // Nom du catalogue d'abord ; s'il manque dans le dossier (autre source / équipe de synchro que celle du
        // catalogue, ex. « DBZ 104 - Ishikawa - … - Team Mirolo.flac »), fichier de même type trouvé par n° d'épisode,
        // avec le décalage du catalogue. Repli sur le cloud (FEAT-014) si absent en local.
        val discovered by lazy {
            ep?.let { catalogRepository.discoverTracksForEpisode(prefs.flacTreeUri, it.episode) }.orEmpty()
        }
        val cloudFound = ep?.let { cloudDiscoveredFlacs[it.episode] }.orEmpty()
        ep?.externalAudioTracks?.forEach { track ->
            val resolvedUri = catalogRepository.resolveFlacUri(prefs.flacTreeUri, track.audioFile)
                ?: discovered.firstOrNull { it.id == track.id }?.let { found ->
                    catalogRepository.resolveFlacUri(prefs.flacTreeUri, found.audioFile)?.also {
                        SessionLog.i(appContext, "piste ${track.id} : « ${track.audioFile} » absent, « ${found.audioFile} » utilisé")
                    }
                }
            if (resolvedUri != null) {
                uriMap[track.id] = resolvedUri
            } else {
                val cloudMatch = cloudFound.firstOrNull { it.audioFile.equals(track.audioFile, ignoreCase = true) }
                    ?: cloudFound.firstOrNull { it.id == track.id }
                if (cloudMatch != null) cloudMap[track.id] = cloudMatch.audioFile
            }
            options += AudioOption(
                track.id,
                track.label,
                isExternalFlac = true,
                available = resolvedUri != null || cloudMap.containsKey(track.id),
            )
        }
        resolvedTrackUris = uriMap
        cloudTrackFiles = cloudMap
        _state.update { it.copy(episode = ep?.episode, options = options, flacFound = uriMap.size + cloudMap.size) }
    }

    private fun applyActiveAudioSelection() {
        if (inMenu) {
            player.setVolume(100)
            return
        }
        val ep = currentEpisode
        val track = ep?.externalAudioTracks?.firstOrNull { it.id == selectedTrackId }
        val localUri = track?.let { resolvedTrackUris[it.id] }
        val uri: Uri? = localUri ?: run {
            val cloudFile = track?.let { cloudTrackFiles[it.id] }
            val bridge = cloudMedia
            if (ep != null && track != null && cloudFile != null && bridge != null) {
                val cached = bridge.cachedFlac(cloudFile)
                if (cached != null) {
                    Uri.fromFile(cached)
                } else {
                    // FEAT-014 (Q3) : téléchargement complet en arrière-plan ; le son du DVD continue jusqu'à la bascule.
                    val dlKey = "${ep.episode}|${track.id}"
                    if (downloadingTracks.add(dlKey)) {
                        _state.update { it.copy(cloudStatus = "Téléchargement FLAC (${track.label})…", lastError = null) }
                        cloudIo.execute {
                            val result = runCatching { bridge.fetchFlac(cloudFile) }
                            mainHandler.post {
                                downloadingTracks.remove(dlKey)
                                if (closed) return@post
                                result.onSuccess {
                                    _state.update { it.copy(cloudStatus = null) }
                                    SessionLog.i(appContext, "FLAC cloud prêt : ${track.id} (ép. ${ep.episode})")
                                    if (!inMenu && currentEpisode?.episode == ep.episode && selectedTrackId == track.id) {
                                        applyActiveAudioSelection()
                                    }
                                }.onFailure { e ->
                                    SessionLog.e(appContext, "téléchargement FLAC cloud ${track.id}", e)
                                    _state.update { it.copy(cloudStatus = null, lastError = "FLAC cloud : ${e.message}") }
                                }
                            }
                        }
                    }
                    null
                }
            } else null
        }
        if (selectedTrackId == DVD_ORIGINAL_ID || ep == null || track == null || uri == null) {
            flacEngine.useDvdOriginal()
            player.setVolume(100)
            _state.update { it.copy(userOffsetMs = 0L, flacActive = false) }
            return
        }
        // Coupe le son natif du DVD en conservant son flux audio (horloge de libVLC inchangée).
        player.setVolume(0)
        val savedOffset = prefs.getUserOffsetMs(discKey, ep.episode, track.id)
        _state.update { it.copy(userOffsetMs = savedOffset, flacActive = true) }
        flacEngine.loadExternalTrack(episode = ep, track = track, uri = uri, userOffsetAdjustmentMs = savedOffset)
        scheduleNextEpisodePreload(ep.episode)
    }

    /** Préchargement silencieux en arrière-plan du FLAC de l'épisode suivant (n+1) sur le même volume. */
    private fun scheduleNextEpisodePreload(currentEpisodeNumber: Int) {
        val bridge = cloudMedia ?: return
        if (bridge.label == null || closed) return
        val next = currentEpisodeNumber + 1
        val onVolume = discEntry?.episodes?.any { it.episode == next } == true ||
            (isPonyCanyon && volumeNumber?.let { vol -> (3..8).mapNotNull { PonyCanyonLayout.episodeNumber(vol, it) }.contains(next) } == true)
        if (!onVolume || !nextEpisodePreloaded.add(next)) return
        cloudIo.execute {
            runCatching {
                val count = bridge.preloadEpisodes(listOf(next)) { _, _ -> }
                if (count > 0 && !closed) {
                    SessionLog.i(appContext, "préchargement silencieux ép. $next : $count FLAC prêt(s)")
                }
            }
        }
    }

    private fun cancelBufferingPause() {
        bufferingPausePending = false
        mainHandler.removeCallbacks(bufferingPause)
    }

    companion object {
        /**
         * Options libVLC d'une lecture (logique pure, testée) : réglages vidéo DBZ sauf « comme Laser Media Player »,
         * MPEG-2 logiciel imposé par le shader, et FEAT-027 : rognage SMPTE par libVLC quand le shader ne le fait pas.
         */
        internal fun mediaOptionsOf(v: VideoFilterConfig, lmp: Boolean, gl: Boolean): List<String> {
            val base = if (lmp) emptyList() else v.toVlcMediaOptions(limitDriveSpeed2x = false)
            val withGl = if (gl && base.none { it.startsWith(":mediacodec-exclude=") && "mpgv" in it }) base + ":mediacodec-exclude=mpgv" else base
            return withGl + listOfNotNull(SmpteCrop.vlcMediaOption(v.smpteCrop, gl))
        }

        /**
         * La session Avancé d'un DVD, ou null s'il n'est décrit par aucun catalogue (local, cloud, hors-ligne ou
         * embarqué) et n'évoque pas un DVD DBZ Pony Canyon.
         */
        fun open(
            context: Context,
            discLabel: String,
            discId: String?,
            menusNumbering: Boolean,
            player: DiscPlayer,
            cloudMedia: CloudMediaBridge? = null,
        ): PlusPlaybackController? {
            val prefs = UserPrefsStore(context)
            val repo = CatalogRepository(context)
            val extraCatalogs = runCatching { cloudMedia?.loadCatalogs().orEmpty() }.getOrDefault(emptyList())
            // Catalogues locaux + cloud/hors-ligne + embarqué (un fichier illisible est ignoré sans tout bloquer).
            val catalog = try { repo.loadCatalog(prefs.flacTreeUri, extraCatalogs) } catch (e: Exception) {
                SessionLog.e(context, "catalogue du dossier illisible, catalogue embarqué utilisé", e)
                repo.invalidateCache(); repo.loadCatalog(null, extraCatalogs)
            }
            if (repo.lastErrors.isNotEmpty()) {
                repo.lastErrors.forEach { SessionLog.i(context, "catalogue ignoré : $it") }
            }
            val volume = CatalogDiscMatch.labelVolume(discLabel)
            val match = CatalogDiscMatch.find(catalog, discLabel, discId)
            if (match == null) {
                SessionLog.i(context, "disque non reconnu dans les catalogues : label=$discLabel discId=$discId volume=$volume")
                SessionLog.saveSummary(context, "Dernier disque non reconnu (Avancé) : « $discLabel » (volume lu : ${volume ?: "aucun"})")
                return null
            }
            val entry = match.entry
            SessionLog.i(context, "DVD reconnu : label=$discLabel discId=$discId volume=${match.volume} " +
                              "layout=${if (match.isPonyCanyon) "pony_canyon" else "generic"} " +
                              "catalogue=${entry != null} menus=$menusNumbering dossier=${prefs.flacTreeUri != null} " +
                              "cloud=${cloudMedia?.label != null} filtreHorloge=${prefs.videoClockFilter}")
            io.github.manadthan.lmpplus.storage.DiagnosticLogs.markSession(context,
                "version=${io.github.manadthan.lmpplus.storage.DiagnosticLogs.versionName(context)} disque=$discLabel " +
                    "volume=${match.volume} filtreHorloge=${prefs.videoClockFilter}")
            // = discStorageKey() de v4.0.2 (disque physique) : offsets utilisateur par disque.
            val key = discId ?: discLabel
            val controller = PlusPlaybackController(
                context.applicationContext,
                discLabel,
                key,
                entry,
                match.volume,
                match.isPonyCanyon,
                menusNumbering,
                player,
                repo,
                prefs,
                SubtitleRepository(context.applicationContext),
                SubtitlePrefs(context.applicationContext),
                VideoPrefs(context.applicationContext),
                cloudMedia,
            )
            if (repo.lastErrors.isNotEmpty()) {
                controller._state.update { it.copy(lastError = "Catalogue ignoré : ${repo.lastErrors.first()}") }
            }
            return controller
        }
    }
}
