package io.github.manadthan.lmplight

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import io.github.manadthan.lmplight.core.EpisodeBadges
import io.github.manadthan.lmplight.core.GestureAction
import io.github.manadthan.lmplight.core.LastPlayed
import io.github.manadthan.lmplight.core.LastPlayedStore
import io.github.manadthan.lmplight.core.LightPalette
import io.github.manadthan.lmplight.core.BackCover
import io.github.manadthan.lmplight.core.BoxImage
import io.github.manadthan.lmplight.core.PlayerGestureEngine
import io.github.manadthan.lmplight.core.AfterEpisode
import io.github.manadthan.lmplight.core.AspectMode
import io.github.manadthan.lmplight.core.CachedListing
import io.github.manadthan.lmplight.core.DiscIndexCache
import io.github.manadthan.lmplight.core.DiskText
import io.github.manadthan.lmplight.core.DriveTree
import io.github.manadthan.lmplight.core.FolderListing
import io.github.manadthan.lmplight.core.DecoderRule
import io.github.manadthan.lmplight.core.DownloadCancelledException
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmplight.core.DriveFolder
import io.github.manadthan.lmplight.core.DriveRangeFetcher
import io.github.manadthan.lmplight.core.EpisodeChapters
import io.github.manadthan.lmplight.core.BoxCd
import io.github.manadthan.lmplight.core.BoxSet
import io.github.manadthan.lmplight.core.BoxShelf
import io.github.manadthan.lmplight.core.BoxStore
import io.github.manadthan.lmplight.core.CdEntry
import io.github.manadthan.lmplight.core.CdShelf
import io.github.manadthan.lmplight.core.CoverIds
import io.github.manadthan.lmplight.core.ShelfEntry
import io.github.manadthan.lmplight.core.entries
import io.github.manadthan.lmplight.core.CdDisc
import io.github.manadthan.lmplight.core.CdImage
import io.github.manadthan.lmplight.core.CdLibrary
import io.github.manadthan.lmplight.core.CdResumeStore
import io.github.manadthan.lmplight.core.HomeSort
import io.github.manadthan.lmplight.core.HomeView
import io.github.manadthan.lmplight.core.EpisodeRef
import io.github.manadthan.lmplight.core.EpisodeRow
import io.github.manadthan.lmplight.core.EpisodeRows
import io.github.manadthan.lmplight.core.EpisodeSubtitles
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.EpisodeTrack
import io.github.manadthan.lmplight.core.EpisodeTracks
import io.github.manadthan.lmplight.core.FilmAudio
import io.github.manadthan.lmplight.core.FilmTracks
import io.github.manadthan.lmplight.core.OfflineFiles
import io.github.manadthan.lmplight.core.FileRangeFetcher
import io.github.manadthan.lmplight.core.FlacFile
import io.github.manadthan.lmplight.core.Anime4kLevel
import io.github.manadthan.lmplight.core.ImageProfile
import io.github.manadthan.lmplight.core.InsufficientSpaceException
import io.github.manadthan.lmplight.core.JumpKind
import io.github.manadthan.lmplight.core.Jumps
import io.github.manadthan.lmplight.core.KaiProgress
import io.github.manadthan.lmplight.core.KeyValueStore
import io.github.manadthan.lmplight.core.KnownDisc
import io.github.manadthan.lmplight.core.LightCatalog
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.LightLibrary
import io.github.manadthan.lmplight.core.LightOfflineStore
import io.github.manadthan.lmplight.core.LightProgressBridge
import io.github.manadthan.lmplight.core.LightSettings
import io.github.manadthan.lmplight.core.MediaKeyAction
import io.github.manadthan.lmplight.core.MediaKeyMapper
import io.github.manadthan.lmplight.core.NextEpisode
import io.github.manadthan.lmplight.core.PinnedVolume
import io.github.manadthan.lmplight.core.PlaybackSpeed
import io.github.manadthan.lmplight.core.ResumePoint
import io.github.manadthan.lmplight.core.ResumeStore
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.Series
import io.github.manadthan.lmplight.core.SeriesDisc
import io.github.manadthan.lmplight.core.SeriesShelf
import io.github.manadthan.lmplight.core.SeriesStore
import io.github.manadthan.lmplight.core.DiscNaming
import io.github.manadthan.lmplight.core.ResumeShelf
import io.github.manadthan.lmplight.core.only
import io.github.manadthan.lmplight.core.preview
import io.github.manadthan.lmplight.core.SequenceInfo
import io.github.manadthan.lmplight.core.SkipSegmentRule
import io.github.manadthan.lmplight.core.SleepTimerOption
import io.github.manadthan.lmplight.core.SleepTimerState
import io.github.manadthan.lmplight.core.SrtParser
import io.github.manadthan.lmplight.core.SubtitleSize
import io.github.manadthan.lmplight.core.SubtitleTrack
import io.github.manadthan.lmplight.core.DvdSpuDecoder
import io.github.manadthan.lmplight.core.VideoDecoderChoice
import io.github.manadthan.lmplight.core.TvKeyAction
import io.github.manadthan.lmplight.core.TvPlayerKeys
import io.github.manadthan.lmplight.core.TvPlayerState
import io.github.manadthan.lmplight.core.VideoDecoderRule
import io.github.manadthan.lmplight.core.VolumeProgress
import io.github.manadthan.lmplight.core.WatchedStore
import io.github.manadthan.lmplight.dvdnav.BlockCachedReader
import io.github.manadthan.lmplight.dvdnav.DvdMenuSession
import io.github.manadthan.lmplight.dvdnav.MenuAc3Audio
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.cd.CdAlbum
import io.github.manadthan.lmpplus.progress.DriveProgressRemote
import io.github.manadthan.lmpplus.progress.ProgressSync
import io.github.manadthan.lmpplus.stream.ByteSource
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.FileByteSource
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * FEAT-030a — LMP Light : connexion Google, choix du dossier Drive, ISO, épisodes, lecture vidéo plein écran ; écran
 * « Décodeurs » et export des journaux.
 * FEAT-030b — son FLAC maître : pistes de l'épisode, barre de lecture, points de reprise par épisode.
 * FEAT-030d — bibliothèque (accueil) : grille des volumes à jaquettes ; liste des épisodes avec pistes, sous-titres,
 * « Reprise », « Vu » ; sous-titres FR / EN / JA pendant la lecture ; enchaînement de l'épisode suivant ; réglages.
 * Retour : lecture → épisodes → bibliothèque → sortie ; réglages → bibliothèque.
 * Interface en vues Android simples (pas de Compose, pas d'AppCompat) : APK léger.
 */
@UnstableApi
class MainActivity : Activity() {
    private enum class Screen { FOLDERS, LIBRARY, SERIES_EDIT, SETTINGS, EPISODES, EPISODE_MENU, DVD_MENU, PLAYER, DECODERS, CD }
    /** Dossier choisi par l'écran des dossiers : celui des ISO, ou des FLAC, des sous-titres ou des CD (réglages). */
    private enum class FolderTarget(val title: String) {
        ISO("Dossier des ISO"), FLAC("Dossier des FLAC"), SUBTITLES("Dossier des sous-titres"), CD("Dossier des CD")
    }

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { Thread(it, "LmpLight-work").apply { isDaemon = true } }
    /** FEAT-030d : jaquettes et sous-titres, hors du fil des écrans. */
    private val side = Executors.newFixedThreadPool(2) { Thread(it, "LmpLight-side").apply { isDaemon = true } }
    /** FEAT-096 S2 : lectures parallèles des album.json CD, réutilisées sans créer de pool jetable. */
    private val cdPool = Executors.newFixedThreadPool(PARALLEL_LISTING) { Thread(it, "LmpLight-cd").apply { isDaemon = true } }
    private lateinit var auth: GoogleAuth
    private var screen = Screen.FOLDERS
    /** Génération : un résultat d'arrière-plan d'un écran quitté est ignoré. */
    private var gen = 0

    /** Dossier des ISO (chemin depuis « Mon Drive ») et chemin parcouru par l'écran des dossiers. */
    private val isoPath = ArrayList<DriveFolder>()
    private val browse = ArrayList<DriveFolder>()
    private var folderTarget = FolderTarget.ISO
    private var foldersFromSettings = false
    private var iso: CloudIso? = null
    private var source: ByteSource? = null
    private var disc: LightDisc? = null
    private var player: EpisodePlayer? = null
    private var menuSession: DvdMenuSession? = null
    private var menuAudio: MenuAc3Audio? = null
    private var glView: GLSurfaceView? = null
    /** FEAT-030b : catalogues, FLAC et sous-titres du dossier des FLAC ; points de reprise et « Vu » du disque. */
    private var media: FolderMedia? = null
    private var resumes: ResumeStore? = null
    private var watched: WatchedStore? = null
    private var rows: List<EpisodeRow> = emptyList()
    private var playing: Playing? = null
    private var subtitles: SubtitleOverlay? = null
    private var countdown: Runnable? = null
    private lateinit var updater: LightUpdater
    private var updateBanner: Button? = null
    private var lastProgressSyncAt = 0L
    /** FEAT-034 : mode hors-ligne (épinglage, pause auto en lecture, filtre bibliothèque). */
    private var offlineOnly = false
    /** FEAT-047 : accueil affiché (null sur les autres écrans) et ce qu'il retrouve au retour. */
    private var home: LightHome? = null
    private val homeState by lazy { HomeState(settings.homeView, settings.homeSort) }
    private var homeOrientation = Configuration.ORIENTATION_UNDEFINED
    /** FEAT-051 : page du DVD affichée (vignette du dos) et dos en plein écran. */
    private var backRow: BackCoverRow? = null
    private var backDialog: BackCoverDialog? = null
    /** FEAT-061 : page du CD affichée ; reprises des CD. */
    private var cdView: CdAlbumView? = null
    /** FEAT-066 : coffret d'où vient la page de CD affichée (Retour y ramène). */
    private var cdBox: CdEntry.Box? = null
    private val cdResumes by lazy { CdResumeStore(PrefsStore(prefs)) }
    /** FEAT-043 : confort lecteur (minuteur de sommeil, vitesse de session, verrouillage et barre active). */
    private val sleepTimer = SleepTimerState()
    private var sessionSpeed = PlaybackSpeed.NORMAL
    private var playerLocked = false
    private var activePlayerBar: PlayerBar? = null
    private var activeChapters: EpisodeChapters? = null
    private var offlineStatusView: TextView? = null
    private val offlineListener = object : OfflineDownloads.Listener {
        override fun onOfflineProgress(isoKey: String, percent: Int) {
            if (isFinishing || isDestroyed) return
            if (iso?.key == isoKey) offlineStatusView?.text = "⬇ Téléchargement hors-ligne : $percent % "
        }
        override fun onOfflineFinished(isoKey: String, title: String, result: Result<io.github.manadthan.lmplight.core.PinnedVolume>) {
            if (isFinishing || isDestroyed) return
            val msg = io.github.manadthan.lmplight.core.LightErrors.offlineFinishedMessage(title, result)
            android.widget.Toast.makeText(this@MainActivity, msg, android.widget.Toast.LENGTH_LONG).show()
            if (screen == Screen.EPISODES && iso?.key == isoKey) showEpisodes()
        }
    }

    private companion object { const val PARALLEL_LISTING = 4 }

    private val prefs by lazy { getSharedPreferences("light", Context.MODE_PRIVATE) }
    private val settings by lazy { LightSettings(PrefsStore(prefs)) }
    private val lastPlayed by lazy { LastPlayedStore(PrefsStore(prefs)) }
    private val discCache by lazy { DiscIndexCache(File(cacheDir, "disc-index")) }
    private val vobCanvas = ReusableVobSubCanvas()
    private var splitOverlay: SplitDividerOverlay? = null
    private var currentDisplayAspect: Float = 4f / 3f
    private var pendingQuickResume: LastPlayed? = null
    private val offline by lazy {
        LightOfflineStore(
            roots = { offlineRoots() },
            targetRoot = {
                val roots = offlineRoots()
                roots.getOrElse(settings.offlineStorageIndex) { roots.first() }
            },
        )
    }

    private fun offlineRoots(): List<File> =
        getExternalFilesDirs(null)?.filterNotNull()?.map { File(it, "offline") }.orEmpty()
            .ifEmpty { listOf(File(filesDir, "offline")) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        System.setProperty("http.maxConnections", "8")
        LightLog.init(this)
        Tv.init(this)
        if (Tv.on) focus = TvFocus(this, ::focusScreen)
        LightNet.install()
        auth = GoogleAuth(this)
        OfflineDownloads.addListener(offlineListener)
        updater = LightUpdater(this, side, main, busy = { OfflineDownloads.activeKey != null })
        updater.flow.listener = { refreshUpdateBanner() }
        LightLog.i("Démarrage LMP Light ${Diagnostics.version(this)} — ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}${if (Tv.on) ", TV" else ""}")
        if (settings.autoCheckUpdates) updater.check()
        isoPath += DriveFolder("root", "Mon Drive")
        prefs.getString("folder_path", null)?.split('\u0001')?.chunked(2)?.forEach { if (it.size == 2 && it[0] != "root") isoPath += DriveFolder(it[0], it[1]) }
        if (auth.connected && prefs.getString("folder_id", null) != null) {
            showLibrary()
        } else {
            work.execute {
                val hasPinned = runCatching { offline.listPinned().isNotEmpty() }.getOrDefault(false)
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    if (hasPinned) showLibrary()
                    else showFolders(FolderTarget.ISO, fromSettings = false)
                }
            }
        }
        openPlayingCd(intent)
    }

    /** FEAT-061 S4 — la notification ouvre la page du CD écouté. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openPlayingCd(intent)
    }

    private fun openPlayingCd(intent: Intent?) {
        if (intent?.getBooleanExtra(CdService.OPEN_CD, false) != true || screen == Screen.PLAYER || screen == Screen.DVD_MENU) return
        val d = CdMusic.disc ?: return
        if (cdView?.shows(d) != true) showCd(d)
    }

    override fun onDestroy() {
        OfflineDownloads.removeListener(offlineListener)
        OfflineDownloads.paused = false
        if (::updater.isInitialized) updater.flow.listener = {}
        main.removeCallbacksAndMessages(null)
        stopDvdMenu()
        backDialog?.dismiss()
        player?.release(); player = null
        runCatching { source?.close() }
        work.shutdownNow(); side.shutdownNow(); cdPool.shutdownNow()
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        player?.player?.playWhenReady = false
        saveResume()                                   // S4 : Accueil puis arrêt forcé → reprise gardée
        glView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        glView?.onResume()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // FEAT-047 : jaquettes et colonnes de la nouvelle orientation (vues recréées : leur taille en dépend)
        if (home != null && newConfig.orientation != homeOrientation) showLibrary()
        cdView?.arrange()    // FEAT-061
        backRow?.arrange()   // FEAT-051 : vignette du dos à côté ou au-dessus, liste laissée en place
    }

    // --- FEAT-068 : télécommande d'une TV ----------------------------------------------------------------------

    /** Focus des écrans ; null sur tablette. */
    private var focus: TvFocus? = null
    /** Carte posée sur l'image du lecteur (erreur, épisode suivant). */
    private var playerCard: View? = null
    /** Touches dont l'appui a été traité ici : leur relâchement l'est aussi. */
    private val heldKeys = HashSet<Int>()
    private var lastJumpAt = 0L

    /** Écran dont [TvFocus] place le focus ; null dans le lecteur, qui a ses propres règles ([TvPlayerKeys]). */
    private fun focusScreen(): String? = when (screen) {
        Screen.PLAYER -> if (player != null) null else "PLAYER"
        Screen.LIBRARY -> "LIBRARY|" + (homeState.box?.let { "coffret|${it.first}|${it.second}" } ?: homeState.series.orEmpty())
        Screen.EPISODES -> "EPISODES|" + iso?.key
        Screen.FOLDERS -> "FOLDERS|" + if (auth.connected) browse.lastOrNull()?.id else "connexion"
        Screen.CD -> "CD|" + cdView?.id
        else -> screen.name
    }

    override fun setContentView(view: View?) {
        super.setContentView(view)
        focus?.rebuilt()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val f = focus ?: return super.dispatchKeyEvent(event)
        if (screen == Screen.PLAYER && player != null) return playerKey(event) || super.dispatchKeyEvent(event)
        // touche pressée dans le lecteur et relâchée sur l'écran suivant : pas un clic
        if (event.action == KeyEvent.ACTION_UP && heldKeys.remove(event.keyCode)) return true
        f.onKey(event)
        return super.dispatchKeyEvent(event)
    }

    /** S3 à S6 — touche dans le lecteur ; faux : laissée à Android. */
    private fun playerKey(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) return heldKeys.remove(key)
        val bar = activePlayerBar
        if (event.action != KeyEvent.ACTION_DOWN || bar == null) return false
        val state = if (playerCard?.visibility == View.VISIBLE) TvPlayerState.CARD else bar.tvState()
        val action = TvPlayerKeys.action(state, key)
        if (state != TvPlayerState.CARD) bar.poke()
        if (action == TvKeyAction.Pass) return false
        val t = SystemClock.elapsedRealtime()
        if (event.repeatCount > 0 && !TvPlayerKeys.repeats(action, t - lastJumpAt)) return true
        lastJumpAt = t
        heldKeys += key
        when (action) {
            TvKeyAction.ShowControls -> bar.show()
            TvKeyAction.HideControls -> bar.hide()
            TvKeyAction.ToggleAndShow -> { mediaAction(MediaKeyAction.PLAY_PAUSE); bar.show() }
            TvKeyAction.Skip -> bar.skip()
            is TvKeyAction.Media -> mediaAction(action.action)
            TvKeyAction.Pass -> Unit
        }
        return true
    }

    /** FEAT-043 S1 / S6 — commandes média matérielles (casque Bluetooth, télécommande, clavier), ignorées si verrouillé. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // TV : déjà traitées par [playerKey] ; ici les flèches doivent rester au focus
        if (!Tv.on && screen == Screen.PLAYER && !playerLocked) {
            val action = MediaKeyMapper.map(keyCode)
            if (action != null && mediaAction(action)) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun mediaAction(action: MediaKeyAction): Boolean {
        val pl = player ?: return false
        val ch = activeChapters ?: return false
        val bar = activePlayerBar
        when (action) {
            MediaKeyAction.PLAY_PAUSE -> { pl.togglePause(); bar?.onNotify?.invoke(if (pl.isPlaying) "Lecture" else "Pause") }
            MediaKeyAction.PLAY -> { pl.play(); bar?.onNotify?.invoke("Lecture") }
            MediaKeyAction.PAUSE -> { pl.pause(); bar?.onNotify?.invoke("Pause") }
            MediaKeyAction.BACK_10 -> { pl.seekTo(Jumps.back10(pl.positionMs, ch), JumpKind.BACK10); bar?.onNotify?.invoke("−10 s") }
            MediaKeyAction.FORWARD_10 -> { pl.seekTo(Jumps.forward10(pl.positionMs, ch), JumpKind.FORWARD10); bar?.onNotify?.invoke("+10 s") }
            MediaKeyAction.PREV_CHAPTER -> { pl.seekTo(Jumps.previousChapter(pl.positionMs, ch), JumpKind.PREV_CHAPTER); bar?.onNotify?.invoke("Chapitre précédent") }
            MediaKeyAction.NEXT_CHAPTER -> Jumps.nextChapter(pl.positionMs, ch)?.let { pl.seekTo(it, JumpKind.NEXT_CHAPTER); bar?.onNotify?.invoke("Chapitre suivant") }
        }
        subtitles?.refresh()
        return true
    }

    @Deprecated("Retour Android (API 28)")
    override fun onBackPressed() {
        when (screen) {
            Screen.PLAYER -> { cancelCountdown(); saveResume(); stopPlayer(); showEpisodes() }
            Screen.DVD_MENU -> {
                val ms = menuSession
                if (ms != null && ms.playingBonus) ms.jumpRootMenu() else { stopDvdMenu(); showEpisodes() }
            }
            Screen.EPISODES -> showLibrary()
            Screen.CD -> cdBox?.let { showCdBox(it) } ?: showLibrary()   // S4 : la musique continue ; FEAT-066 : disque → coffret
            Screen.EPISODE_MENU -> showEpisodes()
            Screen.SERIES_EDIT -> showLibrary()
            Screen.SETTINGS -> showLibrary()
            Screen.DECODERS -> if (auth.connected && prefs.getString("folder_id", null) != null) showSettings()
                else showFolders(folderTarget, foldersFromSettings)
            Screen.LIBRARY -> if (home?.back() != true) { @Suppress("DEPRECATION") super.onBackPressed() }
            Screen.FOLDERS -> when {
                browse.size > 1 -> { browse.removeAt(browse.size - 1); showFolders(folderTarget, foldersFromSettings, keepPath = true) }
                foldersFromSettings -> showSettings()
                else -> { @Suppress("DEPRECATION") super.onBackPressed() }
            }
        }
    }

    // --- vues ------------------------------------------------------------------------------------------------

    private fun dp(v: Int) = LightStyle.dp(this, v)

    private fun text(s: String, size: Float = 17f, bold: Boolean = false, secondary: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setPadding(dp(2), dp(6), dp(2), dp(6))
        setTextColor(if (secondary) LightPalette.TEXT_SECONDARY else LightPalette.TEXT_PRIMARY)
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun button(s: String, accent: Boolean = false, iconRes: Int? = null, onClick: () -> Unit) =
        LightStyle.button(this, s, accent = accent, iconRes = iconRes, onClick = onClick)

    private fun applyWindow(statusBar: Int) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = 0
        window.statusBarColor = statusBar
        window.navigationBarColor = LightPalette.BG_DEEP
    }

    /** Page titrée ; [back] : flèche « Retour » à gauche du titre (écran d'un disque), même effet que Retour d'Android. */
    private fun page(title: String, vararg header: View, back: Boolean = false): LinearLayout {
        applyWindow(LightPalette.BG)
        home?.save(); home = null
        backRow = null
        cdView = null
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(LightPalette.BG)
            if (Tv.on) setPadding(dp(Tv.EDGE_H), dp(Tv.EDGE_V), dp(Tv.EDGE_H), dp(Tv.EDGE_V)) else setPadding(dp(20), dp(14), dp(20), dp(14))
        }
        val heading = text(title, 24f, bold = true).apply {
            setPadding(dp(2), dp(2), dp(2), dp(8))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        if (back) {
            heading.setPadding(dp(8), dp(2), dp(2), dp(2))
            col.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, dp(8))
                addView(LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_back, "Retour") { onBackPressed() })
                addView(heading, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        } else col.addView(heading)
        if (header.isNotEmpty()) {
            val row = LightStyle.scrollRow(this, header.toList(), gapDp = 8)
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            })
        }
        setContentView(col)
        return col
    }

    private fun list(col: LinearLayout, items: List<String>, onClick: (Int) -> Unit): ListView {
        val lv = ListView(this).apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(8)
            Tv.styleList(this)
            setPadding(0, dp(4), 0, dp(8))
            clipToPadding = false
        }
        lv.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(this@MainActivity).apply {
                    textSize = 17f
                    setTextColor(LightPalette.TEXT_PRIMARY)
                    minHeight = dp(56)
                    gravity = Gravity.CENTER_VERTICAL
                    background = LightStyle.ripple(this@MainActivity, LightPalette.SURFACE, radiusDp = 12, strokeColor = LightPalette.BORDER)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                }
                tv.text = items[position]
                return tv
            }
        }
        lv.setOnItemClickListener { _, _, pos, _ -> onClick(pos) }
        col.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return lv
    }

    /** S4 / FEAT-030d S8 : message avec la cause, « Réessayer » et le lien vers les réglages ; aucun plantage. */
    private fun error(col: LinearLayout, message: String, retry: (() -> Unit)?) {
        col.addView(text(message, 17f).apply { setTextColor(LightPalette.WARNING) })
        val actions = ArrayList<View>()
        if (retry != null) actions += button("Réessayer", accent = true, onClick = retry).also { Tv.mark(it, "réessayer", Tv.ACTION) }
        if (auth.connected) actions += button("Réglages", iconRes = R.drawable.ic_hud_settings) { showSettings() }
        if (actions.isNotEmpty()) {
            col.addView(LightStyle.scrollRow(this, actions, gapDp = 8),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
    }

    /** Travail hors du fil principal ; le résultat n'est rendu que si l'écran n'a pas changé entre-temps. */
    private fun <T> background(task: () -> T, done: (Result<T>) -> Unit) {
        val g = ++gen
        work.execute {
            val r = runCatching(task)
            main.post { if (g == gen && !isFinishing && !isDestroyed) done(r) }
        }
    }

    // --- dossiers Drive : ISO (accueil de la 1re fois), FLAC ou sous-titres (réglages) -------------------------------------

    private fun showFolders(target: FolderTarget, fromSettings: Boolean, keepPath: Boolean = false) {
        screen = Screen.FOLDERS
        gen++
        folderTarget = target
        foldersFromSettings = fromSettings
        if (!keepPath) {
            browse.clear()
            if (target == FolderTarget.ISO) browse += isoPath
            else {
                browse += DriveFolder("root", "Mon Drive")
                when (target) { FolderTarget.FLAC -> settings.flacFolder; FolderTarget.CD -> settings.cdFolder; else -> settings.subtitleFolder }?.let { if (it.id != "root") browse += it }
            }
        }
        if (!auth.connected) return showSignIn()
        val folder = browse.last()
        val col = page(target.title,
            button("Décodeurs") { showDecoders() },
            button("Exporter les journaux") { exportLogs() },
            back = fromSettings || browse.size > 1)   // 1re configuration, à la racine : Retour quitterait l'appli
        col.addView(text("Dossier : " + browse.joinToString(" › ") { it.name }, 18f))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(button("Choisir ce dossier") {
            if (target == FolderTarget.ISO) {
                isoPath.clear(); isoPath += browse
                prefs.edit().putString("folder_id", folder.id)
                    .putString("folder_path", isoPath.joinToString("\u0001") { it.id + "\u0001" + it.name }).apply()
                LibraryMemory.clear()
                LightLog.i("Dossier des ISO choisi (profondeur ${isoPath.size - 1})")
            } else {
                when (target) {
                    FolderTarget.FLAC -> settings.flacFolder = folder
                    FolderTarget.CD -> chooseCdFolder(folder)
                    else -> settings.subtitleFolder = folder
                }
                LightLog.i("${target.title} choisi (profondeur ${browse.size - 1})")
            }
            if (fromSettings) showSettings() else showLibrary()
        })
        if (target == FolderTarget.FLAC) row.addView(button("Même dossier que les ISO") {
            settings.flacFolder = null
            LightLog.i("Dossier des FLAC : celui des ISO")
            showSettings()
        })
        if (target == FolderTarget.SUBTITLES) row.addView(button("Même dossier que les FLAC") {
            settings.subtitleFolder = null
            LightLog.i("Dossier des sous-titres : celui des FLAC")
            showSettings()
        })
        if (target == FolderTarget.CD) row.addView(button("Avec les ISO") {
            chooseCdFolder(null)
            LightLog.i("Dossier des CD : celui des ISO")
            showSettings()
        })
        col.addView(row)
        if (target == FolderTarget.CD) col.addView(text("Choisir le dossier « CD », ou celui qui le contient.", 15f, secondary = true))
        val status = text("Chargement des sous-dossiers…", 16f)
        col.addView(status)
        background({ DriveBrowser(auth).folders(folder.id) }) { r ->
            r.onSuccess { subs ->
                status.text = if (subs.isEmpty()) "Aucun sous-dossier." else "Sous-dossiers :"
                list(col, subs.map { "📁 " + it.name }) { i -> browse += subs[i]; showFolders(target, fromSettings, keepPath = true) }
            }.onFailure { e ->
                LightLog.e("Dossiers Drive : ${DriveBrowser.message(e)}")
                col.removeView(status)
                error(col, DriveBrowser.message(e)) { showFolders(target, fromSettings, keepPath = true) }
            }
        }
    }

    private fun chooseCdFolder(folder: DriveFolder?) {
        settings.cdFolder = folder
        LibraryMemory.cds = emptyList(); LibraryMemory.cdLoad++
    }

    private fun showSignIn() {
        val col = page("LMP Light — connexion Google",
            button("Décodeurs") { showDecoders() },
            button("Exporter les journaux") { exportLogs() })
        col.addView(text("ID client OAuth « appli de bureau » (le même que Laser Media Player Plus) et son secret, " +
            "saisis une fois ; la connexion se fait ensuite dans le navigateur (lecture seule de Google Drive).", 15f, secondary = true))
        val id = LightStyle.styleEditText(this, EditText(this).apply {
            hint = "ID client (…apps.googleusercontent.com)"; setSingleLine(); setText(auth.clientId)
        })
        val secret = LightStyle.styleEditText(this, EditText(this).apply {
            hint = "Secret client"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        })
        col.addView(id, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        col.addView(secret, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10); bottomMargin = dp(14) })
        val status = text("", 15f, secondary = true)
        col.addView(button("Se connecter avec Google", accent = true) {
            if (id.text.isBlank()) { status.text = "ID client manquant."; return@button }
            if (secret.text.isNotBlank() || auth.clientId != id.text.toString().trim()) auth.setClient(id.text.toString(), secret.text.toString())
            status.text = "Connexion dans le navigateur… revenir ici ensuite."
            auth.signIn(this) { err ->
                if (err == null) { if (prefs.getString("folder_id", null) != null) showLibrary() else showFolders(FolderTarget.ISO, false) }
                else status.text = "Connexion Google impossible ($err)."
            }
        })
        col.addView(status)
    }

    // --- FEAT-030d : bibliothèque ----------------------------------------------------------------------------

    private fun isoFolderId() = isoPath.last().id
    /** FEAT-030d correction 1 : connexion 4 s + 1 nouvel essai (lecture : 15 s comme avant). */
    private fun drive() = DriveClient(DriveConfig(isoFolderId()), auth,
        connectTimeoutMs = DriveBrowser.CONNECT_TIMEOUT_MS, connectAttempts = DriveBrowser.CONNECT_ATTEMPTS)
    private fun flacFolderId() = settings.flacFolderId(isoFolderId())
    private fun subtitleFolderId() = settings.subtitleFolderId(isoFolderId())

    /** Cache des fichiers auxiliaires (liste relue après 60 s, jaquettes, sous-titres, catalogues) d'un dossier. */
    private fun mediaCache(folderId: String): CloudMediaCache = LibraryMemory.caches.getOrPut(folderId) {
        CloudMediaCache(DriveClient(DriveConfig(folderId), auth, connectTimeoutMs = DriveBrowser.CONNECT_TIMEOUT_MS,
            connectAttempts = DriveBrowser.CONNECT_ATTEMPTS), File(cacheDir, "media/" + folderId.hashCode().toUInt().toString(16)), 64L shl 20)
    }

    /**
     * FEAT-030d (corrections 2 et 3) — contenu d'un dossier Drive (ISO, FLAC, sous-titres, jaquettes, catalogues) : une
     * seule lecture par dossier, parallèle, gardée en mémoire et sur disque ; montrée tout de suite, relue après 60 s.
     */
    private fun listingOf(folderId: String): CachedListing = LibraryMemory.listings.getOrPut(folderId) {
        CachedListing(DiskText(File(cacheDir, "lists/" + folderId.hashCode().toUInt().toString(16) + ".tsv")), { progress ->
            val t0 = SystemClock.elapsedRealtime()
            var folders = 0
            val tree = DriveTree(DriveBrowser(auth)::children, PARALLEL_LISTING)
            val l = tree.walk(folderId) { n -> folders = n; progress(n) }
            LightLog.i("Dossier Drive lu : $folders dossiers, ${l.entries.size} fichiers (${l.isos.size} ISO, ${l.media.size} auxiliaires) " +
                "en ${SystemClock.elapsedRealtime() - t0} ms (parallèle $PARALLEL_LISTING, max_dossier=${tree.maxFolderMs} ms)")
            l
        })
    }

    /**
     * Relit [listing] en arrière-plan (une seule relecture à la fois par dossier) ; [progress] et [done] sur le fil
     * principal. La relecture continue si l'écran change : la liste sera à jour au prochain affichage.
     */
    private fun refreshListing(listing: CachedListing, progress: (Int) -> Unit, done: (Result<FolderListing>) -> Unit) {
        if (!LibraryMemory.refreshing.add(listing)) return
        side.execute {
            val r = runCatching { listing.refresh { n -> main.post { progress(n) } } }
            main.post { LibraryMemory.refreshing.remove(listing); if (!isFinishing && !isDestroyed) done(r) }
        }
    }

    // --- accueil (FEAT-047) -------------------------------------------------------------------------------------

    private fun showLibrary(reload: Boolean = false) {
        home?.save()
        screen = Screen.LIBRARY
        val pinnedList = offline.listPinned()
        if (!auth.connected && pinnedList.isEmpty()) return showFolders(FolderTarget.ISO, fromSettings = false)
        runCatching { source?.close() }; source = null; disc = null; media = null; resumes = null; watched = null
        gen++
        val g = gen
        val listing = listingOf(isoFolderId())
        val cache = mediaCache(isoFolderId())
        val local = offlineOnly || !auth.connected
        val pinnedByKey = pinnedList.associateBy { it.isoKey }
        val covers = CoverLoader(side, main) { d ->
            val here = pinnedByKey[d.isoKey]?.mediaDir?.listFiles()?.let { BackCover.frontOf(it.toList()) }   // FEAT-051 / 053 : ni dos ni disque
            // S9 : hors-ligne, aucune requête Drive
            here ?: if (local) null else LightLibrary.cover(d.item, cache, listing.peek()?.images)
        }
        val h = LightHome(this, homeState, covers, homeCallbacks)
        h.onRendered = { focus?.rebuilt() }
        h.setOffline("Hors-ligne (${pinnedList.size})", local)
        applyWindow(LightPalette.BG_DEEP)
        setContentView(h)
        home = h
        cdView = null
        homeOrientation = resources.configuration.orientation
        // FEAT-032 : bannière de mise à jour en 2 clics (masquée si à jour)
        val banner = button("") { updater.flow.click() }.apply {
            background = LightStyle.ripple(this@MainActivity, LightPalette.UPDATE_BANNER, radiusDp = 10)
            setTextColor(LightPalette.TEXT_PRIMARY)
            visibility = View.GONE
        }
        h.notices.addView(banner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })
        updateBanner = banner
        refreshUpdateBanner()
        if (local) {
            h.show(homeData(listing.peek()?.isos.orEmpty(), pinnedList, onlyPinned = true))
            return
        }
        if (reload) { listing.expire(); settings.cdFolder?.let { listingOf(it.id).expire() } }
        val t0 = SystemClock.elapsedRealtime()
        val status = text("", 15f, secondary = true)
        h.notices.addView(status)
        // correction 2 : la dernière liste connue tout de suite (mémoire, sinon disque), sans attendre Drive
        val known = listing.peek()
        var shown: List<String>? = null
        if (known != null) {
            val ageLabel = if (listing.readAtMs <= 0L) "expirée" else "${(System.currentTimeMillis() - listing.readAtMs) / 1000} s"
            LightLog.i("Bibliothèque : liste ${if (listing.fromDisk) "du cache disque" else "en mémoire"} " +
                "($ageLabel), ${known.isos.size} ISO")
            val data = homeData(known.isos, pinnedList, onlyPinned = false)
            h.show(data)
            shown = shape(known)
            LightLog.i("Accueil : ${data.series.size} séries, ${data.items.size} disques, ${data.resume.size} à reprendre, " +
                "en ${SystemClock.elapsedRealtime() - t0} ms")
            loadCds(known)
        } else h.show(null)
        if (settings.progressSyncEnabled) syncProgress(manual = false)
        if (!listing.stale()) { status.visibility = View.GONE; warmMediaListings(); return }
        status.text = if (known == null) "Liste des ISO…" else "Actualisation de la liste…"
        refreshListing(listing, { n -> if (g == gen) status.text = (if (known == null) "Liste des ISO… " else "Actualisation… ") + "$n dossiers parcourus" }) { r ->
            r.onSuccess { l ->
                LightLog.i("ISO listés : ${l.isos.size} en ${SystemClock.elapsedRealtime() - t0} ms")
                if (screen != Screen.LIBRARY) return@onSuccess
                if (shape(l) != shown) showLibrary()
                else { if (g == gen) status.visibility = View.GONE; loadCds(l) }
                warmMediaListings()
            }.onFailure { e ->
                LightLog.e("Liste des ISO : ${DriveBrowser.message(e)}")
                if (g != gen || screen != Screen.LIBRARY) return@onFailure
                if (known == null && pinnedList.isNotEmpty()) {
                    status.text = "Hors-ligne : ${pinnedList.size} disque(s) disponible(s) sans réseau"
                    h.show(homeData(emptyList(), pinnedList, onlyPinned = true))
                } else if (known == null) { h.notices.removeView(status); error(h.notices, folderMessage(e, "des ISO")) { showLibrary(reload = true) } }
                else status.text = "Liste non actualisée : " + folderMessage(e, "des ISO")
            }
        }
    }

    /** Ce qui change les cases de l'accueil : les ISO (date et `discId` compris, FEAT-109), et les images (FEAT-066 : elles disent si des disques forment un coffret). */
    private fun shape(l: FolderListing): List<String> = l.isos.map { it.key + it.name } + l.images.map { it.path + it.etag } +
        l.isos.map { it.key }.toSet().let { isos -> l.entries.filter { it.id in isos } }.map { "${it.createdMs}|${it.discId}" }

    /**
     * Séries et états, sans réseau ni ouverture d'ISO. S9 : hors-ligne, le rangement se fait sur toute la liste connue puis
     * se réduit aux disques téléchargés — mêmes séries, mêmes noms.
     */
    private fun homeData(listed: List<CloudIso>, pinned: List<PinnedVolume>, onlyPinned: Boolean): HomeData {
        val store = PrefsStore(prefs)
        KaiProgress.convert(store)
        val listedKeys = listed.map { it.key }.toSet()
        val isos = if (!onlyPinned) listed else listed + pinned.filter { it.isoKey !in listedKeys }
            .map { CloudIso(CloudObject(it.isoKey, it.bytesTotal, null), it.isoFile.name, null, null) }
        val items = LightLibrary.build(isos) { KnownDisc.decode(prefs.getString("disc|" + it.key, null)) }
        val pinnedKeys = pinned.map { it.isoKey }.toSet()
        val images = CoverIds(listingOf(isoFolderId()).peek()?.images.orEmpty())
        val series = BoxShelf.mark(SeriesShelf.arrange(items, store), store, images::of).let { all -> if (onlyPinned) all.only { it.isoKey in pinnedKeys } else all }
        val shown = series.flatMap { s -> s.discs.map { it.item } }
        val history = LastPlayedStore(store)
        val drive = listingOf(isoFolderId()).peek()?.entries.orEmpty().associateBy { it.id }   // FEAT-109 : dates et `discId`
        return HomeData(
            items = items,
            series = series,
            resume = ResumeShelf.build(shown, store),
            pinned = pinnedKeys,
            downloading = OfflineDownloads.activeKey?.let { mapOf(it to OfflineDownloads.percent) }.orEmpty(),
            partial = offline.listPartials().associate { it.isoKey to it.percent },
            progress = shown.associate { it.iso.key to VolumeProgress.compute(it, store) },
            last = shown.mapNotNull { history.get(it.iso.key) }.associateBy { it.isoKey },
            cds = if (onlyPinned) emptyList() else LibraryMemory.cds,   // FEAT-061 : CD hors-ligne hors périmètre
            arrangeCds = { CdShelf.arrange(it, store) },
            added = shown.mapNotNull { i -> drive[i.iso.key]?.createdMs?.let { i.iso.key to it } }.toMap(),
            driveIds = shown.mapNotNull { i -> drive[i.iso.key]?.discId?.let { i.iso.key to it } }.toMap(),
            cdResumes = cdResumes,
        )
    }

    private val homeCallbacks = object : LightHome.Callbacks {
        override fun openDisc(disc: SeriesDisc) { iso = disc.item.iso; showEpisodes() }
        override fun resume(last: LastPlayed, disc: SeriesDisc) { iso = disc.item.iso; pendingQuickResume = last; showEpisodes() }
        override fun editSeries(series: Series) = showSeriesEditor(series)
        override fun moveDisc(series: Series, disc: SeriesDisc) = showDiscMover(series, disc)
        override fun settings() = showSettings()
        override fun toggleOffline() {
            if (!auth.connected) return                    // sans compte Google, il n'y a que le hors-ligne
            offlineOnly = !offlineOnly
            showLibrary()
        }
        override fun refresh() {
            // déjà en cours : la relecture est unique par dossier, un nouvel accueil n'en verrait pas la fin
            if (listingOf(isoFolderId()) !in LibraryMemory.refreshing) showLibrary(reload = true)
        }
        override fun openCd(cd: CdDisc) = showCd(cd)
        override fun openCdBox(box: CdEntry.Box) = showCdBox(box)
        override fun editBox(series: Series, box: BoxSet) =
            showBoxEditor(if (box.name == series.name) series.name else "${series.name}, ${box.name}", box.countLabel, BoxStore(PrefsStore(prefs)), box.discs.map { it.isoKey })
        override fun editCdBox(box: CdEntry.Box) = showBoxEditor(box.title, box.countLabel, BoxStore(PrefsStore(prefs), BoxStore.CDS), box.discs.map { it.cd.id })
        override fun moveCd(cd: CdDisc) = showCdMover(cd)
        override fun cdCover(cd: CdDisc, small: Boolean, done: (Bitmap?) -> Unit) =
            if (small) cdImage(cd, CdImage.FRONT, dp(168), "petite", done) else cdImage(cd, CdImage.FRONT, dp(168) * 2, "case", done)
        override fun keepView(view: HomeView, sort: HomeSort) { settings.homeView = view; settings.homeSort = sort }
    }

    private fun scrollBody(col: LinearLayout): LinearLayout {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(24)) }
        col.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return body
    }

    private fun nameField(value: String, hintText: String) = LightStyle.styleEditText(this, EditText(this)).apply {
        setText(value); hint = hintText; isSingleLine = true
        minimumHeight = dp(48)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
    }

    private fun LinearLayout.addSpaced(v: View, top: Int = 10) =
        addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) })

    /** FEAT-047 S4 — nom de la série et façon de nommer ses disques, avec un aperçu. */
    private fun showSeriesEditor(series: Series) {
        val items = home?.data?.items ?: return
        val store = PrefsStore(prefs)
        val col = page("Renommer ou ranger")
        screen = Screen.SERIES_EDIT
        gen++
        if (!Tv.on) col.isFocusableInTouchMode = true
        val body = scrollBody(col)
        body.addView(text("Nom de la série", 18f, bold = true))
        val field = nameField(series.name, "Nom de la série")
        body.addSpaced(field, 4)
        body.addSpaced(text("Nom des disques", 18f, bold = true), 18)
        var naming = series.naming
        val options = LinkedHashMap<DiscNaming, Button>()
        fun paint() = options.forEach { (n, b) ->
            b.isSelected = n == naming
            b.background = LightStyle.ripple(this, LightPalette.SURFACE, radiusDp = 12,
                strokeColor = if (n == naming) LightPalette.ACCENT else LightPalette.BORDER)
            b.setTextColor(if (n == naming) LightPalette.ACCENT else LightPalette.TEXT_PRIMARY)
        }
        for (n in DiscNaming.values()) {
            val labels = SeriesShelf.preview(items, store, series, n)
            val example = labels.take(3).joinToString(" · ") + if (labels.size > 3) "…" else ""
            val b = button("${n.label}\n$example") { naming = n; paint() }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL; minimumHeight = dp(64)
            }
            options[n] = b
            body.addSpaced(b, 8)
        }
        paint()
        body.addSpaced(text("Pour déplacer un seul disque : appui long sur sa jaquette.", 15f, secondary = true), 12)
        body.addSpaced(button("Enregistrer", accent = true) {
            homeState.series = SeriesStore(store).rename(series, field.text.toString(), naming)
            LightLog.i("Série renommée (${series.discs.size} disques, noms : $naming)")
            showLibrary()
        }.apply { minimumHeight = dp(48) }, 8)
        body.addSpaced(button("Revenir au rangement automatique") {
            SeriesStore(store).reset(series)
            BoxStore(store).clear(series.discs.map { it.isoKey })   // FEAT-066
            homeState.series = null
            LightLog.i("Série : rangement automatique rétabli")
            showLibrary()
        }.apply { minimumHeight = dp(48) })
        body.addSpaced(button("Annuler") { showLibrary() }.apply { minimumHeight = dp(48) })
    }

    /** FEAT-047 S4 — déplace un disque vers une autre série, ou une nouvelle. */
    private fun showDiscMover(series: Series, disc: SeriesDisc) {
        val others = home?.data?.series.orEmpty().filter { it.key != series.key && !it.isOther }
        val whole = home?.data?.series?.firstOrNull { it.key == series.key } ?: series
        val choices = SeriesStore(PrefsStore(prefs))
        val col = page("Ranger « ${disc.label} »")
        screen = Screen.SERIES_EDIT
        gen++
        if (!Tv.on) col.isFocusableInTouchMode = true
        fun move(name: String?) {
            choices.move(disc.isoKey, name)
            LightLog.i("Disque ${if (name == null) "remis au rangement automatique" else "déplacé"}")
            showLibrary()
        }
        val body = scrollBody(col)
        body.addView(text("Série actuelle : ${series.name}", 16f, secondary = true))
        val boxes = BoxStore(PrefsStore(prefs))
        grouping(body, boxes, disc.isoKey, disc.label, disc.box?.number ?: disc.slot?.number, inBox = disc.box != null,
            targets = whole.entries.mapNotNull { e ->
                when (e) {
                    is ShelfEntry.One -> e.disc.takeIf { it.isoKey != disc.isoKey }?.let { BoxTarget(it.label, null, listOf(it.isoKey), listOfNotNull(it.box?.number ?: it.slot?.number)) }
                    is ShelfEntry.Box -> e.box.takeIf { b -> b.discs.none { it.isoKey == disc.isoKey } }
                        ?.let { b -> BoxTarget("${b.name} (${b.countLabel})", b.key, b.discs.map { it.isoKey }, b.discs.map { it.box!!.number }) }
                }
            },
            siblings = whole.discs.filter { it.slot != null && it.slot?.key == disc.slot?.key }.map { it.isoKey })
        if (others.isNotEmpty()) body.addSpaced(text("Déplacer vers une autre série", 18f, bold = true), 18)
        for (s in others) body.addSpaced(button(s.name) { move(s.name) }.apply { minimumHeight = dp(48) }, 8)
        body.addSpaced(text("Nouvelle série", 18f, bold = true), 18)
        val field = nameField("", "Nom de la nouvelle série")
        body.addSpaced(field, 4)
        body.addSpaced(button("Créer et déplacer", accent = true) {
            if (field.text.isBlank()) field.requestFocus() else move(field.text.toString())
        }.apply { minimumHeight = dp(48) })
        if (!series.isOther) body.addSpaced(button("Mettre dans « ${SeriesShelf.OTHER_NAME} »") { move(SeriesShelf.OTHER_NAME) }.apply { minimumHeight = dp(48) }, 18)
        if (choices.seriesOf(disc.isoKey) != null) body.addSpaced(button("Rangement automatique") { move(null) }.apply { minimumHeight = dp(48) })
        body.addSpaced(button("Annuler") { showLibrary() }.apply { minimumHeight = dp(48) })
    }

    // --- FEAT-066 S7 : corriger les coffrets --------------------------------------------------------------------

    /** Avec quoi regrouper un disque : un coffret ([key]) ou un disque seul ([key] null) ; [numbers] déjà pris ou connus. */
    private class BoxTarget(val label: String, val key: String?, val ids: List<String>, val numbers: List<Int>)

    private fun boxPage(title: String): LinearLayout {
        val col = page(title)
        screen = Screen.SERIES_EDIT
        gen++
        if (!Tv.on) col.isFocusableInTouchMode = true
        return scrollBody(col)
    }

    /** Appui long sur un coffret : le séparer. */
    private fun showBoxEditor(name: String, count: String, boxes: BoxStore, ids: List<String>) {
        val body = boxPage("Coffret « $name »")
        body.addView(text("$count affichés en une seule case.", 16f, secondary = true))
        body.addSpaced(button("Séparer les disques", accent = true) {
            boxes.separate(ids)
            LightLog.i("Coffret séparé (${ids.size} disques)")
            showLibrary()
        }.apply { minimumHeight = dp(48) }, 18)
        body.addSpaced(text("Pour les réunir plus tard : appui long sur un des disques.", 15f, secondary = true))
        body.addSpaced(button("Annuler") { showLibrary() }.apply { minimumHeight = dp(48) }, 18)
    }

    /** Choix de coffret d'un disque ou d'un CD : en sortir, revenir au regroupement automatique, rejoindre [targets]. */
    private fun grouping(body: LinearLayout, boxes: BoxStore, id: String, name: String, known: Int?, inBox: Boolean, targets: List<BoxTarget>, siblings: List<String>) {
        fun done(what: String) { LightLog.i("Coffret : $what"); showLibrary() }
        fun add(label: String, onClick: () -> Unit) = body.addSpaced(button(label, onClick = onClick).apply { minimumHeight = dp(48) }, 8)
        val chosen = siblings.filter { boxes.get(it) != null }
        if (inBox || chosen.isNotEmpty() || targets.isNotEmpty()) body.addSpaced(text("Coffret", 18f, bold = true), 18)
        if (inBox) add("Sortir du coffret") { boxes.separate(listOf(id)); done("un disque sorti") }
        if (chosen.isNotEmpty()) add("Regroupement automatique") { boxes.clear(siblings + id); done("regroupement automatique rétabli") }
        for (t in targets) add("Regrouper avec « ${t.label} »") { showBoxNumbers(boxes, id, name, known, t) }
    }

    /** Numéros du disque [name] et, s'il est seul, de celui qu'il rejoint. */
    private fun showBoxNumbers(boxes: BoxStore, id: String, name: String, known: Int?, target: BoxTarget) {
        val body = boxPage("Regrouper avec « ${target.label} »")
        fun field(label: String, value: Int): EditText {
            body.addSpaced(text("Numéro de « $label »", 18f, bold = true), 14)
            return nameField("$value", "1").apply { inputType = InputType.TYPE_CLASS_NUMBER }.also { body.addSpaced(it, 4) }
        }
        fun EditText.number() = text.toString().trim().toIntOrNull()?.takeIf { it in 1..99 }
        val alone = target.key == null
        val otherKnown = if (alone) target.numbers.firstOrNull() ?: if (known == 1) 2 else 1 else null
        val other = otherKnown?.let { field(target.label, it) }
        val mine = field(name, BoxStore.suggest(known, if (otherKnown != null) listOf(otherKnown) else target.numbers))
        val problem = text("", 16f).apply { setTextColor(LightPalette.WARNING); visibility = View.GONE }
        body.addSpaced(problem)
        body.addSpaced(button("Regrouper", accent = true) {
            val n = mine.number()
            val o = other?.number()
            val taken = if (alone) listOfNotNull(o) else target.numbers
            if (n == null || (alone && o == null) || n in taken) {
                problem.text = if (n != null && n in taken) "Le numéro $n est déjà pris dans ce coffret." else "Un numéro de 1 à 99 est nécessaire."
                problem.visibility = View.VISIBLE
            } else {
                if (alone) boxes.pair(id, n, target.ids[0], o!!) else boxes.join(id, target.key!!, n)
                LightLog.i("Coffret : disque regroupé")
                showLibrary()
            }
        }.apply { minimumHeight = dp(48) }, 14)
        body.addSpaced(button("Annuler") { showLibrary() }.apply { minimumHeight = dp(48) })
    }

    /** Appui long sur un CD seul. */
    private fun showCdMover(cd: CdDisc) {
        val entries = home?.data?.cdEntries.orEmpty()
        val body = boxPage("Ranger « ${cd.title} »")
        body.addView(text(cd.artist ?: "CD audio", 16f, secondary = true))
        grouping(body, BoxStore(PrefsStore(prefs), BoxStore.CDS), cd.id, cd.title, cd.discNumber, inBox = false,
            targets = entries.mapNotNull { e ->
                when (e) {
                    is CdEntry.One -> e.cd.takeIf { it.id != cd.id }?.let { BoxTarget(listOfNotNull(it.artist, it.title).joinToString(" - "), null, listOf(it.id), listOfNotNull(it.discNumber)) }
                    is CdEntry.Box -> BoxTarget("${e.title} (${e.countLabel})", e.key, e.discs.map { it.cd.id }, e.discs.map { it.number })
                }
            },
            siblings = home?.data?.cds.orEmpty().filter { it.artist == cd.artist && CdShelf.albumOf(it.title) == CdShelf.albumOf(cd.title) }.map { it.id })
        body.addSpaced(button("Annuler") { showLibrary() }.apply { minimumHeight = dp(48) }, 18)
    }

    /** Correction 3 : dossier des FLAC ou des sous-titres distinct → sa liste est préparée en arrière-plan dès la bibliothèque. */
    private fun warmMediaListings() {
        for (id in setOf(flacFolderId(), subtitleFolderId()) - isoFolderId()) {
            val l = listingOf(id)
            val which = if (id == flacFolderId()) "des FLAC" else "des sous-titres"
            if (l.stale()) refreshListing(l, {}) { r -> r.onFailure { LightLog.w("Dossier $which : ${DriveBrowser.message(it)}") } }
        }
    }

    /** S8 — dossier supprimé ou renommé : message clair (et le lien vers les réglages, [error]). */
    private fun folderMessage(e: Throwable, which: String): String =
        if (e is DriveException && e.kind == DriveException.Kind.NOT_FOUND)
            "Dossier $which introuvable sur Google Drive (supprimé ou renommé ?) : le choisir à nouveau dans les réglages."
        else DriveBrowser.message(e)

    // --- épisodes ----------------------------------------------------------------------------------------------

    private fun showEpisodes() {
        screen = Screen.EPISODES
        val target = iso ?: return showLibrary()
        val pinned = offline.findPinned(target.key)
        val col = page(target.name.substringAfterLast('/'), back = true)
        val status = text(if (disc == null) (if (pinned != null) "Ouverture de l'ISO hors-ligne…" else "Ouverture de l'ISO (système de fichiers, IFO)…") else "Liste des pistes et sous-titres…", 16f)
        col.addView(status)
        val t0 = SystemClock.elapsedRealtime()
        background({
            var fromDiskCache = false
            val opened = disc ?: run {
                runCatching { source?.close() }
                val s: ByteSource = if (pinned != null) FileByteSource(pinned.isoFile) else drive().rangeSource(target)
                source = s
                val etag = target.etag ?: ""
                val cached = runCatching { discCache.loadDisc(target.key, etag, target.size) }.getOrNull()
                if (cached != null) {
                    runCatching {
                        LightDisc.fromCache(cached, s, target.name).also { fromDiskCache = true }
                    }.onFailure {
                        LightLog.w("Cache IFO invalide pour ${target.name}, relecture depuis Drive : ${it.message}")
                    }.getOrNull()
                } else null
            } ?: run {
                val s = source!!
                LightDisc.open(s, target.name).also { d ->
                    // Précharger les champs paresseux réseau (IFO) hors du fil principal (évite NetworkOnMainThreadException)
                    d.discId
                    if (d.volume == null) d.allTitles()
                    runCatching { discCache.saveDisc(d.toCachedDisc(target.key, target.etag ?: "", target.size)) }
                }
            }
            val m = if (pinned != null) {
                runCatching { loadLocalMedia(opened, pinned) }
            } else {
                // correction 3 : la liste du dossier des FLAC gardée (mémoire, disque) ; lue ici seulement la 1re fois
                runCatching { loadMedia(opened, flacListing().peek() ?: flacListing().get()) }
            }
            Triple(opened, m, fromDiskCache)
        }) { r ->
            col.removeView(status)
            r.onSuccess { (opened, m, fromDiskCache) ->
                if (disc == null) {
                    disc = opened
                    resumes = ResumeStore(PrefsStore(prefs), opened.discId)
                    watched = WatchedStore(PrefsStore(prefs), opened.discId)
                    prefs.edit().putString("disc|" + target.key, opened.known().encode()).apply()
                    val how = when {
                        fromDiskCache -> " (cache disque)"
                        pinned != null -> " (hors-ligne)"
                        else -> ""
                    }
                    LightLog.i("ISO ouvert$how en ${SystemClock.elapsedRealtime() - t0} ms : étiquette ${opened.label}, " +
                        "${opened.titleCount} titres, ${opened.shelfName ?: "volume non reconnu"}")
                    opened.gtProblem?.let { LightLog.w("Disque Dragon Ball GT à la disposition inattendue, ouvert comme un DVD quelconque : $it") }
                    opened.usProblem?.let { LightLog.w("Disque Dragon Box US à la disposition inattendue, ouvert en liste de titres : $it") }
                    if (opened.decoys.isNotEmpty()) LightLog.i("Titres leurres écartés : ${opened.decoys.size}")
                    opened.filmProblem?.let { LightLog.w("Coffret des films à la disposition inattendue, titres non nommés : $it") }
                }
                m.onSuccess { media = it }.onFailure { e ->
                    LightLog.e("Dossier des FLAC : ${DriveBrowser.message(e)}")
                    media = null
                }
                val qr = pendingQuickResume
                if (qr != null && qr.isoKey == target.key) {
                    pendingQuickResume = null
                    val ref = opened.episodes.firstOrNull { it.episode == qr.episode }
                        ?: opened.allTitles().firstOrNull { it.title == qr.episode }?.ref
                    if (ref != null) {
                        val rp = resumes?.get(qr.episode) ?: ResumePoint(qr.episode, qr.positionMs, qr.trackId)
                        LightLog.i("Reprise rapide 1 tap : ${ref.label} à ${Jumps.clock(rp.positionMs)}")
                        openEpisode(ref, rp)
                        return@onSuccess
                    }
                }
                pendingQuickResume = null
                episodeList(withBackCover(col, opened, target), opened, m.exceptionOrNull(), target)
                if (pinned == null) refreshMediaIfStale(target)
            }.onFailure { e ->
                pendingQuickResume = null
                LightLog.e("Ouverture de l'ISO : ${DriveBrowser.message(e)}")
                error(col, folderMessage(e, "des ISO")) { showEpisodes() }
            }
        }
    }

    /** FEAT-034 S4 — charge FLAC, sous-titres et catalogues depuis le dossier local `media/` du volume épinglé (0 réseau). */
    private fun loadLocalMedia(d: LightDisc, pinned: PinnedVolume): FolderMedia {
        val localFiles = pinned.mediaDir.listFiles()?.filter { it.isFile }.orEmpty()
        val flacs = localFiles.filter { it.name.endsWith(".flac", ignoreCase = true) }
            .map { FlacFile("local:${it.name}", it.name, it.length()) }
        val subs = localFiles.filter { EpisodeSubtitles.READABLE.contains(it.extension.lowercase(Locale.ROOT)) }
            .map { CloudFile("local:${it.name}", it.name, it.length(), "") }
        val catalogs = localFiles.filter { CatalogMerger.isCatalogFileName(it.name) && it.length() < 4_000_000 }
            .mapNotNull { f -> runCatching { f.name to f.readText(Charsets.UTF_8) }.getOrNull() }
        val embedded = runCatching { assets.open(LightCatalog.EMBEDDED).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()
        val merged = LightCatalog.merge(catalogs, embedded)
        LightLog.i("Hors-ligne média local : ${flacs.size} FLAC, ${subs.size} sous-titres, ${merged.loadedSources.size} catalogues")
        return FolderMedia(merged.catalog, flacs, subs, subs, "offline:${pinned.id}")
    }

    // --- FEAT-051 / FEAT-053 : dos de la boîte et image du disque -----------------------------------------------

    /** Image [kind] du DVD dans la liste déjà lue du dossier des ISO (aucune requête). */
    private fun boxImageFile(d: LightDisc, target: CloudIso, kind: BoxImage): CloudFile? =
        listingOf(isoFolderId()).peek()?.images?.let { BackCover.find(it, target.name, d.label, d.discId, kind) }

    /**
     * S1 — ajoute à la page [col] la place de la liste (rendue) et les images du DVD qui existent (dos, disque) : lues en
     * arrière-plan, montrées à leur arrivée. DVD téléchargé : seulement son dossier local (S6). Aucune image ou erreur :
     * page inchangée.
     */
    private fun withBackCover(col: LinearLayout, d: LightDisc, target: CloudIso): LinearLayout {
        val row = BackCoverRow(this)
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        backRow = row
        val pinned = offline.findPinned(target.key)
        val files = pinned?.mediaDir?.listFiles()?.toList().orEmpty()
        for (kind in BoxImage.entries) {
            val local = if (pinned != null) BackCover.findLocal(files, target.name, d.label, d.discId, kind) else null
            val remote = if (pinned == null) boxImageFile(d, target, kind) else null
            showBoxImage(row, kind, local, remote, target)
        }
        return row.body
    }

    private fun showBoxImage(row: BackCoverRow, kind: BoxImage, local: File?, remote: CloudFile?, target: CloudIso) {
        val key = when {
            local != null -> "box|${local.path}|${local.lastModified()}"
            remote != null -> "box|${remote.key}|${remote.size}|${remote.etag}"
            else -> return
        }
        val failed = { e: Throwable -> LightLog.w("${kind.title} de ${target.name.substringAfterLast('/')} : non affiché, ${DriveBrowser.message(e)}") }
        val cache = mediaCache(isoFolderId())
        val file = { local ?: remote?.let { BackCover.fetch(it, cache, failed) } }
        val open = { openBoxImage(kind.title, file, failed) }
        CoverBitmaps.get(key)?.let { row.show(kind, it, open); return }
        side.execute {
            val f = file() ?: return@execute
            // disque détouré (PNG) : transparence gardée
            val b = runCatching {
                if (kind == BoxImage.DISK) BackCoverImages.decode(f, BackCoverImages.DISK_THUMB_SIDE, Bitmap.Config.ARGB_8888)
                else BackCoverImages.decode(f, BackCoverImages.THUMB_SIDE, Bitmap.Config.RGB_565)
            }.onFailure(failed).getOrNull() ?: return@execute
            main.post { CoverBitmaps.put(key, b); if (!isFinishing && !isDestroyed) row.show(kind, b, open) }
        }
    }

    /** S2 — l'image en plein écran, au-dessus de la page (qui garde sa position). */
    private fun openBoxImage(title: String, file: () -> File?, failed: (Throwable) -> Unit) {
        if (backDialog?.isShowing == true) return
        val dialog = BackCoverDialog(this, title)
        backDialog = dialog
        dialog.show()
        side.execute {
            val b = file()?.let { f ->
                runCatching { BackCoverImages.decode(f, BackCoverImages.FULL_SIDE, Bitmap.Config.ARGB_8888) }.onFailure(failed).getOrNull()
            }
            main.post { if (dialog.isShowing) { if (b != null) dialog.show(b) else dialog.dismiss() } }
        }
    }

    // --- FEAT-061 : CD audio -------------------------------------------------------------------------------------

    private fun cdTexts(): CloudMediaCache = LibraryMemory.caches.getOrPut("cd|" + isoFolderId()) {
        CloudMediaCache(DriveClient(DriveConfig(isoFolderId()), auth, connectTimeoutMs = DriveBrowser.CONNECT_TIMEOUT_MS,
            connectAttempts = DriveBrowser.CONNECT_ATTEMPTS), File(cacheDir, "cd/" + isoFolderId().hashCode().toUInt().toString(16)), 16L shl 20)
    }

    /** CD à montrer sur l'accueil : ceux de la liste des ISO [isos], ou ceux du dossier des CD s'il est choisi. */
    private fun loadCds(isos: FolderListing) {
        val folder = settings.cdFolder ?: return readCds(isos, chosen = false)
        val own = listingOf(folder.id)
        val known = own.peek()
        if (known != null) readCds(known, chosen = true)
        if (!own.stale()) return
        refreshListing(own, {}) { r ->
            if (settings.cdFolder?.id != folder.id) return@refreshListing
            r.onSuccess { readCds(it, chosen = true) }.onFailure { e ->
                LightLog.e("Dossier des CD : ${DriveBrowser.message(e)}")
                if (screen == Screen.LIBRARY && !offlineOnly) home?.notices?.addView(text("CD audio : " + folderMessage(e, "des CD"), 15f, secondary = true))
            }
        }
    }

    /**
     * S1 — CD de la liste [l] : ceux dont `album.json` est déjà sur la tablette tout de suite, puis tous (seuls les
     * `album.json` nouveaux ou modifiés sont lus sur Drive).
     */
    private fun readCds(l: FolderListing, chosen: Boolean) {
        val turn = ++LibraryMemory.cdLoad
        val texts = cdTexts()
        fun publish(cds: List<CdDisc>) = main.post {
            if (turn != LibraryMemory.cdLoad || isDestroyed) return@post
            LibraryMemory.cds = cds
            home?.takeIf { !offlineOnly && auth.connected }?.showCds(cds)
        }
        side.execute {
            val folders = CdLibrary.folders(l, chosen)
            fun cached(f: io.github.manadthan.lmplight.core.CdFolder) = texts.cached(f.json)?.let { runCatching { it.readText() }.getOrNull() }
            val known = folders.associateWith(::cached)
            publish(known.filterValues { it != null }.map { (f, t) -> CdLibrary.disc(f, t) })
            val missing = known.filterValues { it == null }.keys
            if (missing.isEmpty()) return@execute
            val read = missing.mapNotNull { f ->
                runCatching { f to cdPool.submit(java.util.concurrent.Callable { texts.fetch(f.json, CdAlbum.MAX_BYTES).readText() }) }.getOrNull()
            }.associate { (f, r) -> f to runCatching { r.get() }.getOrNull() }
            LightLog.i("CD audio : ${folders.size} dossiers, ${missing.size} lus sur Drive, ${read.count { it.value == null }} illisibles")
            publish(folders.map { CdLibrary.disc(it, known[it] ?: read[it]) })
        }
    }

    /** S9 — image [kind] de [d] en [side] px au plus : le premier fichier lisible parmi ses candidats ; hors du fil principal. */
    private fun cdImage(d: CdDisc, kind: CdImage, side: Int, use: String, done: (Bitmap?) -> Unit) {
        val files = d.images[kind].orEmpty()
        fun key(f: CloudFile) = "cd-$use|${f.key}|${f.size}|${f.etag}"
        files.firstOrNull()?.let { CoverBitmaps.get(key(it)) }?.let { return done(it) }
        val cache = mediaCache(isoFolderId())
        this.side.execute {
            val b = files.firstNotNullOfOrNull { f ->
                CoverBitmaps.get(key(f)) ?: BackCover.fetch(f, cache, ::cdImageFailed)?.let { file ->
                    runCatching { BackCoverImages.decode(file, side, if (kind == CdImage.DISC) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565) }
                        .onFailure(::cdImageFailed).getOrNull()
                }?.also { CoverBitmaps.put(key(f), it) }
            }
            main.post { if (!isFinishing && !isDestroyed) done(b) }
        }
    }

    private fun cdImageFailed(e: Throwable) = LightLog.w("Image d'un CD non affichée, ${DriveBrowser.message(e)}")

    /** S2, S3, S5, S9 — page d'un CD. */
    private fun showCd(d: CdDisc, from: CdEntry.Box? = null) {
        val number = from?.discs?.firstOrNull { it.cd == d }?.number
        showCdPage(if (number == null) d.title else "${from.title} — disque $number", listOf(BoxCd(number ?: 1, d)), boxed = false, images = d)
        cdBox = from
    }

    /** FEAT-066 S3 — page d'un coffret de CD : pistes de tous ses disques ; ses autres images sont sur la page de chaque disque. */
    private fun showCdBox(box: CdEntry.Box) =
        showCdPage(box.title, box.discs, boxed = true, images = (box.discs.firstOrNull { it.cd.images[CdImage.FRONT] != null } ?: box.discs[0]).cd,
            kinds = listOf(CdImage.FRONT)) { showCd(it, box) }

    private fun showCdPage(title: String, discs: List<BoxCd>, boxed: Boolean, images: CdDisc, kinds: List<CdImage> = CdImage.entries, openDisc: (CdDisc) -> Unit = {}) {
        val d = images
        val col = page(title, back = true)
        cdBox = null
        screen = Screen.CD
        gen++
        val v = CdAlbumView(this, discs, boxed, { cdResumes.get(it) },
            play = { cd, track, ms ->
                CdMusic.play(this, auth, cdResumes, cd, track, ms)
                cdImage(cd, CdImage.FRONT, BackCoverImages.THUMB_SIDE, "page") { b -> if (b != null) CdMusic.setArt(cd, b) }
            },
            reload = { showLibrary(reload = true) },
            openDisc = openDisc)
        cdView = v
        col.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val cache = mediaCache(isoFolderId())
        for (kind in d.images.keys.filter { it in kinds }) cdImage(d, kind, if (kind == CdImage.DISC) BackCoverImages.DISK_THUMB_SIDE else BackCoverImages.THUMB_SIDE, "page") { b ->
            if (b != null && cdView === v) v.show(kind, b) {
                openBoxImage(kind.title, { d.images[kind].orEmpty().firstNotNullOfOrNull { f ->
                    BackCover.fetch(f, cache, ::cdImageFailed)?.takeIf { file -> CoverBitmaps.readable(file) }
                } }, ::cdImageFailed)
            }
        }
    }

    private fun episodeList(col: LinearLayout, d: LightDisc, mediaError: Throwable?, target: CloudIso, showAllGeneric: Boolean = false) {
        // FEAT-031a Q1 + FEAT-034 + FEAT-038 : barre d'actions compacte (Menu DVD + hors-ligne)
        val actions = ArrayList<View>()
        actions += button("Menu DVD", accent = true, iconRes = R.drawable.ic_hud_menu) { showDvdMenu() }
        val pinned = offline.findPinned(target.key)
        val partial = offline.findPartial(target.key)
        offlineStatusView = null
        when {
            pinned != null -> {
                actions += text("✓ Hors-ligne (${pinned.bytesTotal shr 20} Mo)", 15f).apply { setTextColor(LightPalette.SUCCESS) }
                actions += button("Supprimer hors-ligne") {
                    offline.deletePinned(target.key)
                    LightLog.i("Hors-ligne supprimé : ${target.name}")
                    showEpisodes()
                }
            }
            OfflineDownloads.activeKey == target.key -> {
                val st = text("↓ Téléchargement : ${OfflineDownloads.percent} %", 15f).apply { setTextColor(LightPalette.ACCENT) }.also { offlineStatusView = it }
                actions += st
                actions += button("Annuler") { OfflineDownloads.cancel() }
            }
            partial != null -> {
                if (auth.connected) actions += button("Reprendre (${partial.percent} %)", iconRes = R.drawable.ic_hud_offline) { startOfflineDownload(target, d) }
                actions += button("Supprimer le partiel") {
                    offline.deletePartial(partial.id)
                    showEpisodes()
                }
            }
            auth.connected -> {
                actions += button("Télécharger hors-ligne", iconRes = R.drawable.ic_hud_offline) { startOfflineDownload(target, d) }
            }
        }
        col.addView(LightStyle.scrollRow(this, actions, gapDp = 8),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        // FEAT-057 S4 : dossier des sous-titres illisible → la lecture reste possible, sans eux
        media?.subtitlesError?.let { error(col, folderMessage(it, "des sous-titres") + " Lecture possible sans sous-titres.") { showEpisodes() } }
        if (d.episodes.isEmpty()) {
            genericTitleList(col, d, showAllGeneric)
            return
        }
        val m = media
        val first = d.episodes.first().number
        col.addView(text("${d.shelfName} — ép. $first à ${d.episodes.last().number}", 15.5f, secondary = true))
        if (mediaError != null) error(col, folderMessage(mediaError, "des FLAC") + " Lecture possible avec le son du DVD en secours.") { showEpisodes() }
        rows = EpisodeRows.build(d.episodes, { e -> tracksOf(d, m, e) }, m?.subtitles.orEmpty(), resumes, watched, target.name)
        val lp = lastPlayed.get(target.key)
        val lv = ListView(this).apply {
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(10)
            Tv.styleList(this)
            setPadding(0, dp(6), 0, dp(12))
            clipToPadding = false
        }
        lv.adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(position: Int) = rows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = rows[position]
                val card: LinearLayout
                val holder: EpisodeCardHolder
                if (convertView is LinearLayout && convertView.tag is EpisodeCardHolder) {
                    card = convertView
                    holder = convertView.tag as EpisodeCardHolder
                } else {
                    val titleView = TextView(this@MainActivity).apply {
                        textSize = LightType.SUBTITLE
                        setTextColor(LightPalette.TEXT_PRIMARY)
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                    }
                    val badgeRowView = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val progressView = ThinProgressBar(this@MainActivity)
                    holder = EpisodeCardHolder(titleView, badgeRowView, progressView)
                    card = LightStyle.card(this@MainActivity, clickable = false).apply {
                        minimumHeight = dp(68)
                        tag = holder
                        addView(titleView)
                        addView(badgeRowView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(6)
                        })
                        addView(progressView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(LightType.PROGRESS_HEIGHT_DP)).apply {
                            topMargin = dp(8)
                        })
                    }
                }
                holder.title.text = row.title
                holder.badgeRow.removeAllViews()
                EpisodeBadges.forEpisode(row).forEachIndexed { idx, b ->
                    val v = LightStyle.badge(this@MainActivity, b)
                    val lpBadge = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    if (idx > 0) lpBadge.marginStart = dp(6)
                    holder.badgeRow.addView(v, lpBadge)
                }
                val frac = when {
                    row.resume != null -> {
                        val estDur = if (lp != null && lp.discId == d.discId && lp.episode == row.ref.episode && lp.durationMs > 0L) lp.durationMs else 24L * 60_000L
                        (row.resume!!.positionMs.toFloat() / estDur.toFloat()).coerceIn(0.05f, 0.95f)
                    }
                    row.watched -> 1f
                    else -> 0f
                }
                holder.progress.progress = frac
                holder.progress.visibility = if (frac > 0f) View.VISIBLE else View.GONE
                return card
            }
        }
        lv.setOnItemClickListener { _, _, i, _ -> openEpisode(rows[i].ref, rows[i].resume) }
        // FEAT-030b S4 + FEAT-042 S4 : appui long → reprise, depuis le début, vu/non vu, effacer reprise
        lv.setOnItemLongClickListener { _, _, i, _ ->
            val row = rows[i]
            val ep = row.ref.episode
            val p = row.resume
            val isWatched = watched?.isWatched(ep) == true
            val c = page(row.title)
            if (p != null) c.addView(button(p.label, accent = true) { openEpisode(row.ref, p) })
            c.addView(button("Depuis le début") { openEpisode(row.ref, null) })
            c.addView(button(if (isWatched) "Marquer comme non vu" else "Marquer comme vu") {
                watched?.toggle(ep)
                if (settings.progressSyncEnabled) syncProgress(manual = false)
                showEpisodes()
            })
            if (p != null) {
                c.addView(button("Effacer la reprise") {
                    resumes?.clear(ep)
                    if (lastPlayed.get(target.key)?.episode == ep) lastPlayed.clear(target.key)
                    if (settings.progressSyncEnabled) syncProgress(manual = false)
                    showEpisodes()
                })
            }
            c.addView(button("Retour") { showEpisodes() })
            screen = Screen.EPISODE_MENU
            true
        }
        col.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /**
     * FEAT-031a — écran du menu DVD natif (`libdvdnav` + fond MPEG-2 + clic tactile direct).
     * Dès qu'un titre d'épisode est lancé depuis le menu, [stopDvdMenu] libère immédiatement la session native
     * (0 thread, 0 requête, 0 impact CPU/GPU) et bascule vers `EpisodePlayer`.
     */
    private fun showDvdMenu() {
        val target = iso ?: return showLibrary()
        val d = disc ?: return showEpisodes()
        stopDvdMenu()
        CdMusic.stop()                                  // FEAT-061 S4
        screen = Screen.DVD_MENU
        gen++
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val frame = AspectFrame(this, 4f / 3f)
        val sv = SurfaceView(this)
        val spuView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        frame.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(spuView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(LightPalette.MENU_INFO_SCRIM)
            if (Tv.on) setPadding(dp(Tv.EDGE_H), dp(Tv.EDGE_V), dp(Tv.EDGE_H), dp(6)) else setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val info = text("Ouverture du menu DVD…", 16f).apply { setTextColor(Color.WHITE) }
        topBar.addView(button("Épisodes") { stopDvdMenu(); showEpisodes() })
        topBar.addView(button("Menu racine") { menuSession?.jumpRootMenu() })
        topBar.addView(info)
        root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
        setContentView(root)

        var videoW = 720
        var videoH = 480
        val t0 = SystemClock.elapsedRealtime()
        val pinned = offline.findPinned(target.key)
        val url = "https://www.googleapis.com/drive/v3/files/${target.key}?alt=media"
        val fetcher = if (pinned != null) FileRangeFetcher(pinned.isoFile) else DriveRangeFetcher(url, auth)
        val reader = BlockCachedReader(
            fetcher,
            if (pinned != null) pinned.isoFile.length() else target.size,
            onWarn = { LightLog.w(it) },
        )
        val audio = MenuAc3Audio().also { menuAudio = it }
        val genericMainTitles = if (d.episodes.isEmpty()) d.genericTitles().map { it.title }.toSet() else emptySet()
        val frameLock = Any()
        var lastYuv: java.nio.ByteBuffer? = null
        var lastW = 0
        var lastH = 0
        var firstFrameShown = false
        fun drawLastFrame() {
            val surf = sv.holder.surface
            if (surf == null || !surf.isValid) return
            synchronized(frameLock) {
                val buf = lastYuv ?: return
                if (lastW > 0 && lastH > 0) {
                    Mpeg2Native.nativeRenderSurface(surf, buf, lastW, lastH, lastW, (lastW + 1) / 2)
                }
            }
        }
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = drawLastFrame()
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = drawLastFrame()
            override fun surfaceDestroyed(holder: SurfaceHolder) {}
        })
        val session = DvdMenuSession(
            reader = reader,
            onFrame = { yuv, w, h ->
                videoW = w; videoH = h
                val need = w * h + 2 * ((w + 1) / 2) * ((h + 1) / 2)
                synchronized(frameLock) {
                    if (lastYuv == null || lastYuv!!.capacity() < need) {
                        lastYuv = java.nio.ByteBuffer.allocateDirect(need)
                    }
                    val dst = lastYuv!!
                    dst.clear()
                    val src = yuv.duplicate()
                    src.position(0).limit(need.coerceAtMost(src.capacity()))
                    dst.put(src)
                    dst.flip()
                    lastW = w; lastH = h
                }
                drawLastFrame()
                if (!firstFrameShown) {
                    firstFrameShown = true
                    main.post {
                        if (screen == Screen.DVD_MENU && menuSession?.buttons.isNullOrEmpty()) {
                            info.text = "  Annonces avant menu…"
                        }
                    }
                }
            },
            onAspect = { ratio ->
                main.post {
                    if (screen == Screen.DVD_MENU) frame.ratio = ratio
                }
            },
            onButtons = { btns, _ ->
                main.post {
                    if (screen != Screen.DVD_MENU) return@post
                    val ms = SystemClock.elapsedRealtime() - t0
                    if (btns.isNotEmpty()) {
                        info.text = "  Menu DVD (${btns.size} boutons · ${reader.fetchedBytes.get() shr 20} Mo)"
                        val rects = btns.joinToString(" ") { "#${it.id}[${it.x1},${it.y1}-${it.x2},${it.y2}]" }
                        LightLog.i("Menu DVD prêt en $ms ms : ${btns.size} boutons ($rects), ${reader.fetchedBytes.get() shr 20} Mo lus")
                    } else {
                        spuView.setImageBitmap(null)
                        info.text = if (menuSession?.playingBonus == true) "  Lecture du bonus…" else "  Annonces avant menu…"
                    }
                }
            },
            onSpu = { img, clut, btns, hi ->
                val clutArgb = DvdSpuDecoder.clutToArgb(clut)
                val active = btns.firstOrNull { it.id == hi }
                val pixels = if (active != null) img.withHighlight(active.x1, active.y1, active.x2, active.y2, clutArgb) else img.pixels
                val fullW = videoW.coerceAtLeast(img.x + img.width)
                val fullH = videoH.coerceAtLeast(img.y + img.height)
                val sx = img.x.coerceIn(0, fullW - 1)
                val sy = img.y.coerceIn(0, fullH - 1)
                val cw = minOf(img.width, fullW - sx)
                val ch = minOf(img.height, fullH - sy)
                val bmp = android.graphics.Bitmap.createBitmap(fullW, fullH, android.graphics.Bitmap.Config.ARGB_8888)
                if (cw > 0 && ch > 0) bmp.setPixels(pixels, 0, img.width, sx, sy, cw, ch)
                main.post {
                    if (screen == Screen.DVD_MENU) spuView.setImageBitmap(bmp)
                }
            },
            onAc3Frame = { frameBytes -> audio.feed(frameBytes) },
            shouldHandoffToEpisode = { title, chapter ->
                if (d.usDisc != null) d.usEpisodeAt(title, chapter) != null
                else if (d.episodes.isNotEmpty()) d.episodes.any { it.title == title } || title in 1..2
                else title in genericMainTitles
            },
            onTitleEntered = { title, chapter ->
                main.post {
                    if (screen != Screen.DVD_MENU) return@post
                    LightLog.i("Menu DVD → bascule vers titre $title ch. $chapter (libération libdvdnav + AC-3)")
                    stopDvdMenu()
                    val ref = episodeForTitle(d, title, chapter)
                    if (ref != null) openEpisode(ref, resumes?.get(ref.episode)) else showEpisodes()
                }
            },
            onError = { msg ->
                main.post {
                    if (screen != Screen.DVD_MENU) return@post
                    LightLog.e("Menu DVD erreur : $msg")
                    info.text = "  Menu DVD indisponible : $msg"
                }
            },
        )
        menuSession = session
        frame.setOnTouchListener { v, ev ->
            if (ev.action == android.view.MotionEvent.ACTION_UP && v.width > 0 && v.height > 0) {
                val dvdX = (ev.x * videoW / v.width).toInt().coerceIn(0, videoW - 1)
                val dvdY = (ev.y * videoH / v.height).toInt().coerceIn(0, videoH - 1)
                val hit = session.buttons.firstOrNull { it.contains(dvdX, dvdY) }
                LightLog.i("Menu DVD clic tactile ($dvdX, $dvdY) → ${hit?.let { "bouton #${it.id}" } ?: "hors bouton"}")
                session.tap(dvdX, dvdY)
            }
            true
        }
        session.start()
    }

    private fun stopDvdMenu() {
        menuSession?.close(waitMs = 0L)
        menuSession = null
        menuAudio?.close()
        menuAudio = null
    }

    private fun episodeForTitle(d: LightDisc, title: Int, chapter: Int): EpisodeRef? {
        if (d.usDisc != null) return d.usEpisodeAt(title, chapter)
        if (d.episodes.isNotEmpty()) {
            d.episodes.firstOrNull { it.title == title }?.let { return it }
            // Play All : chapitre 1..5 = 1er épisode, 6..10 = 2e épisode, etc.
            if (chapter >= 1) {
                val idx = ((chapter - 1) / 5).coerceIn(0, d.episodes.lastIndex)
                return d.episodes[idx]
            }
            return d.episodes.firstOrNull()
        }
        return d.allTitles().firstOrNull { it.title == title }?.ref
    }

    /** FEAT-034 / FEAT-092 S2 — télécharge l'ISO + les FLAC/SRT/catalogues via le service hors-ligne au premier plan. */
    private fun startOfflineDownload(target: CloudIso, d: LightDisc) {
        if (OfflineDownloads.activeKey != null) return
        val title = d.shelfName ?: target.name.substringAfterLast('/')
        val m = media
        val aux = ArrayList<Pair<String, Pair<Long, DriveRangeFetcher>>>()
        // FEAT-034 / FEAT-049 / FEAT-056 : FLAC et sous-titres de chaque épisode ou titre, catalogues
        if (m != null) for (f in OfflineFiles.list(
            refs = d.episodes.ifEmpty { d.allTitles().map { it.ref } },
            tracksOf = { tracksOf(d, m, it) },
            subtitlesOf = { subtitlesOf(it, target, m).values },
            catalogs = m.files.filter { CatalogMerger.isCatalogFileName(it.path.substringAfterLast('/')) && it.size < 4_000_000 },
        )) aux += f.name to (f.size to DriveRangeFetcher("https://www.googleapis.com/drive/v3/files/${f.key}?alt=media", auth))
        // FEAT-051 S6 / FEAT-053 : dos de la boîte, image du disque
        for (cf in BoxImage.entries.mapNotNull { boxImageFile(d, target, it) }.filter { it.size <= BackCover.MAX_BYTES }) {
            aux += cf.path.substringAfterLast('/') to (cf.size to DriveRangeFetcher("https://www.googleapis.com/drive/v3/files/${cf.key}?alt=media", auth))
        }
        LightLog.i("Hors-ligne début : $title (${target.size shr 20} Mo + ${aux.size} fichiers auxiliaires)")
        val isoFetcher = DriveRangeFetcher("https://www.googleapis.com/drive/v3/files/${target.key}?alt=media", auth)
        OfflineDownloads.start(
            context = this,
            store = offline,
            isoKey = target.key,
            title = title,
            isoName = target.name.substringAfterLast('/'),
            totalBytes = target.size,
            fetcher = isoFetcher,
            auxFiles = aux,
            version = target.obj.etag,
        )
        showEpisodes()
    }

    /** FEAT-035 — liste des titres d'un DVD hors catalogue DBZ (durée ≥ 60 s par défaut, bouton « Afficher tous »). */
    private fun genericTitleList(col: LinearLayout, d: LightDisc, showAll: Boolean) {
        val all = d.allTitles()
        val shown = if (showAll) all else d.genericTitles()
        if (shown.isEmpty()) {
            col.addView(text("Aucun titre lisible trouvé dans cet ISO (${d.label.ifEmpty { "vide" }})", 20f))
            return
        }
        val name = d.shelfName ?: "DVD : ${d.label.ifEmpty { iso?.name?.substringAfterLast('/') ?: "" }}"
        col.addView(text("$name — ${shown.size} titre(s)", 17f))
        if (!showAll && all.size > shown.size) {
            col.addView(button("Afficher tous les titres (${all.size})") {
                val c = page(iso?.name?.substringAfterLast('/') ?: d.label, back = true)
                genericTitleList(iso?.let { withBackCover(c, d, it) } ?: c, d, showAll = true)
            })
        }
        val labels = shown.map { t ->
            val rp = resumes?.get(t.title)
            val status = rp?.label ?: if (watched?.isWatched(t.title) == true) "Vu" else null
            val vf = tracksOf(d, media, t.ref).joinToString("") { it.shortLabel + " · " }
            val langs = vf + t.audioTracks.filter { it.codec.supported }.joinToString(" · ") { it.label }.ifEmpty { "aucune piste audio supportée" }
            val ratio = if (t.aspect > 1.5f) "16:9" else "4:3"
            val st = iso?.let { subtitlesOf(t.ref, it, media).keys }.orEmpty()
            "${t.ref.fullLabel} (${t.durationLabel}, ${t.chapters} chap., $ratio)" + (status?.let { " — $it" } ?: "") + "\n$langs" +
                if (st.isEmpty()) "" else " · ST " + st.joinToString(" ") { EpisodeSubtitles.label(it) }
        }
        val lv = list(col, labels) { i -> openEpisode(shown[i].ref, resumes?.get(shown[i].title)) }
        lv.setOnItemLongClickListener { _, _, i, _ ->
            val t = shown[i]
            val p = resumes?.get(t.title)
            val c = page(t.ref.fullLabel)
            if (p != null) c.addView(button(p.label) { openEpisode(t.ref, p) })
            c.addView(button("Depuis le début") { openEpisode(t.ref, null) })
            c.addView(button("Retour") { showEpisodes() })
            screen = Screen.EPISODE_MENU
            true
        }
    }

    /** FEAT-030d / FEAT-049 — sous-titres externes : par numéro d'épisode (volume DBZ), par ISO et titre (autre DVD). */
    private fun subtitlesOf(ref: EpisodeRef, target: CloudIso, m: FolderMedia?): Map<String, CloudFile> =
        EpisodeSubtitles.forRef(ref, target.name, m?.subtitles.orEmpty())

    /** FLAC manquants déjà signalés au journal. */
    private val missingFlacs = HashSet<String>()

    private fun tracksOf(d: LightDisc, m: FolderMedia?, e: EpisodeRef): List<EpisodeTrack> {
        m ?: return emptyList()
        // FEAT-056 : titre d'un DVD de films → catalogue du disque, par n° de titre
        if (e.generic) return FilmTracks.forTitle(m.catalog, d.discId, d.label, e.title, m.flacs) { name ->
            if (missingFlacs.add(name)) LightLog.w("FLAC du catalogue absent du dossier (${e.label}) : $name")
        }
        return EpisodeTracks.forRef(e, m.catalog, d.discId, d.label, d.volume, m.flacs)
    }

    private fun flacListing() = listingOf(flacFolderId())

    /**
     * FEAT-030d S4 / correction 3 — liste du dossier des FLAC plus vieille que 60 s : relue en arrière-plan, la liste des
     * épisodes est refaite si elle a changé (SRT déposé pendant que l'appli tourne) ; rien ne bloque l'ouverture.
     */
    private fun refreshMediaIfStale(target: CloudIso) {
        refreshIfStale(target, flacListing(), "des FLAC") { it.files }
        if (subtitleFolderId() != flacFolderId()) refreshIfStale(target, listingOf(subtitleFolderId()), "des sous-titres") { it.subtitleFiles }
    }

    private fun refreshIfStale(target: CloudIso, listing: CachedListing, which: String, shown: (FolderMedia) -> List<CloudFile>) {
        if (!listing.stale()) return
        refreshListing(listing, {}) { r ->
            r.onFailure { LightLog.w("Dossier $which non relu : ${DriveBrowser.message(it)}") }
            r.onSuccess { l ->
                if (disc == null || screen != Screen.EPISODES || iso !== target) return@onSuccess
                val known = media?.let(shown)
                if (known === l.media) return@onSuccess
                // liste changée : la liste des épisodes est refaite (médias relus hors du fil principal par showEpisodes)
                if (known?.map { it.key to it.etag } != l.media.map { it.key to it.etag }) {
                    LightLog.i("Dossier $which relu : liste des épisodes refaite"); showEpisodes()
                }
            }
        }
    }

    /**
     * FEAT-030b Q2 / FEAT-030d — catalogues (`*.catalog.json` + embarqué) et FLAC du dossier des FLAC et de ses
     * sous-dossiers, d'après [listing] (déjà lu) ; sous-titres de leur dossier (FEAT-057, par défaut le même) ; catalogues gardés sur disque (`CloudMediaCache`, ETag).
     */
    private fun loadMedia(d: LightDisc, listing: FolderListing): FolderMedia {
        val t0 = SystemClock.elapsedRealtime()
        val files = listing.media
        // FEAT-057 : dossier des sous-titres illisible → FLAC et catalogues servis quand même
        val subListing = if (subtitleFolderId() == flacFolderId()) Result.success(listing)
            else listingOf(subtitleFolderId()).let { l -> runCatching { l.peek() ?: l.get() } }
        val subFiles = subListing.getOrNull()?.media.orEmpty()
        subListing.onFailure { LightLog.e("Dossier des sous-titres : ${DriveBrowser.message(it)}") }
        LibraryMemory.media?.takeIf { subListing.isSuccess && it.files === files && it.subtitleFiles === subFiles && it.folderId == flacFolderId() }
            ?.let { return it }
        val cache = mediaCache(flacFolderId())
        val flacs = files.filter { it.path.endsWith(".flac", ignoreCase = true) }.map { FlacFile(it.key, it.path, it.size) }
        val subs = EpisodeSubtitles.readable(subFiles)
        val catalogs = files.filter { CatalogMerger.isCatalogFileName(it.path.substringAfterLast('/')) && it.size < 4_000_000 }
            .mapNotNull { f -> runCatching { f.path to cache.fetch(f, 4_000_000).readText(Charsets.UTF_8) }
                .onFailure { LightLog.w("Catalogue ${f.path.substringAfterLast('/')} illisible : ${DriveBrowser.message(it)}") }.getOrNull() }
        val embedded = runCatching { assets.open(LightCatalog.EMBEDDED).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()
        val merged = LightCatalog.merge(catalogs, embedded)
        merged.errors.forEach { LightLog.w("Catalogue : $it") }
        val discEntry = merged.catalog.findDisc(d.discId, d.label) ?: merged.catalog.findDiscByVolume(d.volume)
        LightLog.i("FLAC du dossier : ${flacs.size} ; sous-titres : ${subs.size} ; catalogues : ${merged.loadedSources.size} (${catalogs.size} du dossier) ; " +
            "disque ${if (discEntry != null) "au catalogue (${discEntry.episodes.size} épisodes)" else "absent des catalogues"} ; " +
            "liste ${(System.currentTimeMillis() - flacListing().readAtMs) / 1000} s ; ${SystemClock.elapsedRealtime() - t0} ms")
        return FolderMedia(merged.catalog, flacs, subs, files, flacFolderId(), subFiles, subListing.exceptionOrNull())
            .also { if (it.subtitlesError == null) LibraryMemory.media = it }
    }

    // --- lecture ---------------------------------------------------------------------------------------------

    /**
     * FEAT-030b S1 / S7 — ouvre l'épisode : pistes FLAC (catalogue puis nom de fichier), piste jouée (reprise, sinon
     * réglage), chronologie et chapitres, puis lecture à [resume] ou au début. FEAT-030d : [next] = épisode enchaîné
     * (même piste, mêmes sous-titres que le précédent) ; sous-titres préchargés.
     */
    private fun openEpisode(ref: EpisodeRef, resume: ResumePoint?, next: AfterEpisode.Next? = null) {
        val d = disc ?: return
        val src = source ?: return
        val target = iso ?: return
        val m = media
        val tracks = tracksOf(d, m, ref)
        val dvdAudio = d.dvdAudioTracks(ref).filter { it.codec.supported }
        val aspect = d.aspectOf(ref)
        if (tracks.isEmpty() && dvdAudio.isEmpty()) {
            val rawAudio = d.dvdAudioTracks(ref)
            val why = if (rawAudio.any { it.codec == io.github.manadthan.lmplight.core.DvdAudioCodec.DTS })
                "Piste audio DTS non supportée sur cet appareil."
            else "Aucune piste audio (FLAC ou AC-3/MP2/LPCM) trouvée pour ${ref.label}."
            LightLog.w("Pas de piste audio pour ${ref.label} ($why)")
            val col = page(ref.label)
            col.addView(text(why, 20f))
            col.addView(button("Retour") { showEpisodes() })
            col.addView(button("Réglages") { showSettings() })
            screen = Screen.EPISODE_MENU
            return
        }
        // FEAT-056, FEAT-058 : FLAC ou piste du DVD (épisode enchaîné : la même ; sinon reprise, sinon préférence)
        val savedAudio = if (next != null) next.trackId else resume?.trackId
        val startAudio = if (tracks.isNotEmpty()) FilmAudio.start(tracks, dvdAudio, savedAudio, settings.trackPref)
            else if (ref.us != null) FilmAudio.startDvd(dvdAudio, savedAudio)
            else if (Tv.on) FilmAudio.startFrench(dvdAudio, savedAudio) else null
        val chosen: EpisodeTrack? = startAudio?.track
        val subs = subtitlesOf(ref, target, m)
        val subLang = if (next != null) NextEpisode.subtitle(subs, next) else settings.startSubtitle(subs)
        if (chosen != null) {
            LightLog.i("Pistes ${if (ref.generic) ref.label else "ép. ${ref.number}"} : " + tracks.joinToString { "${it.id} (${if (it.fromCatalog) "catalogue" else "nom"})" } +
                " → ${chosen.id} ; sous-titres : ${subs.keys.joinToString(" ") { EpisodeSubtitles.label(it) }.ifEmpty { "aucun" }} → ${EpisodeSubtitles.label(subLang)}" +
                if (next != null) " (enchaîné)" else "")
        } else {
            LightLog.i("Audio DVD ${ref.label} : ${dvdAudio.joinToString { it.label }} ; ratio=${if (aspect > 1.5f) "16:9" else "4:3"} ; " +
                "sous-titres : ${subs.keys.joinToString(" ") { EpisodeSubtitles.label(it) }.ifEmpty { "aucun" }} → ${EpisodeSubtitles.label(subLang)}")
        }
        val decoders = Diagnostics.decoders()
        // FEAT-030a2 S2 / S4 : MediaCodec s'il existe, sinon le décodeur intégré, sinon le message (pas d'écran noir)
        val choice = VideoDecoderRule.choose(decoders, Mpeg2Native.status, Tv.on)
        if (choice is VideoDecoderChoice.Unavailable) {
            LightLog.e("${choice.message} : ${ref.label} non lu (aucun décodeur video/mpeg2 MediaCodec)")
            val col = page(ref.label)
            col.addView(text(choice.message, 20f))
            col.addView(LightStyle.scrollRow(this, listOf(
                button(getString(R.string.action_back), accent = true) { onBackPressed() },
                button(getString(R.string.action_view_decoders)) { showDecoders() },
            )))
            screen = Screen.PLAYER
            return
        }
        LightLog.i("Décodeurs MPEG-2 : " + (decoders.filter { it.mime == "video/mpeg2" }
            .joinToString { "${it.name} (${DecoderRule.kind(it)})" }.ifEmpty { "aucun MediaCodec" }) + " → " + choice.log)
        val col = page(ref.label)
        col.addView(text("Préparation (cellules, packs NAV)…", 16f))
        screen = Screen.PLAYER
        val t0 = SystemClock.elapsedRealtime()
        val dvdSpu = d.dvdSpuTracks(ref)
        val spuClut = d.spuClutOf(ref)
        val now = Playing(ref, tracks, subs, dvdSpu)
        preloadSubtitles(now)
        background({
            val etag = target.etag ?: ""
            val cachedEp = runCatching { discCache.loadTimeline(target.key, etag, target.size, ref) }.getOrNull()
            val tl: EpisodeTimeline
            val seq: SequenceInfo?
            val fromCache: Boolean
            if (cachedEp != null) {
                tl = cachedEp.timeline
                seq = cachedEp.sequence
                fromCache = true
            } else {
                val cells = d.cells(ref)
                val firstSector = cells.firstOrNull()?.firstSector
                val headBytes = java.util.concurrent.atomic.AtomicReference<ByteArray?>()
                tl = EpisodeTimeline.build(cells, parallel = 6) { s ->
                    if (s == firstSector) src.read(s * SECTOR, 4 * SECTOR).also { headBytes.set(it) }
                    else src.read(s * SECTOR, SECTOR)
                }
                seq = headBytes.get()?.let { EpisodeTimeline.probeSequence(tl, it) }
                fromCache = false
                runCatching {
                    discCache.saveTimeline(target.key, etag, target.size, ref, tl, seq)
                    discCache.saveDisc(d.toCachedDisc(target.key, etag, target.size))
                }
            }
            // FEAT-050 : table de temps et VOBU de l'IFO (déjà en mémoire) pour des sauts précis ; sans elles, prorata
            val tables = runCatching { d.seekTables(ref) }.getOrDefault(emptyList())
            tl.attach(tables)
            LightLog.i("Sauts ${ref.label} : table=${tables.sumOf { it.entries.size }} repères, segments=${tables.sumOf { it.vobus.size }}")
            val chapters = EpisodeChapters.of(tl, d.cellChapters(ref), ref.generic)
            LightLog.i("${ref.label} : ${tl.cells.size} cellules, chronologie${if (fromCache) " (cache disque)" else ""} en ${SystemClock.elapsedRealtime() - t0} ms" +
                if (dvdSpu.isNotEmpty()) ", ${dvdSpu.size} piste(s) VOBSUB (${dvdSpu.joinToString { it.label }})" else "")
            Triple(tl, chapters, seq)
        }) { r ->
            r.onSuccess { (tl, chapters, seq) ->
                now.chapters = chapters
                now.subtitleLang = subLang
                // FEAT-037 Q1/Q2/Q3 : SRT prioritaire ; sinon auto-sélection VOBSUB sur la langue préférée (Aucun si null)
                if (subLang == null && settings.subtitleLang != null && dvdSpu.isNotEmpty()) {
                    now.activeVobSub = dvdSpu.firstOrNull { it.lang.equals(settings.subtitleLang, ignoreCase = true) }
                }
                playing = now
                startPlayer(ref, tl, chapters, chosen, Jumps.resume(resume, chapters), target, choice, SystemClock.elapsedRealtime() - t0, seq, dvdAudio, aspect, spuClut,
                    startAudio?.dvdIndex)
            }.onFailure { e ->
                LightLog.e("Préparation de ${ref.label} : ${DriveBrowser.message(e)}")
                val c = page(ref.label)
                error(c, DriveBrowser.message(e)) { openEpisode(ref, resume, next) }
            }
        }
    }

    /** FEAT-030d S3 / FEAT-034 — sous-titres lus depuis `media/` local si épinglé, sinon cache disque Drive. */
    private fun preloadSubtitles(p: Playing) {
        val localDir = iso?.let { offline.findPinned(it.key)?.mediaDir }
        val cache = if (localDir == null) mediaCache(subtitleFolderId()) else null
        for ((lang, f) in p.subtitleFiles) side.execute {
            val r = runCatching {
                val localFile = localDir?.let { File(it, f.path.substringAfterLast('/')) }?.takeIf { it.isFile }
                val bytes = localFile?.readBytes() ?: cache!!.fetch(f, 4_000_000).readBytes()
                SrtParser.parse(bytes)
            }
            main.post {
                r.onSuccess { parsed ->
                    if (parsed.ignored > 0) LightLog.w("Sous-titres ${p.ref.label} ${EpisodeSubtitles.label(lang)} : ${parsed.ignored} réplique(s) illisible(s) ignorée(s)")
                    LightLog.i("Sous-titres ${p.ref.label} ${EpisodeSubtitles.label(lang)} : ${parsed.cues.size} répliques (${parsed.charset})")
                    p.loaded[lang] = SubtitleTrack(lang, parsed.cues)
                    if (playing === p && p.subtitleLang == lang && subtitles?.track?.lang != lang) subtitles?.show(p.loaded[lang])
                }.onFailure { e ->
                    LightLog.e("Sous-titres ${p.ref.label} ${EpisodeSubtitles.label(lang)} illisibles : ${DriveBrowser.message(e)}")
                    p.failedSubs += lang
                }
            }
        }
    }

    private var vobSubView: ImageView? = null
    private var lastTimedSpu: io.github.manadthan.lmplight.core.TimedSpu? = null

    private fun startPlayer(ref: EpisodeRef, tl: EpisodeTimeline, chapters: EpisodeChapters, track: EpisodeTrack?, startMs: Long,
                            target: CloudIso, choice: VideoDecoderChoice, openMs: Long, initialSequence: SequenceInfo? = null,
                            dvdAudioTracks: List<io.github.manadthan.lmplight.core.DvdAudioTrack> = emptyList(),
                            aspect: Float = 4f / 3f,
                            spuClut: IntArray = IntArray(16), dvdAudioIndex: Int? = null) {
        OfflineDownloads.paused = true                 // FEAT-034 S3 : zéro impact sur la lecture
        val pinned = offline.findPinned(target.key)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val frame = AspectFrame(this, aspect)
        // FEAT-030e + FEAT-038 : bannière discrète en pilule sombre en haut si repli auto
        val notice = text("", 15.5f).apply {
            setTextColor(LightPalette.TEXT_PRIMARY); gravity = Gravity.CENTER
            background = LightStyle.roundedBg(this@MainActivity, LightPalette.HUD_PILL_BG, radiusDp = 20, strokeColor = LightPalette.BORDER)
            setPadding(dp(18), dp(8), dp(18), dp(8)); visibility = View.GONE
        }
        // FEAT-030e : LightVideoView (GLES 3.0 : SMPTE, désentrelacement auto, filtres d'image) si shaders GPU activés
        val surface: SurfaceView = if (choice is VideoDecoderChoice.Integrated && settings.shadersEnabled) {
            LightVideoView(this, settings.imageProfile, settings.aspectMode, settings.anime4kLevel, settings.strongGrain, settings.autoFallback, diagLowBudget = settings.diagLowBudget, pacedDisplay = settings.pacedDisplay, displayAspect = aspect) { msg ->
                // FEAT-102 S4 : le niveau qui tient sur cet appareil est gardé pour les lectures suivantes
                (glView as? LightVideoView)?.let { settings.anime4kLevel = it.activeLevel }
                notice.text = msg
                notice.visibility = View.VISIBLE
                main.postDelayed({ notice.visibility = View.GONE }, 5_000)
            }.also { glView = it }
        } else SurfaceView(this)
        currentDisplayAspect = aspect
        frame.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // FEAT-037 S5 / FEAT-041 S3 : surcouche bitmap VOBSUB alignée SMPTE dans le cadre vidéo (4:3 ou 16:9)
        val vobView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        vobSubView = vobView
        lastTimedSpu = null
        frame.addView(vobView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // FEAT-041 S1 : ligne de séparation interactive avant/après (Puriste | Profil actif)
        splitOverlay = if (surface is LightVideoView) {
            SplitDividerOverlay(this) { f -> surface.setSplitCompare(true, f) }.apply {
                visibility = View.GONE
                rightLabel = surface.activeProfile.label
            }.also { div ->
                frame.addView(div, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                surface.onSplitStateChanged = { on ->
                    div.rightLabel = surface.activeProfile.label
                    div.fraction = surface.currentSplitFraction
                    div.visibility = if (on) View.VISIBLE else View.GONE
                }
            }
        } else null
        root.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        root.addView(notice, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(16)
        })
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setBackgroundColor(LightPalette.HUD_SCRIM)
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
        }
        val overlayText = text("", 20f).apply { setTextColor(LightPalette.TEXT_PRIMARY); gravity = Gravity.CENTER }
        overlay.addView(overlayText)
        playerCard = overlay
        val bar = PlayerBar(root, ref.label)
        root.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // FEAT-030c S3 / S5 + FEAT-038 : pilule « Mise en mémoire… n % » au centre
        val buffering = text("", 17f).apply {
            setTextColor(LightPalette.TEXT_PRIMARY); gravity = Gravity.CENTER
            background = LightStyle.roundedBg(this@MainActivity, LightPalette.HUD_PILL_BG, radiusDp = 22, strokeColor = LightPalette.BORDER)
            setPadding(dp(20), dp(10), dp(20), dp(10)); visibility = View.GONE
        }
        root.addView(buffering, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)
        CdMusic.stop()                                  // FEAT-061 S4
        val p = EpisodePlayer(this, surface, "ép. ${ref.number} (${disc?.shelfName ?: "DVD"})", choice, object : EpisodePlayer.Listener {
            override fun onError(message: String, flacFailed: Boolean, reconnect: Boolean) {
                buffering.visibility = View.GONE
                overlay.removeAllViews(); overlay.addView(overlayText)
                overlayText.text = message
                val now = playing
                val current = player?.track
                val actions = ArrayList<View>()
                if (flacFailed && now != null && current != null) {
                    // S8 : la piste illisible n'est plus proposée ; l'autre l'est
                    now.failed += current.id
                    now.tracks.filter { it.id !in now.failed }.forEach { t ->
                        actions += button("Écouter ${t.shortLabel}", accent = true) { overlay.visibility = View.GONE; player?.retryWith(t) }
                    }
                    now.dvdChoices(player).forEachIndexed { i, a -> actions += button("Écouter ${a.label}", accent = true) { overlay.visibility = View.GONE; player?.switchToDvd(i) } }
                } else if (reconnect) {
                    // FEAT-030c S6 : accès révoqué → reconnexion (la position est gardée par la reprise)
                    actions += button("Se reconnecter", accent = true) { saveResume(); stopPlayer(); showSignIn() }
                } else {
                    actions += button("Réessayer", accent = true) { overlay.visibility = View.GONE; player?.retry() }
                    // FEAT-056 S8 : VF d'un film injoignable → son du DVD
                    if (current != null) now?.dvdChoices(player)?.forEachIndexed { i, a -> actions += button("Écouter ${a.label}") { overlay.visibility = View.GONE; player?.switchToDvd(i) } }
                }
                actions += button("Retour") { onBackPressed() }
                overlay.addView(LightStyle.scrollRow(this@MainActivity, actions, gapDp = 12, centered = true),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
                overlay.visibility = View.VISIBLE
                bar.hide()
                focus?.enter(overlay)
            }
            override fun onEnded() { episodeEnded(root, overlay, bar) }
            override fun onNoSound(formats: String) {
                player?.pause()
                overlay.removeAllViews(); overlay.addView(overlayText)
                overlayText.text = "Le son de ce disque ($formats) n'est pas lisible sur cet appareil."
                overlay.addView(LightStyle.scrollRow(this@MainActivity, listOf(
                    button("Retour", accent = true) { onBackPressed() },
                    button("Continuer sans le son") { overlay.visibility = View.GONE; player?.play() },
                ), gapDp = 12, centered = true),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
                overlay.visibility = View.VISIBLE
                bar.hide()
                focus?.enter(overlay)
            }
            override fun onBuffering(percent: Int?) {
                if (percent == null) buffering.visibility = View.GONE
                else { buffering.text = "Mise en mémoire… $percent %"; buffering.visibility = View.VISIBLE }
            }
        }, film = playing?.isFilm == true)
        player = p
        // FEAT-030d S3 : sous-titres sur l'image 4:3, position = horloge FLAC convertie sur l'axe vidéo
        val subs = SubtitleOverlay(frame, { p.positionMs }, { p.player.isPlaying })
        subs.setSize(settings.subtitleSize)
        subtitles = subs
        playing?.let { now -> now.subtitleLang?.let { lang -> now.loaded[lang]?.let(subs::show) } }
        bar.attach(p, chapters)
        activePlayerBar = bar
        activeChapters = chapters
        playerLocked = false
        // FEAT-039 S1 / S2 : pilule d'indication geste (±10 s, luminosité, volume) et bouton Déverrouiller
        val gesturePill = text("", 18f, bold = true).apply {
            setTextColor(LightPalette.TEXT_PRIMARY); gravity = Gravity.CENTER
            background = LightStyle.roundedBg(this@MainActivity, LightPalette.HUD_PILL_BG, radiusDp = 22, strokeColor = LightPalette.ACCENT)
            setPadding(dp(20), dp(10), dp(20), dp(10)); visibility = View.GONE
        }
        root.addView(gesturePill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val hideGesturePill = Runnable { gesturePill.visibility = View.GONE }
        fun showGesture(msg: String, autoHideMs: Long = 900L) {
            main.removeCallbacks(hideGesturePill)
            gesturePill.text = msg
            gesturePill.visibility = View.VISIBLE
            if (autoHideMs > 0L) main.postDelayed(hideGesturePill, autoHideMs)
        }
        bar.onNotify = { msg -> showGesture(msg, autoHideMs = 1_800L) }
        val gestures = PlayerGestureEngine(resources.displayMetrics.density)
        val audioMgr = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        lateinit var unlockBtn: Button
        val hideUnlock = Runnable { unlockBtn.visibility = View.GONE }
        unlockBtn = button("Déverrouiller", accent = true, iconRes = R.drawable.ic_hud_lock) {
            gestures.locked = false
            playerLocked = false
            bar.setLocked(false)
            main.removeCallbacks(hideUnlock)
            unlockBtn.visibility = View.GONE
            bar.show()
        }.apply { visibility = View.GONE }
        root.addView(unlockBtn, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(28)
        })
        bar.onLockRequested = {
            gestures.locked = true
            playerLocked = true
            bar.setLocked(true)
            bar.hide()
            main.removeCallbacks(hideUnlock)
            unlockBtn.visibility = View.VISIBLE
            main.postDelayed(hideUnlock, 3_000)
        }
        root.setOnTouchListener { v, ev ->
            if (overlay.visibility == View.VISIBLE) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val curBright = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
                    val maxVol = (audioMgr?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
                    val curVol = (audioMgr?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 7).toFloat() / maxVol
                    gestures.onDown(ev.x, ev.y, v.width.toFloat(), v.height.toFloat(), curBright, curVol)
                }
                MotionEvent.ACTION_MOVE -> when (val act = gestures.onMove(ev.x, ev.y, v.width.toFloat(), v.height.toFloat())) {
                    is GestureAction.DragBrightness -> {
                        val lp = window.attributes
                        lp.screenBrightness = act.fraction
                        window.attributes = lp
                        showGesture("Luminosité ${(act.fraction * 100).toInt()} %", autoHideMs = 0L)
                    }
                    is GestureAction.DragVolume -> {
                        val maxVol = (audioMgr?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
                        audioMgr?.setStreamVolume(AudioManager.STREAM_MUSIC, (act.fraction * maxVol).toInt().coerceIn(0, maxVol), 0)
                        showGesture("Volume ${(act.fraction * 100).toInt()} %", autoHideMs = 0L)
                    }
                    else -> Unit
                }
                MotionEvent.ACTION_UP -> when (val act = gestures.onUp(ev.x, ev.y, v.width.toFloat(), SystemClock.elapsedRealtime())) {
                    GestureAction.ToggleHud -> bar.toggle()
                    GestureAction.ShowUnlockHint -> {
                        main.removeCallbacks(hideUnlock)
                        unlockBtn.visibility = View.VISIBLE
                        main.postDelayed(hideUnlock, 3_000)
                    }
                    is GestureAction.DoubleTapSeek -> {
                        val targetMs = if (act.deltaSec < 0) Jumps.back10(p.positionMs, chapters) else Jumps.forward10(p.positionMs, chapters)
                        p.seekTo(targetMs, if (act.deltaSec < 0) JumpKind.BACK10 else JumpKind.FORWARD10)
                        subtitles?.refresh()
                        val sign = if (act.cumulativeSec > 0) "+" else "−"
                        showGesture("$sign${kotlin.math.abs(act.cumulativeSec)} s")
                    }
                    GestureAction.DragEnd -> {
                        main.removeCallbacks(hideGesturePill)
                        main.postDelayed(hideGesturePill, 500)
                    }
                    else -> Unit
                }
                MotionEvent.ACTION_CANCEL -> gestures.reset()
            }
            true
        }
        val hasDvdSpu = playing?.dvdSpuTracks?.isNotEmpty() == true
        p.play(tl, chapters, "https://www.googleapis.com/drive/v3/files/${target.key}?alt=media", auth, track, startMs, openMs, initialSequence,
            dvdAudioTracks = dvdAudioTracks, dvdAudioIndex = dvdAudioIndex, localIsoFile = pinned?.isoFile, localMediaDir = pinned?.mediaDir,
            spuClut = spuClut, hasDvdSpu = hasDvdSpu)
        if (sessionSpeed != PlaybackSpeed.NORMAL) p.setPlaybackSpeed(sessionSpeed.factor)
        bar.show()
    }

    /**
     * FEAT-030d S5 — fin de l'épisode (après l'aperçu) : « Vu », puis carte « Épisode N dans 5 s » + « Annuler » ; sans
     * action, l'épisode suivant du volume démarre au début avec la même piste et les mêmes sous-titres ; fin du volume,
     * enchaînement désactivé ou « Annuler » → liste des épisodes (FEAT-030 Q12).
     */
    private fun episodeEnded(root: FrameLayout, overlay: LinearLayout, bar: PlayerBar) {
        val now = playing
        saveResume()
        now?.let { watched?.mark(it.ref.episode) }
        if (sleepTimer.isEndOfEpisode) {
            sleepTimer.clear()
            LightLog.i("Minuteur de sommeil : fin de l'épisode atteinte, arrêt sans enchaînement")
            stopPlayer(); showEpisodes(); return
        }
        val d = disc
        val decision = if (now == null || d == null) AfterEpisode.ToList
            else NextEpisode.after(now.ref, d.episodes, settings.autoplay, player?.let { it.track?.id ?: now.dvdChoices(it).getOrNull(it.dvdAudioIndex)?.let(FilmAudio::idOf) }, now.subtitleLang)
        LightLog.i("Fin de l'épisode ${now?.ref?.number} → " + when (decision) {
            is AfterEpisode.Next -> "épisode ${decision.ref.number} dans ${NextEpisode.COUNTDOWN_S} s"
            AfterEpisode.ToList -> "liste des épisodes"
        })
        if (decision !is AfterEpisode.Next) { stopPlayer(); showEpisodes(); return }
        bar.hide()
        subtitles?.show(null)
        overlay.removeAllViews()
        val card = LightStyle.card(this).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(28), dp(22), dp(28), dp(22))
        }
        val label = text("", 22f, bold = true).apply { setTextColor(LightPalette.TEXT_PRIMARY); gravity = Gravity.CENTER }
        card.addView(label)
        val actions = listOf(
            button("Annuler") { LightLog.i("Enchaînement annulé"); cancelCountdown(); stopPlayer(); showEpisodes() },
            button("Lire maintenant", accent = true, iconRes = R.drawable.ic_hud_play) { cancelCountdown(); playNext(decision) }.also { Tv.mark(it, "suivant", Tv.ACTION) },
        )
        card.addView(LightStyle.scrollRow(this, actions, gapDp = 12, centered = true),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
        overlay.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        overlay.visibility = View.VISIBLE
        focus?.enter(overlay)
        var left = NextEpisode.COUNTDOWN_S
        val tick = object : Runnable {
            override fun run() {
                if (left <= 0) { countdown = null; playNext(decision); return }
                label.text = "Épisode ${decision.ref.number} dans $left s"
                left--
                main.postDelayed(this, 1_000)
            }
        }
        countdown = tick
        tick.run()
    }

    private fun playNext(next: AfterEpisode.Next) {
        stopPlayer()
        openEpisode(next.ref, null, next)
    }

    private fun cancelCountdown() { countdown?.let { main.removeCallbacks(it) }; countdown = null }

    /**
     * FEAT-030b Q3 / FEAT-038 S4 / FEAT-039 S2–S3 — HUD lecteur cinéma en surimpression (masqué après 3,5 s, fondu 180 ms) :
     * bandeau supérieur (Retour + titre + cadenas), panneau inférieur en dégradé avec curseur à repères de chapitres,
     * icônes vectorielles et pilules Piste / Sous-titres / Chapitres / Image / Menu.
     */
    private inner class PlayerBar(root: FrameLayout, episodeTitle: String) {
        var onLockRequested: (() -> Unit)? = null
        var onNotify: ((String) -> Unit)? = null
        private var locked = false
        private val topBar = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = LightStyle.hudGradient(topToBottom = true)
            if (Tv.on) setPadding(dp(Tv.EDGE_H), dp(Tv.EDGE_V), dp(Tv.EDGE_H), dp(22)) else setPadding(dp(16), dp(14), dp(16), dp(22))
            visibility = View.GONE
            isClickable = true
            if (Tv.on) isFocusable = false
        }
        private val panel = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            background = LightStyle.hudGradient(topToBottom = false)
            if (Tv.on) setPadding(dp(Tv.EDGE_H), dp(24), dp(Tv.EDGE_H), dp(Tv.EDGE_V)) else setPadding(dp(18), dp(24), dp(18), dp(14))
            visibility = View.GONE
            isClickable = true
            if (Tv.on) isFocusable = false
        }
        private val time = text("", 15f).apply {
            setTextColor(LightPalette.TEXT_PRIMARY)
            typeface = android.graphics.Typeface.MONOSPACE
        }
        private val seek = ChapterSeekBar(this@MainActivity).also { LightStyle.styleSeekBar(it) }
        private val buttons = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        private val choices = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        private val choicesScroll = android.widget.HorizontalScrollView(this@MainActivity).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
            visibility = View.GONE
            addView(choices, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        private var choicesKind = ""
        private lateinit var pause: ImageButton
        private lateinit var trackButton: Button
        private lateinit var subButton: Button
        private var imageButton: Button? = null
        private lateinit var speedButton: Button
        private lateinit var sleepButton: Button
        private var currentSkipTargetMs: Long? = null
        /** FEAT-043 S2 — pilule contextuelle flottante « Passer l'intro → » / « Passer le générique → ». */
        private val skipPill = button("", accent = true) {
            val pl = p ?: return@button
            val target = currentSkipTargetMs ?: return@button
            val lbl = currentSkipLabel
            pl.seekTo(target, JumpKind.NEXT_CHAPTER)
            render(target)
            subtitles?.refresh()
            currentSkipTargetMs = null
            skipPillVisibility(false)
            LightLog.i("Saut générique : $lbl → ${Jumps.clock(target)}")
        }.apply { visibility = View.GONE }
        private var currentSkipLabel = ""
        private var dragging = false
        private var visible = false
        private var p: EpisodePlayer? = null
        private var chapters: EpisodeChapters? = null
        private val hide = Runnable { if (p?.isPlaying == true && !dragging) hide() }
        private val vobTick = object : Runnable {
            override fun run() {
                val pl = p ?: return
                if (player !== pl || playing?.activeVobSub == null) return
                renderVobSub(pl)
                main.postDelayed(this, 150)
            }
        }

        private fun syncVobTick() {
            main.removeCallbacks(vobTick)
            val pl = p ?: return
            if (player === pl && playing?.activeVobSub != null) main.post(vobTick)
        }
        private val update = object : Runnable {
            override fun run() {
                val pl = p ?: return
                if (player !== pl) return
                val nowMs = SystemClock.elapsedRealtime()
                // FEAT-043 S3 : vérification minuteur de sommeil (active même HUD masqué)
                if (sleepTimer.isExpired(nowMs)) {
                    sleepTimer.clear()
                    pl.pause()
                    sleepButton.text = "Minuterie"
                    onNotify?.invoke("Minuteur de sommeil : lecture en pause")
                    LightLog.i("Minuteur de sommeil expiré : lecture en pause")
                } else {
                    sleepButton.text = sleepTimer.badgeLabel(nowMs) ?: "Minuterie"
                }
                if (!dragging) render(pl.positionMs)
                // FEAT-043 S2 / S6 : pilule contextuelle saut intro / générique
                val prompt = if (!locked && pl.isPlaying) chapters?.let { SkipSegmentRule.promptAt(pl.positionMs, it) } else null
                if (prompt != null) {
                    currentSkipTargetMs = prompt.targetMs
                    currentSkipLabel = prompt.label
                    if (skipPill.text != prompt.label) skipPill.text = prompt.label
                    skipPillVisibility(true)
                } else {
                    currentSkipTargetMs = null
                    skipPillVisibility(false)
                }
                pause.setImageResource(if (pl.isPlaying) R.drawable.ic_hud_pause else R.drawable.ic_hud_play)
                pause.contentDescription = if (pl.isPlaying) "Pause" else "Lecture"
                trackButton.text = pl.track?.shortLabel ?: pl.dvdAudioTracks.getOrNull(pl.dvdAudioIndex)?.label ?: "Piste"
                subButton.text = playing?.activeVobSub?.label ?: EpisodeSubtitles.label(playing?.subtitleLang)
                (glView as? LightVideoView)?.let { lv -> imageButton?.text = lv.activeProfile.label }
                speedButton.text = sessionSpeed.label
                maybeSaveResume()
                if (pl.isPlaying || visible) main.postDelayed(this, 500)
            }
        }

        private fun skipPillVisibility(show: Boolean) {
            val was = skipPill.visibility == View.VISIBLE
            if (was == show) return
            val hadFocus = skipPill.isFocused
            skipPill.visibility = if (show) View.VISIBLE else View.GONE
            if (!Tv.on) return
            // FEAT-068 S6 : contour sur la pilule si les commandes sont masquées ; sinon le focus reste où il est
            if (show && !visible) skipPill.requestFocus() else if (!show && hadFocus && visible) pause.requestFocus()
        }

        // --- FEAT-068 : télécommande ---------------------------------------------------------------------------

        fun tvState(): TvPlayerState = when {
            !visible -> if (skipPill.visibility == View.VISIBLE) TvPlayerState.HIDDEN_SKIP else TvPlayerState.HIDDEN
            seek.isFocused -> TvPlayerState.SHOWN_SEEK
            else -> TvPlayerState.SHOWN
        }

        fun skip() { skipPill.performClick() }

        /** S4 — chaque touche repousse le masquage des commandes. */
        fun poke() {
            if (!visible) return
            if (choicesScroll.visibility != View.VISIBLE) openChoices = null      // refermée par son propre bouton
            main.removeCallbacks(hide)
            main.postDelayed(hide, 3_500)
        }

        /** Bouton qui a ouvert la rangée de choix (piste, sous-titres…), et le choix en cours. */
        private var choicesOwner: View? = null
        private var openChoices: String? = null

        /** Rangée ouverte : focus sur le choix en cours ; refermée : retour au bouton. */
        private fun focusChoices() {
            val open = if (choicesScroll.visibility == View.VISIBLE) choicesKind else null
            if (open == openChoices) return
            if (open != null) {
                if (openChoices == null) choicesOwner = window.decorView.findFocus()
                val chips = (0 until choices.childCount).map(choices::getChildAt)
                (chips.firstOrNull { it.isSelected } ?: chips.firstOrNull { it.isFocusable })?.requestFocus()
            } else (choicesOwner?.takeIf { it.isShown } ?: pause).requestFocus()
            openChoices = open
        }

        fun setLocked(isLocked: Boolean) {
            locked = isLocked
            if (isLocked) skipPillVisibility(false)
        }

        private fun ensureUpdateTick() {
            main.removeCallbacks(update)
            main.post(update)
        }

        private fun renderVobSub(pl: EpisodePlayer) {
            val v = vobSubView ?: return
            val track = playing?.activeVobSub
            val cur = if (track != null) pl.vobSubCollector?.buffer?.activeAt(pl.positionMs, track.streamId) else null
            if (cur === lastTimedSpu) return
            lastTimedSpu = cur
            if (cur == null) {
                v.setImageBitmap(null)
                v.visibility = View.GONE
            } else {
                val img = cur.image
                val smpte = (glView as? LightVideoView)?.activeAspectMode == AspectMode.SMPTE || settings.aspectMode == AspectMode.SMPTE
                v.setImageBitmap(vobCanvas.render(img.pixels, img.width, img.height, img.x, img.y, smpte = smpte, displayAspect = currentDisplayAspect))
                v.visibility = View.VISIBLE
            }
        }

        init {
            val baseTopPad = topBar.paddingTop
            val baseLeftPad = topBar.paddingLeft
            val baseRightPad = topBar.paddingRight
            val baseBottomPad = topBar.paddingBottom
            topBar.setOnApplyWindowInsetsListener { v, insets ->
                @Suppress("DEPRECATION")
                val topInset = insets.systemWindowInsetTop
                v.setPadding(baseLeftPad, baseTopPad + topInset, baseRightPad, baseBottomPad)
                insets
            }
            topBar.addView(LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_back, getString(R.string.action_back), sizeDp = LightType.HUD_ICON_DP) { onBackPressed() })
            topBar.addView(text(episodeTitle, LightType.SUBTITLE, bold = true).apply {
                setTextColor(LightPalette.TEXT_PRIMARY)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(12), 0, dp(8), 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // FEAT-068 S8 : pas d'écran tactile à verrouiller sur TV
            if (!Tv.on) topBar.addView(LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_lock, getString(R.string.hud_lock_screen), sizeDp = LightType.HUD_ICON_DP) {
                onLockRequested?.invoke()
            })
            root.addView(topBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(time)
            panel.addView(choicesScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
            panel.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
            val btnScroll = android.widget.HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                isFillViewport = true
                addView(buttons, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            panel.addView(btnScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            root.addView(skipPill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                bottomMargin = dp(if (Tv.on) 140 else 116)
                marginEnd = dp(if (Tv.on) Tv.EDGE_H else 18)
            })
        }

        private fun render(posMs: Long) {
            val dur = chapters?.durationMs ?: 0
            if (dur > 0) seek.progress = (posMs * 1000 / dur).toInt()
            time.text = "  ${Jumps.clock(posMs)} / ${Jumps.clock(dur)}"
        }

        fun attach(pl: EpisodePlayer, ch: EpisodeChapters) {
            p = pl; chapters = ch
            seek.max = 1000
            if (ch.durationMs > 0L && ch.startsMs.size > 1) {
                seek.setChapterFractions(ch.startsMs.map { it.toFloat() / ch.durationMs.toFloat() }.toFloatArray())
            }
            fun act(kind: JumpKind, target: (Long) -> Long?) {
                val to = target(pl.positionMs) ?: return
                pl.seekTo(to, kind); render(to); show()
                subtitles?.refresh()
            }
            pause = LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_pause, "Pause", sizeDp = 56, accent = true) {
                pl.togglePause(); show(); subtitles?.refresh()
            }
            buttons.addView(LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_skip_prev, "Chapitre précédent") {
                act(JumpKind.PREV_CHAPTER) { Jumps.previousChapter(it, ch) }
            })
            buttons.addView(LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_replay_10, "Reculer de 10 secondes") {
                act(JumpKind.BACK10) { Jumps.back10(it, ch) }
            })
            buttons.addView(pause)
            buttons.addView(LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_forward_10, "Avancer de 10 secondes") {
                act(JumpKind.FORWARD10) { Jumps.forward10(it, ch) }
            })
            buttons.addView(LightStyle.hudIconButton(this@MainActivity, R.drawable.ic_hud_skip_next, "Chapitre suivant") {
                act(JumpKind.NEXT_CHAPTER) { Jumps.nextChapter(it, ch) }
            })
            trackButton = LightStyle.hudPillButton(this@MainActivity, R.drawable.ic_hud_audio, "Piste") { toggleTracks() }
            buttons.addView(trackButton)
            subButton = LightStyle.hudPillButton(this@MainActivity, R.drawable.ic_hud_subtitles, "ST") { toggleSubtitles() }
            buttons.addView(subButton)
            if (ch.startsMs.size > 1) {
                buttons.addView(LightStyle.hudPillButton(this@MainActivity, R.drawable.ic_hud_chapters, "Chapitres") { toggleChapters() })
            }
            if (glView is LightVideoView) {
                val imgBtn = LightStyle.hudPillButton(this@MainActivity, R.drawable.ic_hud_image, settings.imageProfile.label) { toggleImage() }
                imageButton = imgBtn
                buttons.addView(imgBtn)
            }
            speedButton = LightStyle.hudPillButton(this@MainActivity, null, sessionSpeed.label) { toggleSpeed() }
            buttons.addView(speedButton)
            sleepButton = LightStyle.hudPillButton(this@MainActivity, null, sleepTimer.badgeLabel(SystemClock.elapsedRealtime()) ?: "Minuterie") { toggleSleepTimer() }
            buttons.addView(sleepButton)
            buttons.addView(LightStyle.hudPillButton(this@MainActivity, R.drawable.ic_hud_menu, "Menu") {
                cancelCountdown(); saveResume(); stopPlayer(); showDvdMenu()
            })
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) time.text = "  ${Jumps.clock(progress * ch.durationMs / 1000)} / ${Jumps.clock(ch.durationMs)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar) { dragging = true; main.removeCallbacks(hide) }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    dragging = false
                    pl.seekTo(Jumps.slider(sb.progress * ch.durationMs / 1000, ch), JumpKind.SLIDER)
                    subtitles?.refresh()
                    show()
                }
            })
            main.post(update)
            syncVobTick()
        }

        private fun addChoiceChip(label: String, selected: Boolean, onClick: () -> Unit) {
            val c = LightStyle.chip(this@MainActivity, label, selected, onClick)
            if (Tv.on) c.isSelected = selected
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(4); marginEnd = dp(4)
            }
            choices.addView(c, lp)
        }

        /** FEAT-043 S4 — vitesse de lecture (horloge FLAC maître Media3). */
        private fun toggleSpeed() {
            val pl = p ?: return
            if (choicesScroll.visibility == View.VISIBLE && choicesKind == "speed") { choicesScroll.visibility = View.GONE; return }
            choices.removeAllViews(); choicesKind = "speed"
            for (sp in PlaybackSpeed.values()) {
                addChoiceChip(sp.label, sp == sessionSpeed) {
                    sessionSpeed = sp
                    pl.setPlaybackSpeed(sp.factor)
                    speedButton.text = sp.label
                    LightLog.i("Vitesse de lecture : ${sp.label}")
                    choicesScroll.visibility = View.GONE
                    show()
                }
            }
            choicesScroll.visibility = View.VISIBLE
            show()
        }

        /** FEAT-043 S3 — minuteur de sommeil dans le HUD lecteur. */
        private fun toggleSleepTimer() {
            if (choicesScroll.visibility == View.VISIBLE && choicesKind == "sleep") { choicesScroll.visibility = View.GONE; return }
            choices.removeAllViews(); choicesKind = "sleep"
            for (opt in SleepTimerOption.values()) {
                addChoiceChip(opt.label, opt == sleepTimer.option) {
                    val nowMs = SystemClock.elapsedRealtime()
                    sleepTimer.set(opt, nowMs)
                    sleepButton.text = sleepTimer.badgeLabel(nowMs) ?: "Minuterie"
                    LightLog.i("Minuteur de sommeil : ${opt.label}")
                    choicesScroll.visibility = View.GONE
                    show()
                }
            }
            choicesScroll.visibility = View.VISIBLE
            show()
        }

        /** FEAT-039 S3 — liste directe des chapitres dans le HUD. */
        private fun toggleChapters() {
            val pl = p ?: return
            val ch = chapters ?: return
            if (choicesScroll.visibility == View.VISIBLE && choicesKind == "chap") { choicesScroll.visibility = View.GONE; return }
            choices.removeAllViews(); choicesKind = "chap"
            val currentIdx = ch.indexAt(pl.positionMs)
            ch.startsMs.forEachIndexed { idx, startMs ->
                val name = playing?.ref?.let { disc?.chapterName(it, idx + 1) } ?: "Ch. ${idx + 1}"     // FEAT-107 S4
                addChoiceChip("$name · ${Jumps.clock(startMs)}", idx == currentIdx) {
                    choicesScroll.visibility = View.GONE
                    pl.seekTo(startMs, JumpKind.SLIDER)
                    render(startMs)
                    subtitles?.refresh()
                    show()
                }
            }
            choicesScroll.visibility = View.VISIBLE
            show()
        }

        /** FEAT-039 S3 / FEAT-041 S1 — bascule profil Image, proportions et comparaison avant/après à chaud. */
        private fun toggleImage() {
            val lv = glView as? LightVideoView ?: return
            if (choicesScroll.visibility == View.VISIBLE && choicesKind == "img") { choicesScroll.visibility = View.GONE; return }
            choices.removeAllViews(); choicesKind = "img"
            for (prof in ImageProfile.values()) {
                addChoiceChip(prof.label, prof == lv.activeProfile) {
                    settings.imageProfile = prof
                    lv.setImageProfile(prof)
                    splitOverlay?.rightLabel = prof.label
                    imageButton?.text = prof.label
                    // Grain baissé par un appareil trop lent : choisir le profil le réessaie
                    lv.setAnime4kLevel(settings.anime4kLevel); lv.setStrongGrain(settings.strongGrain)
                    LightLog.i("Image à chaud : profil=${prof.label}")
                    choicesScroll.visibility = View.GONE
                    show()
                }
            }
            // FEAT-102 S3 : niveau d'Anime4K ; FEAT-101 S2 : grain d'Anime 90s
            if (lv.activeProfile == ImageProfile.ANIME4K) for (level in Anime4kLevel.entries) {
                addChoiceChip("Niveau : ${level.label}", level == lv.activeLevel) {
                    settings.anime4kLevel = level
                    lv.setAnime4kLevel(level)
                    LightLog.i("Image à chaud : Anime4K ${level.label.lowercase()}")
                    choicesScroll.visibility = View.GONE
                    show()
                }
            }
            if (lv.activeProfile == ImageProfile.ANIME_90S) for (strong in listOf(false, true)) {
                addChoiceChip(if (strong) "Grain : Fort" else "Grain : Normal", strong == lv.activeStrongGrain) {
                    settings.strongGrain = strong
                    lv.setStrongGrain(strong)
                    LightLog.i("Image à chaud : débruitage ${if (strong) "fort" else "normal"}")
                    choicesScroll.visibility = View.GONE
                    show()
                }
            }
            // FEAT-103 S2 : sans repli, le filtre choisi reste quelles que soient les performances
            if (lv.activeProfile != ImageProfile.PURIST) addChoiceChip("Repli automatique : ${if (lv.autoFallback) "Oui" else "Non"}", lv.autoFallback) {
                settings.autoFallback = !lv.autoFallback
                lv.autoFallback = settings.autoFallback
                LightLog.i("Repli automatique à chaud : ${if (settings.autoFallback) "oui" else "non"}")
                choicesScroll.visibility = View.GONE
                show()
            }
            for (mode in AspectMode.values()) {
                addChoiceChip(mode.label, mode == lv.activeAspectMode) {
                    settings.aspectMode = mode
                    lv.setAspectMode(mode)
                    lastTimedSpu = null
                    LightLog.i("Image à chaud : proportions=${mode.label}")
                    choicesScroll.visibility = View.GONE
                    show()
                }
            }
            if (lv.activeProfile != ImageProfile.PURIST) {
                addChoiceChip("Avant / Après", lv.isSplitActive) {
                    val next = !lv.isSplitActive
                    lv.setSplitCompare(next)
                    LightLog.i("Écran partagé avant/après : ${if (next) "activé" else "désactivé"}")
                    choicesScroll.visibility = View.GONE
                    show()
                }
                val holdBtn = LightStyle.chip(this@MainActivity, "Maintenir : Original", selected = false) {}
                holdBtn.setOnTouchListener { _, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { main.removeCallbacks(hide); lv.setHoldOriginal(true); true }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { lv.setHoldOriginal(false); show(); true }
                        else -> false
                    }
                }
                // FEAT-068 S8 : OK maintenu = doigt maintenu
                if (Tv.on) holdBtn.setOnKeyListener { _, key, ev ->
                    if (TvPlayerKeys.isOk(key)) {
                        if (ev.action == KeyEvent.ACTION_UP) lv.setHoldOriginal(false) else if (ev.repeatCount == 0) lv.setHoldOriginal(true)
                        true
                    } else false
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(4); marginEnd = dp(4)
                }
                choices.addView(holdBtn, lp)
            }
            choicesScroll.visibility = View.VISIBLE
            show()
        }

        private fun toggleTracks() {
            val pl = p ?: return
            val now = playing ?: return
            if (choicesScroll.visibility == View.VISIBLE && choicesKind == "piste") { choicesScroll.visibility = View.GONE; return }
            choices.removeAllViews(); choicesKind = "piste"
            if (now.tracks.isNotEmpty()) {
                // FEAT-056 S2, FEAT-058 : FLAC et pistes du DVD ; film : choix gardé pour lui seul (reprise) ; épisode : aussi préférence (Q5)
                val kind = if (now.isFilm) " (film)" else ""
                for (t in now.tracks.filter { it.id !in now.failed }) addChoiceChip(t.shortLabel, t.id == pl.track?.id) {
                    choicesScroll.visibility = View.GONE
                    if (!now.isFilm) settings.trackPref = t.id
                    LightLog.i("Piste choisie : ${t.id}$kind")
                    pl.switchTrack(t); subtitles?.refresh(); show()
                }
                pl.dvdAudioTracks.forEachIndexed { idx, t ->
                    addChoiceChip("${t.label} (DVD)", pl.track == null && idx == pl.dvdAudioIndex) {
                        choicesScroll.visibility = View.GONE
                        if (!now.isFilm) settings.trackPref = FilmAudio.PREF_DVD
                        LightLog.i("Piste choisie : ${FilmAudio.idOf(t)}$kind")
                        pl.switchToDvd(idx); subtitles?.refresh(); show()
                    }
                }
            } else if (pl.track == null && pl.dvdAudioTracks.isNotEmpty()) {
                pl.dvdAudioTracks.forEachIndexed { idx, t ->
                    addChoiceChip(t.label, idx == pl.dvdAudioIndex) {
                        choicesScroll.visibility = View.GONE
                        pl.selectDvdAudio(idx)
                        show()
                    }
                }
            }
            choicesScroll.visibility = View.VISIBLE
            show()
        }

        /** FEAT-030d S3 / FEAT-037 — SRT externes (prioritaires, Q1), pistes VOBSUB « (DVD) » et « Aucun » (mutuellement exclusifs). */
        private fun toggleSubtitles() {
            val now = playing ?: return
            if (choicesScroll.visibility == View.VISIBLE && choicesKind == "st") { choicesScroll.visibility = View.GONE; return }
            choices.removeAllViews(); choicesKind = "st"
            val srtLangs = now.subtitleFiles.keys.filter { it !in now.failedSubs }
            val dvdTracks = now.dvdSpuTracks
            if (srtLangs.isEmpty() && dvdTracks.isEmpty()) {
                choices.addView(text("Aucun sous-titre pour cet épisode", 15f, secondary = true))
            }
            for (lang in srtLangs) {
                val active = now.activeVobSub == null && lang == now.subtitleLang
                addChoiceChip(EpisodeSubtitles.label(lang), active) {
                    choicesScroll.visibility = View.GONE
                    now.activeVobSub = null
                    syncVobTick()
                    lastTimedSpu = null; vobSubView?.setImageBitmap(null); vobSubView?.visibility = View.GONE
                    now.subtitleLang = lang
                    settings.subtitleLang = lang
                    val t0 = SystemClock.elapsedRealtime()
                    val track = now.loaded[lang]
                    subtitles?.show(track)
                    LightLog.i("Sous-titres SRT choisis : ${EpisodeSubtitles.label(lang)}" +
                        if (track == null) " (lecture du fichier en cours)" else " (affichés en ${SystemClock.elapsedRealtime() - t0} ms)")
                    show()
                }
            }
            for (spu in dvdTracks) {
                val active = now.activeVobSub?.streamId == spu.streamId
                addChoiceChip(spu.label, active) {
                    choicesScroll.visibility = View.GONE
                    now.subtitleLang = null
                    subtitles?.show(null)
                    now.activeVobSub = spu
                    if (spu.lang.isNotEmpty()) settings.subtitleLang = spu.lang
                    lastTimedSpu = null; vobSubView?.setImageBitmap(null); vobSubView?.visibility = View.GONE
                    syncVobTick()
                    LightLog.i("Sous-titres DVD choisis : ${spu.label} (flux 0x${spu.streamId.toString(16)})")
                    show()
                }
            }
            val noneActive = now.subtitleLang == null && now.activeVobSub == null
            addChoiceChip("Aucun", noneActive) {
                choicesScroll.visibility = View.GONE
                now.subtitleLang = null
                now.activeVobSub = null
                syncVobTick()
                settings.subtitleLang = null
                subtitles?.show(null)
                lastTimedSpu = null; vobSubView?.setImageBitmap(null); vobSubView?.visibility = View.GONE
                LightLog.i("Sous-titres désactivés")
                show()
            }
            choicesScroll.visibility = View.VISIBLE
            show()
        }

        fun show() {
            main.removeCallbacks(hide)
            val appears = !visible
            if (!visible) {
                visible = true
                for (v in listOf(topBar, panel)) {
                    v.animate().cancel()
                    v.alpha = 0f
                    v.visibility = View.VISIBLE
                    v.animate().alpha(1f).setDuration(180).start()
                }
            }
            if (Tv.on) {
                if (appears) { openChoices = null; choicesOwner = null; pause.requestFocus() }
                focusChoices()
            }
            ensureUpdateTick()
            main.postDelayed(hide, 3_500)
        }

        fun hide() {
            main.removeCallbacks(hide)
            choicesScroll.visibility = View.GONE
            if (!visible) return
            visible = false
            for (v in listOf(topBar, panel)) {
                v.animate().cancel()
                v.animate().alpha(0f).setDuration(180).withEndAction {
                    if (!visible) v.visibility = View.GONE
                }.start()
            }
        }

        fun toggle() { if (visible) hide() else show() }
    }

    /** S4 / A5 — point de reprise toutes les 10 s pendant la lecture. */
    private fun maybeSaveResume() {
        val now = playing ?: return
        val t = SystemClock.elapsedRealtime()
        if (ResumeStore.due(t, now.lastSave)) { now.lastSave = t; saveResume() }
    }

    /** S4 — enregistre (ou efface : début < 10 s, aperçu atteint) le point de reprise ; FEAT-030d : « Vu » à l'aperçu ; FEAT-039 : dernier épisode lu. */
    private fun saveResume() {
        val now = playing ?: return
        val p = player ?: return
        val ch = now.chapters ?: return
        val pos = p.positionMs
        val trackId = p.track?.id ?: now.dvdChoices(p).getOrNull(p.dvdAudioIndex)?.let(FilmAudio::idOf)      // FEAT-056 S4
        resumes?.save(now.ref.episode, pos, ch, trackId)
        watched?.update(now.ref.episode, pos, ch)
        val curIso = iso
        val curDisc = disc
        if (curIso != null && curDisc != null) {
            if (pos >= ResumeStore.MIN_MS && pos < ch.previewStartMs) {
                lastPlayed.save(LastPlayed(
                    isoKey = curIso.key,
                    isoName = curIso.name,
                    volume = curDisc.volume,
                    discId = curDisc.discId,
                    episode = now.ref.episode,
                    title = now.ref.label,
                    positionMs = pos,
                    durationMs = ch.durationMs,
                    trackId = trackId,
                    updatedAtMs = System.currentTimeMillis(),
                ))
            } else if (pos >= ch.previewStartMs) {
                if (lastPlayed.get(curIso.key)?.episode == now.ref.episode) lastPlayed.clear(curIso.key)
            }
        }
    }

    private fun stopPlayer() {
        OfflineDownloads.paused = false                // FEAT-034 S3 : reprise auto du téléchargement hors-ligne
        subtitles?.stop(); subtitles = null
        vobCanvas.release()
        splitOverlay = null
        player?.release(); player = null
        playing = null
        glView = null
        activePlayerBar = null
        activeChapters = null
        playerCard = null
        playerLocked = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (settings.progressSyncEnabled) syncProgress(manual = true)
    }

    /** FEAT-033 — synchronise la progression locale (`ResumeStore` + `WatchedStore`) avec `lmpplus-progress.json` sur Drive. */
    private fun syncProgress(manual: Boolean, onDone: ((String) -> Unit)? = null) {
        if (!auth.connected || player != null) return
        if (prefs.getString("folder_id", null) == null) return
        val now = SystemClock.elapsedRealtime()
        if (!manual && now - lastProgressSyncAt < LightProgressBridge.MIN_AUTO_INTERVAL_MS) return
        lastProgressSyncAt = now
        side.execute {
            val client = drive()
            val remote = DriveProgressRemote(client, if (auth.hasWriteScope) client else null)
            val bridge = LightProgressBridge(PrefsStore(prefs), "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            val out = bridge.sync(remote, canWrite = auth.hasWriteScope)
            val hm = java.text.SimpleDateFormat("HH:mm", Locale.ROOT).format(java.util.Date())
            val msg = when (out.status) {
                ProgressSync.Status.SENT -> "Synchronisée à $hm (envoyée)"
                ProgressSync.Status.UP_TO_DATE -> "À jour à $hm"
                ProgressSync.Status.RECEIVED_ONLY -> "Reçue à $hm — envoi impossible (reconnexion écriture requise)"
                ProgressSync.Status.SEND_FAILED -> "Reçue à $hm — échec d'envoi (${out.error ?: "réseau"})"
                ProgressSync.Status.READ_FAILED -> "Échec lecture (${out.error ?: "réseau"})"
                ProgressSync.Status.BAD_FILE -> "Fichier cloud illisible (${out.error ?: "format"})"
            }
            LightLog.i("Progression : ${out.status} — $msg")
            settings.progressLastSync = msg
            main.post { onDone?.invoke(msg) }
        }
    }

    // --- FEAT-030d / FEAT-039 : réglages (position de défilement conservée au clic) ----------------------------

    private fun showSettings(scrollY: Int = 0) {
        screen = Screen.SETTINGS
        gen++
        val col = page("Réglages", back = true)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(24)) }
        val scroll = ScrollView(this).apply { addView(body) }
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (scrollY > 0) scroll.post { scroll.scrollTo(0, scrollY) }
        fun section(title: String) = body.addView(text(title, 18f, bold = true).apply {
            setTextColor(LightPalette.ACCENT)
            setPadding(dp(2), dp(18), dp(2), dp(6))
        })
        fun choices(vararg options: Pair<String, Boolean>, pick: (Int) -> Unit) {
            val chips = options.mapIndexed { i, (label, on) -> LightStyle.chip(this, label, on) { pick(i); showSettings(scroll.scrollY) } }
            body.addView(LightStyle.scrollRow(this, chips, gapDp = 8),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        }
        section("Piste préférée")
        val tp = settings.trackPref
        val prefs = listOf("fr_vf", "jp_broadcast_tv", FilmAudio.PREF_DVD)
        choices("VF" to (tp == prefs[0]), "JP TV" to (tp == prefs[1]), "Son du DVD" to (tp == prefs[2])) { i ->
            settings.trackPref = prefs[i]; LightLog.i("Réglage piste préférée : ${settings.trackPref}")
        }
        section("Sous-titres par défaut")
        val langs = listOf<String?>(null) + EpisodeSubtitles.LANGS
        choices(*langs.map { EpisodeSubtitles.label(it) to (it == settings.subtitleLang) }.toTypedArray()) { i ->
            settings.subtitleLang = langs[i]; LightLog.i("Réglage sous-titres : ${EpisodeSubtitles.label(langs[i])}")
        }
        section("Taille des sous-titres")
        choices(*SubtitleSize.values().map { it.label to (it == settings.subtitleSize) }.toTypedArray()) { i ->
            settings.subtitleSize = SubtitleSize.values()[i]; LightLog.i("Réglage taille des sous-titres : ${settings.subtitleSize}")
        }
        section("Image")
        body.addView(text("Shaders GPU (SMPTE, désentrelacement auto, profils) :", 16f))
        choices("Activés" to settings.shadersEnabled, "Désactivés (rendu direct)" to !settings.shadersEnabled) { i ->
            settings.shadersEnabled = i == 0; LightLog.i("Réglage shaders GPU : ${settings.shadersEnabled}")
        }
        choices(*ImageProfile.values().map { it.label to (it == settings.imageProfile) }.toTypedArray()) { i ->
            settings.imageProfile = ImageProfile.values()[i]; LightLog.i("Réglage image : ${settings.imageProfile.label}")
        }
        body.addView(text("Grain avec Anime 90s :", 16f))
        choices("Normal" to !settings.strongGrain, "Fort" to settings.strongGrain) { i ->
            settings.strongGrain = i == 1; LightLog.i("Réglage débruitage : ${if (i == 1) "fort" else "normal"}")
        }
        body.addView(text("Niveau d'Anime4K (appareils puissants) :", 16f))
        choices(*Anime4kLevel.entries.map { it.label to (it == settings.anime4kLevel) }.toTypedArray()) { i ->
            settings.anime4kLevel = Anime4kLevel.entries[i]; LightLog.i("Réglage Anime4K : ${settings.anime4kLevel.label.lowercase()}")
        }
        body.addView(text("Repli automatique (filtre plus léger quand des images manquent) :", 16f))
        choices("Oui" to settings.autoFallback, "Non, garder le filtre choisi" to !settings.autoFallback) { i ->
            settings.autoFallback = i == 0; LightLog.i("Réglage repli automatique : ${if (i == 0) "oui" else "non"}")
        }
        section("Proportions")
        choices(*AspectMode.values().map { it.label to (it == settings.aspectMode) }.toTypedArray()) { i ->
            settings.aspectMode = AspectMode.values()[i]; LightLog.i("Réglage proportions : ${settings.aspectMode.label}")
        }
        section("Enchaînement automatique de l'épisode suivant")
        choices("Oui" to settings.autoplay, "Non" to !settings.autoplay) { i ->
            settings.autoplay = i == 0; LightLog.i("Réglage enchaînement : ${settings.autoplay}")
        }
        section("Mode hors-ligne (voyage)")
        val pinnedCount = offline.listPinned().size
        val pinnedMb = offline.pinnedBytes() shr 20
        val partialList = offline.listPartials()
        val partialMb = offline.partialBytes() shr 20
        body.addView(text("Volumes complets : $pinnedCount ($pinnedMb Mo) ; partiels : ${partialList.size} ($partialMb Mo)", 17f))
        val roots = offlineRoots()
        if (roots.size > 1) {
            body.addView(text("Emplacement des téléchargements :", 16f))
            choices("Stockage interne" to (settings.offlineStorageIndex == 0), "Carte SD" to (settings.offlineStorageIndex > 0)) { i ->
                settings.offlineStorageIndex = i; LightLog.i("Réglage stockage hors-ligne : ${if (i == 0) "interne" else "carte SD"}")
            }
        }
        if (partialList.isNotEmpty()) {
            body.addView(button("Nettoyer les partiels ($partialMb Mo)") {
                val activeId = OfflineDownloads.activeKey?.let { LightOfflineStore.dirId(it) }
                val n = offline.purgePartials(skipIds = listOfNotNull(activeId).toSet())
                LightLog.i("Hors-ligne : $n téléchargement(s) partiel(s) nettoyé(s)")
                showSettings()
            })
        }
        section("Progression (Google Drive)")
        choices("Activée" to settings.progressSyncEnabled, "Désactivée" to !settings.progressSyncEnabled) { i ->
            settings.progressSyncEnabled = i == 0
            LightLog.i("Réglage synchro progression : ${settings.progressSyncEnabled}")
            if (settings.progressSyncEnabled && auth.hasWriteScope) syncProgress(manual = true)
        }
        val syncStatus = text(settings.progressLastSync ?: "Jamais synchronisée", 16f)
        body.addView(syncStatus)
        if (settings.progressSyncEnabled && !auth.hasWriteScope) {
            body.addView(button("Autoriser l'écriture sur Drive (reconnexion)") {
                syncStatus.text = "Connexion Google (portée écriture)…"
                auth.signIn(this, writeScope = true) { err ->
                    if (err == null) syncProgress(manual = true) { showSettings() }
                    else syncStatus.text = "Échec reconnexion : $err"
                }
            })
        }
        body.addView(button("Synchroniser maintenant") {
            syncStatus.text = "Synchronisation…"
            syncProgress(manual = true) { msg -> syncStatus.text = msg }
        })
        section("Dossiers Google Drive")
        body.addView(text("ISO : " + isoPath.joinToString(" › ") { it.name }, 17f))
        body.addView(button("Changer le dossier des ISO") { showFolders(FolderTarget.ISO, fromSettings = true) })
        body.addView(text("FLAC : " + (settings.flacFolder?.name ?: "même dossier que les ISO"), 17f))
        body.addView(button("Changer le dossier des FLAC") { showFolders(FolderTarget.FLAC, fromSettings = true) })
        body.addView(text("Sous-titres : " + (settings.subtitleFolder?.name ?: "même dossier que les FLAC"), 17f))
        body.addView(button("Changer le dossier des sous-titres") { showFolders(FolderTarget.SUBTITLES, fromSettings = true) })
        body.addView(text("CD audio : " + (settings.cdFolder?.name ?: "« CD » dans le dossier des ISO"), 17f))
        body.addView(button("Changer le dossier des CD") { showFolders(FolderTarget.CD, fromSettings = true) })
        section("Compte Google")
        body.addView(button("Déconnecter Google") {
            CdMusic.stop(); auth.forget(); LibraryMemory.clear(); LightLog.i("Google : déconnecté"); showFolders(FolderTarget.ISO, fromSettings = false)
        })
        section("Diagnostic")
        val idxKb = discCache.totalBytes() shr 10
        body.addView(LightStyle.scrollRow(this, listOf(
            button("Exporter les journaux") { exportLogs() },
            button("Décodeurs") { showDecoders() },
            button("Vider cache index ($idxKb Ko)") {
                val n = discCache.clear()
                LightLog.i("Cache d'index IFO/NAV vidé ($n fichier(s))")
                showSettings(scroll.scrollY)
            },
        ), gapDp = 8), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        val updateStatus = text("", 16f).apply { visibility = View.GONE }
        body.addView(button("Vérifier les mises à jour") {
            updateStatus.text = "Vérification…"
            updateStatus.visibility = View.VISIBLE
            updater.check { rel, err ->
                updateStatus.text = when {
                    err != null -> "Vérification impossible : $err"
                    rel == null -> "Déjà à jour (v${BuildConfig.VERSION_CODE})"
                    else -> "Mise à jour v${rel.build} disponible — retournez à la bibliothèque pour l'installer"
                }
            }
        })
        body.addView(updateStatus)
        body.addView(text("Vérifier les mises à jour au démarrage :", 16f))
        choices("Oui" to settings.autoCheckUpdates, "Non" to !settings.autoCheckUpdates) { i ->
            settings.autoCheckUpdates = i == 0; LightLog.i("Réglage vérification mises à jour : ${settings.autoCheckUpdates}")
        }
        body.addView(text("Test repli Léger (seuil bas, A8) :", 16f))
        choices("Non" to !settings.diagLowBudget, "Oui (0,5 ms)" to settings.diagLowBudget) { i ->
            settings.diagLowBudget = i == 1; LightLog.i("Réglage diagnostic seuil bas Léger : ${settings.diagLowBudget}")
        }
        body.addView(text("Affichage calé (FEAT-045b, pris en compte à la prochaine lecture) :", 16f))
        choices("Oui" to settings.pacedDisplay, "Non" to !settings.pacedDisplay) { i ->
            settings.pacedDisplay = i == 0; LightLog.i("Réglage affichage calé : ${settings.pacedDisplay}")
        }
        body.addView(text("Version : ${Diagnostics.version(this)}", 16f))
    }

    private fun refreshUpdateBanner() {
        val b = updateBanner ?: return
        val label = LightUpdater.label(updater.flow.state)
        if (label == null) {
            b.visibility = View.GONE
        } else {
            b.text = label
            b.visibility = View.VISIBLE
        }
    }

    // --- diagnostic ------------------------------------------------------------------------------------------

    private fun showDecoders() {
        screen = Screen.DECODERS
        val col = page("Décodeurs", back = true)
        val body = text("Lecture des décodeurs…", 16f).apply { typeface = android.graphics.Typeface.MONOSPACE }
        col.addView(ScrollView(this).apply { addView(body) })
        background({ "GPU : ${Diagnostics.gpu()}\n\n" + Diagnostics.decodersText() }) { r ->
            body.text = r.getOrElse { io.github.manadthan.lmplight.core.LightErrors.userMessage(it, getString(R.string.err_decoders_read)) }
            r.onSuccess { LightLog.i("Écran Décodeurs affiché") }
        }
    }

    private fun exportLogs() {
        background({ LogsProvider.export(this) }) { r ->
            r.onSuccess { startActivity(it) }.onFailure {
                LightLog.e("Export des journaux", it)
                android.widget.Toast.makeText(
                    this,
                    io.github.manadthan.lmplight.core.LightErrors.userMessage(it, getString(R.string.err_export_logs)),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}
