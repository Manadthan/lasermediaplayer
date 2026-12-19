package io.github.manadthan.lmplight

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import io.github.manadthan.lmplight.core.DecoderRule
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmplight.core.DriveFolder
import io.github.manadthan.lmplight.core.EpisodeRef
import io.github.manadthan.lmplight.core.EpisodeChapters
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.EpisodeTrack
import io.github.manadthan.lmplight.core.EpisodeTracks
import io.github.manadthan.lmplight.core.FlacFile
import io.github.manadthan.lmplight.core.JumpKind
import io.github.manadthan.lmplight.core.Jumps
import io.github.manadthan.lmplight.core.KeyValueStore
import io.github.manadthan.lmplight.core.LightCatalog
import io.github.manadthan.lmplight.core.ResumePoint
import io.github.manadthan.lmplight.core.ResumeStore
import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.VideoDecoderChoice
import io.github.manadthan.lmplight.core.VideoDecoderRule
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import androidx.media3.exoplayer.video.VideoDecoderGLSurfaceView
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.HttpByteSource
import java.util.Locale
import java.util.concurrent.Executors

/**
 * FEAT-030a — LMP Light : connexion Google, choix du dossier Drive (accueil), liste des ISO, liste des épisodes,
 * lecture vidéo plein écran ; écran « Décodeurs » et export des journaux depuis l'accueil.
 * FEAT-030b — son FLAC maître : pistes de l'épisode (catalogues du dossier + embarqué, FLAC du dossier), barre de
 * lecture (pause, ±10 s, chapitres, curseur, piste), points de reprise par épisode.
 * Retour : lecture → épisodes → ISO → choix du dossier (sous-dossier → parent) → sortie.
 * Interface en vues Android simples (pas de Compose, pas d'AppCompat) : APK léger.
 */
@UnstableApi
class MainActivity : Activity() {
    private enum class Screen { HOME, ISOS, EPISODES, EPISODE_MENU, PLAYER, DECODERS }

    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { Thread(it, "LmpLight-work").apply { isDaemon = true } }
    private lateinit var auth: GoogleAuth
    private var screen = Screen.HOME
    /** Génération : un résultat d'arrière-plan d'un écran quitté est ignoré. */
    private var gen = 0

    private val folders = ArrayList<DriveFolder>()           // chemin depuis « Mon Drive »
    private var isos: List<CloudIso> = emptyList()
    private var iso: CloudIso? = null
    private var source: HttpByteSource? = null
    private var disc: LightDisc? = null
    private var player: EpisodePlayer? = null
    private var glView: VideoDecoderGLSurfaceView? = null
    /** FEAT-030b : catalogues fusionnés et FLAC du dossier (chargés avec l'ISO), points de reprise du disque. */
    private var media: FolderMedia? = null
    private var resumes: ResumeStore? = null
    private var playing: Playing? = null

    private val prefs by lazy { getSharedPreferences("light", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        LightLog.init(this)
        auth = GoogleAuth(this)
        LightLog.i("Démarrage LMP Light ${Diagnostics.version(this)} — ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}")
        folders += DriveFolder("root", "Mon Drive")
        val saved = prefs.getString("folder_id", null)
        if (auth.connected && saved != null) {
            prefs.getString("folder_path", null)?.split('\u0001')?.chunked(2)?.forEach { if (it.size == 2 && it[0] != "root") folders += DriveFolder(it[0], it[1]) }
            showIsos()
        } else showHome()
    }

    override fun onDestroy() {
        player?.release(); player = null
        runCatching { source?.close() }
        work.shutdownNow()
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

    @Deprecated("Retour Android (API 28)")
    override fun onBackPressed() {
        when (screen) {
            Screen.PLAYER -> { saveResume(); stopPlayer(); showEpisodes() }
            Screen.EPISODES -> showIsos(reload = false)
            Screen.EPISODE_MENU -> showEpisodes()
            Screen.ISOS -> showHome()
            Screen.DECODERS -> showHome()
            Screen.HOME -> if (folders.size > 1) { folders.removeAt(folders.size - 1); showHome() } else {
                @Suppress("DEPRECATION") super.onBackPressed()
            }
        }
    }

    // --- vues ------------------------------------------------------------------------------------------------

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, size: Float = 18f, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setPadding(dp(4), dp(6), dp(4), dp(6))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun button(s: String, onClick: () -> Unit) = Button(this).apply { text = s; isAllCaps = false; textSize = 17f; setOnClickListener { onClick() } }

    private fun page(title: String, vararg header: View): LinearLayout {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = 0
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(12)) }
        col.addView(text(title, 24f, bold = true))
        if (header.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            header.forEach { row.addView(it) }
            col.addView(row)
        }
        setContentView(col)
        return col
    }

    private fun list(col: LinearLayout, items: List<String>, onClick: (Int) -> Unit): ListView {
        val lv = ListView(this)
        lv.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply { textSize = 20f; minHeight = dp(56) }
        }
        lv.setOnItemClickListener { _, _, pos, _ -> onClick(pos) }
        col.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return lv
    }

    /** S4 : message avec la cause et « Réessayer » ; aucun plantage. */
    private fun error(col: LinearLayout, message: String, retry: () -> Unit) {
        col.addView(text(message, 19f).apply { setTextColor(Color.rgb(255, 170, 120)) })
        col.addView(button("Réessayer", retry))
    }

    /** Travail hors du fil principal ; le résultat n'est rendu que si l'écran n'a pas changé entre-temps. */
    private fun <T> background(task: () -> T, done: (Result<T>) -> Unit) {
        val g = ++gen
        work.execute {
            val r = runCatching(task)
            main.post { if (g == gen && !isFinishing) done(r) }
        }
    }

    // --- accueil : compte Google et choix du dossier ---------------------------------------------------------

    private fun showHome() {
        screen = Screen.HOME
        gen++
        if (!auth.connected) return showSignIn()
        val folder = folders.last()
        val col = page("LMP Light",
            button("Décodeurs") { showDecoders() },
            button("Exporter les journaux") { exportLogs() },
            button("Déconnecter Google") { auth.forget(); LightLog.i("Google : déconnecté"); showHome() })
        col.addView(text("Dossier : " + folders.joinToString(" › ") { it.name }, 18f))
        col.addView(button("Choisir ce dossier") {
            prefs.edit().putString("folder_id", folder.id)
                .putString("folder_path", folders.joinToString("\u0001") { it.id + "\u0001" + it.name }).apply()
            LightLog.i("Dossier choisi (profondeur ${folders.size - 1})")
            showIsos()
        })
        val status = text("Chargement des sous-dossiers…", 16f)
        col.addView(status)
        background({ DriveBrowser(auth).folders(folder.id) }) { r ->
            r.onSuccess { subs ->
                status.text = if (subs.isEmpty()) "Aucun sous-dossier." else "Sous-dossiers :"
                list(col, subs.map { "📁 " + it.name }) { i -> folders += subs[i]; showHome() }
            }.onFailure { e ->
                LightLog.e("Dossiers Drive : ${DriveBrowser.message(e)}")
                col.removeView(status)
                error(col, DriveBrowser.message(e)) { showHome() }
            }
        }
    }

    private fun showSignIn() {
        val col = page("LMP Light — connexion Google",
            button("Décodeurs") { showDecoders() },
            button("Exporter les journaux") { exportLogs() })
        col.addView(text("ID client OAuth « appli de bureau » (le même que Laser Media Player Plus) et son secret, " +
            "saisis une fois ; la connexion se fait ensuite dans le navigateur (lecture seule de Google Drive).", 16f))
        val id = EditText(this).apply { hint = "ID client (…apps.googleusercontent.com)"; setSingleLine(); setText(auth.clientId) }
        val secret = EditText(this).apply {
            hint = "Secret client"; setSingleLine(); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        col.addView(id); col.addView(secret)
        val status = text("", 16f)
        col.addView(button("Se connecter avec Google") {
            if (id.text.isBlank()) { status.text = "ID client manquant."; return@button }
            if (secret.text.isNotBlank() || auth.clientId != id.text.toString().trim()) auth.setClient(id.text.toString(), secret.text.toString())
            status.text = "Connexion dans le navigateur… revenir ici ensuite."
            auth.signIn(this) { err ->
                if (err == null) showHome() else status.text = "Connexion Google impossible ($err)."
            }
        })
        col.addView(status)
    }

    // --- ISO, épisodes ---------------------------------------------------------------------------------------

    private fun drive() = DriveClient(DriveConfig(folders.last().id), auth)

    private fun showIsos(reload: Boolean = true) {
        screen = Screen.ISOS
        runCatching { source?.close() }; source = null; disc = null; media = null; resumes = null
        val col = page("ISO — " + folders.last().name)
        if (!reload && isos.isNotEmpty()) return isoList(col)
        val status = text("Liste des ISO…", 16f)
        col.addView(status)
        val t0 = SystemClock.elapsedRealtime()
        background({ drive().listIsos() }) { r ->
            col.removeView(status)
            r.onSuccess { list ->
                isos = list
                LightLog.i("ISO listés : ${list.size} en ${SystemClock.elapsedRealtime() - t0} ms")
                isoList(col)
            }.onFailure { e ->
                LightLog.e("Liste des ISO : ${DriveBrowser.message(e)}")
                error(col, DriveBrowser.message(e)) { showIsos() }
            }
        }
    }

    private fun isoList(col: LinearLayout) {
        if (isos.isEmpty()) { col.addView(text("Aucun ISO dans ce dossier ni ses sous-dossiers.")); return }
        list(col, isos.map { String.format(Locale.ROOT, "%s  (%.1f Go)", it.name, it.size / 1e9) }) { i -> iso = isos[i]; showEpisodes() }
    }

    private fun showEpisodes() {
        screen = Screen.EPISODES
        val target = iso ?: return showIsos(reload = false)
        val col = page(target.name.substringAfterLast('/'))
        val d = disc
        if (d != null) return episodeList(col, d)
        val status = text("Ouverture de l'ISO (système de fichiers, IFO)…", 16f)
        col.addView(status)
        val t0 = SystemClock.elapsedRealtime()
        background({
            runCatching { source?.close() }
            val s = drive().rangeSource(target)
            source = s
            val opened = LightDisc.open(s)
            opened to loadMedia(opened)
        }) { r ->
            col.removeView(status)
            r.onSuccess { (opened, m) ->
                disc = opened
                media = m
                resumes = ResumeStore(PrefsStore(prefs), opened.discId)
                LightLog.i("ISO ouvert en ${SystemClock.elapsedRealtime() - t0} ms : étiquette ${opened.label}, " +
                    "${opened.titleCount} titres, volume ${opened.volume ?: "non reconnu"}")
                episodeList(col, opened)
            }.onFailure { e ->
                LightLog.e("Ouverture de l'ISO : ${DriveBrowser.message(e)}")
                error(col, DriveBrowser.message(e)) { showEpisodes() }
            }
        }
    }

    private fun episodeList(col: LinearLayout, d: LightDisc) {
        if (d.volume == null) {
            // S3 : volume absent des catalogues
            LightLog.w("Volume non reconnu (étiquette ${d.label})")
            col.addView(text("Volume non reconnu (étiquette ${d.label.ifEmpty { "vide" }})", 20f))
            return
        }
        col.addView(text("Vol. ${d.volume} — ${d.episodes.size} épisodes", 16f))
        val points = d.episodes.map { resumes?.get(it.episode) }
        val lv = list(col, d.episodes.mapIndexed { i, e -> e.label + (points[i]?.let { "   —   " + it.label } ?: "") }) { i ->
            openEpisode(d.episodes[i], points[i])
        }
        // S4 : appui long → « Depuis le début » (ou reprise)
        lv.setOnItemLongClickListener { _, _, i, _ ->
            val p = points[i]
            val c = page(d.episodes[i].label)
            if (p != null) c.addView(button(p.label) { openEpisode(d.episodes[i], p) })
            c.addView(button("Depuis le début") { openEpisode(d.episodes[i], null) })
            c.addView(button("Retour") { showEpisodes() })
            screen = Screen.EPISODE_MENU
            true
        }
    }

    /** FEAT-030b Q2 — catalogues (`*.catalog.json` du dossier + embarqué) et FLAC du dossier et de ses sous-dossiers. */
    private fun loadMedia(d: LightDisc): FolderMedia {
        val t0 = SystemClock.elapsedRealtime()
        val files = drive().listFiles("", setOf("flac", "json"))
        val flacs = files.filter { it.path.endsWith(".flac", ignoreCase = true) }.map { FlacFile(it.key, it.path, it.size) }
        val catalogs = files.filter { CatalogMerger.isCatalogFileName(it.path.substringAfterLast('/')) && it.size < 4_000_000 }
            .mapNotNull { f -> runCatching { f.path to String(drive().get(f.key, 4_000_000), Charsets.UTF_8) }
                .onFailure { LightLog.w("Catalogue ${f.path.substringAfterLast('/')} illisible : ${DriveBrowser.message(it)}") }.getOrNull() }
        val embedded = runCatching { assets.open(LightCatalog.EMBEDDED).use { String(it.readBytes(), Charsets.UTF_8) } }.getOrNull()
        val merged = LightCatalog.merge(catalogs, embedded)
        merged.errors.forEach { LightLog.w("Catalogue : $it") }
        val discEntry = merged.catalog.findDisc(d.discId, d.label) ?: merged.catalog.findDiscByVolume(d.volume)
        LightLog.i("FLAC du dossier : ${flacs.size} ; catalogues : ${merged.loadedSources.size} (${catalogs.size} du dossier) ; " +
            "disque ${if (discEntry != null) "au catalogue (${discEntry.episodes.size} épisodes)" else "absent des catalogues"} ; " +
            "${SystemClock.elapsedRealtime() - t0} ms")
        return FolderMedia(merged.catalog, flacs)
    }

    // --- lecture ---------------------------------------------------------------------------------------------

    /**
     * FEAT-030b S1 / S7 — ouvre l'épisode : pistes FLAC (catalogue puis nom de fichier), piste jouée (reprise, sinon
     * dernier choix, sinon `default_track_preference`), chronologie et chapitres, puis lecture à [resume] ou au début.
     */
    private fun openEpisode(ref: EpisodeRef, resume: ResumePoint?) {
        val d = disc ?: return
        val src = source ?: return
        val target = iso ?: return
        val m = media ?: return
        val mapping = LightCatalog.mapping(m.catalog, d.discId, d.label, d.volume, ref.episode)
        val pref = m.catalog.defaultTrackPreference
        val tracks = EpisodeTracks.forEpisode(ref.episode, mapping, m.flacs, pref)
        if (tracks.isEmpty()) {
            // S7 : pas de son du DVD en v1 (FEAT-030 Q5) → pas de lecture
            val where = folders.last().name
            LightLog.w("Pas de piste FLAC pour l'épisode ${ref.episode} (catalogue : ${if (mapping != null) "oui" else "non"}, ${m.flacs.size} FLAC dans le dossier)")
            val col = page(ref.label)
            col.addView(text("Pas de piste FLAC pour l'épisode ${ref.episode} dans $where", 20f))
            col.addView(button("Retour") { showEpisodes() })
            screen = Screen.EPISODE_MENU
            return
        }
        val chosen = tracks.firstOrNull { it.id == resume?.trackId } ?: EpisodeTracks.choose(tracks, prefs.getString("track_pref", null))!!
        LightLog.i("Pistes ép. ${ref.episode} : " + tracks.joinToString { "${it.id} (${if (it.fromCatalog) "catalogue" else "nom"})" } +
            " → ${chosen.id}")
        val decoders = Diagnostics.decoders()
        // FEAT-030a2 S2 / S4 : MediaCodec s'il existe, sinon le décodeur intégré, sinon le message (pas d'écran noir)
        val choice = VideoDecoderRule.choose(decoders, Mpeg2Native.status)
        if (choice is VideoDecoderChoice.Unavailable) {
            LightLog.e("${choice.message} : ${ref.label} non lu (aucun décodeur video/mpeg2 MediaCodec)")
            val col = page(ref.label)
            col.addView(text(choice.message, 20f))
            screen = Screen.PLAYER
            return
        }
        LightLog.i("Décodeurs MPEG-2 : " + (decoders.filter { it.mime == "video/mpeg2" }
            .joinToString { "${it.name} (${DecoderRule.kind(it)})" }.ifEmpty { "aucun MediaCodec" }) + " → " + choice.log)
        val col = page(ref.label)
        col.addView(text("Préparation de l'épisode (cellules, packs NAV)…", 16f))
        screen = Screen.PLAYER
        val t0 = SystemClock.elapsedRealtime()
        background({
            val cells = d.cells(ref)
            val tl = EpisodeTimeline.build(cells, parallel = 6) { s -> src.read(s * SECTOR, SECTOR) }
            val chapters = EpisodeChapters.of(tl, d.cellChapters(ref))
            LightLog.i("Épisode ${ref.episode} : ${cells.size} cellules, chronologie en ${SystemClock.elapsedRealtime() - t0} ms")
            tl to chapters
        }) { r ->
            r.onSuccess { (tl, chapters) ->
                playing = Playing(ref, chapters, tracks)
                startPlayer(ref, tl, chapters, chosen, Jumps.resume(resume, chapters), target, choice, SystemClock.elapsedRealtime() - t0)
            }.onFailure { e ->
                LightLog.e("Préparation de ${ref.label} : ${DriveBrowser.message(e)}")
                val c = page(ref.label)
                error(c, DriveBrowser.message(e)) { openEpisode(ref, resume) }
            }
        }
    }

    private fun startPlayer(ref: EpisodeRef, tl: EpisodeTimeline, chapters: EpisodeChapters, track: EpisodeTrack, startMs: Long,
                            target: CloudIso, choice: VideoDecoderChoice, openMs: Long) {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val frame = AspectFrame(this, 4f / 3f)
        // décodeur intégré : images YUV converties en GL ; MediaCodec : SurfaceView simple (FEAT-030a)
        val surface: SurfaceView = if (choice is VideoDecoderChoice.Integrated) VideoDecoderGLSurfaceView(this).also { glView = it }
            else SurfaceView(this)
        frame.addView(surface, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setBackgroundColor(Color.argb(200, 0, 0, 0)); visibility = View.GONE
        }
        val overlayText = text("", 20f).apply { setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        overlay.addView(overlayText)
        val bar = PlayerBar(root)
        root.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // FEAT-030c S3 / S5 : « Mise en mémoire… n % » au centre, sans bouton (reprise automatique)
        val buffering = text("", 20f).apply {
            setTextColor(Color.WHITE); gravity = Gravity.CENTER; setBackgroundColor(Color.argb(150, 0, 0, 0))
            setPadding(dp(16), dp(8), dp(16), dp(8)); visibility = View.GONE
        }
        root.addView(buffering, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setContentView(root)
        val p = EpisodePlayer(this, surface, "ép. ${ref.episode} (Vol. ${disc?.volume})", choice, object : EpisodePlayer.Listener {
            override fun onError(message: String, flacFailed: Boolean, reconnect: Boolean) {
                buffering.visibility = View.GONE
                overlay.removeAllViews(); overlay.addView(overlayText)
                overlayText.text = message
                val now = playing
                val current = player?.track
                if (flacFailed && now != null && current != null) {
                    // S8 : la piste illisible n'est plus proposée ; l'autre l'est
                    now.failed += current.id
                    now.tracks.filter { it.id !in now.failed }.forEach { t ->
                        overlay.addView(button("Écouter ${t.shortLabel}") { overlay.visibility = View.GONE; player?.retryWith(t) })
                    }
                } else if (reconnect) {
                    // FEAT-030c S6 : accès révoqué → reconnexion (la position est gardée par la reprise)
                    overlay.addView(button("Se reconnecter") { saveResume(); stopPlayer(); showSignIn() })
                } else overlay.addView(button("Réessayer") { overlay.visibility = View.GONE; player?.retry() })
                overlay.addView(button("Retour") { onBackPressed() })
                overlay.visibility = View.VISIBLE
                bar.hide()
            }
            override fun onEnded() { saveResume(); stopPlayer(); showEpisodes() }
            override fun onBuffering(percent: Int?) {
                if (percent == null) buffering.visibility = View.GONE
                else { buffering.text = "Mise en mémoire… $percent %"; buffering.visibility = View.VISIBLE }
            }
        })
        player = p
        bar.attach(p, chapters)
        root.setOnClickListener { if (overlay.visibility != View.VISIBLE) bar.toggle() }
        p.play(tl, chapters, "https://www.googleapis.com/drive/v3/files/${target.key}?alt=media", auth, track, startMs, openMs)
        bar.show()
    }

    /**
     * FEAT-030b Q3 — barre en surimpression au toucher (masquée après 3 s de lecture) : lecture/pause, −10 s, +10 s,
     * chapitre précédent / suivant, curseur (position pendant le glissement, saut au relâcher), bouton « Piste ».
     */
    private inner class PlayerBar(root: FrameLayout) {
        private val panel = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.argb(170, 0, 0, 0)); setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        private val time = text("", 18f).apply { setTextColor(Color.WHITE) }
        private val seek = SeekBar(this@MainActivity)
        private val buttons = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        private val tracksRow = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; visibility = View.GONE }
        private lateinit var pause: Button
        private lateinit var trackButton: Button
        private var dragging = false
        private var p: EpisodePlayer? = null
        private var chapters: EpisodeChapters? = null
        private val hide = Runnable { if (p?.isPlaying == true && !dragging) hide() }
        private val update = object : Runnable {
            override fun run() {
                val pl = p ?: return
                if (player !== pl) return
                if (!dragging) render(pl.positionMs)
                pause.text = if (pl.isPlaying) "Pause" else "Lecture"
                trackButton.text = "Piste : ${pl.track?.shortLabel ?: "—"}"
                maybeSaveResume()
                main.postDelayed(this, 500)
            }
        }

        init {
            val row = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(seek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(time)
            panel.addView(tracksRow)
            panel.addView(row)
            panel.addView(buttons)
            root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
            panel.visibility = View.GONE
            panel.isClickable = true                    // un toucher sur la barre ne la masque pas
        }

        private fun render(posMs: Long) {
            val dur = chapters?.durationMs ?: 0
            if (dur > 0) seek.progress = (posMs * 1000 / dur).toInt()
            time.text = "  ${Jumps.clock(posMs)} / ${Jumps.clock(dur)}"
        }

        fun attach(pl: EpisodePlayer, ch: EpisodeChapters) {
            p = pl; chapters = ch
            seek.max = 1000
            fun act(kind: JumpKind, target: (Long) -> Long?) {
                val to = target(pl.positionMs) ?: return
                pl.seekTo(to, kind); render(to); show()
            }
            pause = button("Pause") { pl.togglePause(); show() }
            buttons.addView(button("⏮ Chapitre") { act(JumpKind.PREV_CHAPTER) { Jumps.previousChapter(it, ch) } })
            buttons.addView(button("−10 s") { act(JumpKind.BACK10) { Jumps.back10(it, ch) } })
            buttons.addView(pause)
            buttons.addView(button("+10 s") { act(JumpKind.FORWARD10) { Jumps.forward10(it, ch) } })
            buttons.addView(button("Chapitre ⏭") { act(JumpKind.NEXT_CHAPTER) { Jumps.nextChapter(it, ch) } })
            trackButton = button("Piste") { toggleTracks() }
            buttons.addView(trackButton)
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) time.text = "  ${Jumps.clock(progress * ch.durationMs / 1000)} / ${Jumps.clock(ch.durationMs)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar) { dragging = true; main.removeCallbacks(hide) }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    dragging = false
                    pl.seekTo(Jumps.slider(sb.progress * ch.durationMs / 1000, ch), JumpKind.SLIDER)
                    show()
                }
            })
            main.post(update)
        }

        private fun toggleTracks() {
            val pl = p ?: return
            val now = playing ?: return
            if (tracksRow.visibility == View.VISIBLE) { tracksRow.visibility = View.GONE; return }
            tracksRow.removeAllViews()
            for (t in now.tracks.filter { it.id !in now.failed }) {
                tracksRow.addView(button((if (t.id == pl.track?.id) "● " else "") + t.shortLabel) {
                    tracksRow.visibility = View.GONE
                    prefs.edit().putString("track_pref", t.id).apply()        // S2 / Q5 : préférence globale
                    LightLog.i("Piste choisie : ${t.id}")
                    pl.switchTrack(t)
                    show()
                })
            }
            tracksRow.visibility = View.VISIBLE
            show()
        }

        fun show() {
            panel.visibility = View.VISIBLE
            main.removeCallbacks(hide)
            main.postDelayed(hide, 3_000)
        }

        fun hide() { panel.visibility = View.GONE; tracksRow.visibility = View.GONE }

        fun toggle() { if (panel.visibility == View.VISIBLE) hide() else show() }
    }

    /** S4 / A5 — point de reprise toutes les 10 s pendant la lecture. */
    private fun maybeSaveResume() {
        val now = playing ?: return
        val t = SystemClock.elapsedRealtime()
        if (ResumeStore.due(t, now.lastSave)) { now.lastSave = t; saveResume() }
    }

    /** S4 — enregistre (ou efface : début < 10 s, aperçu atteint) le point de reprise de l'épisode en cours. */
    private fun saveResume() {
        val now = playing ?: return
        val p = player ?: return
        resumes?.save(now.ref.episode, p.positionMs, now.chapters, p.track?.id)
    }

    private fun stopPlayer() {
        player?.release(); player = null
        playing = null
        glView = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // --- diagnostic ------------------------------------------------------------------------------------------

    private fun showDecoders() {
        screen = Screen.DECODERS
        val col = page("Décodeurs")
        val body = text("Lecture des décodeurs…", 16f).apply { typeface = android.graphics.Typeface.MONOSPACE }
        col.addView(ScrollView(this).apply { addView(body) })
        background({ "GPU : ${Diagnostics.gpu()}\n\n" + Diagnostics.decodersText() }) { r ->
            body.text = r.getOrElse { "Erreur : ${it.message}" }
            r.onSuccess { LightLog.i("Écran Décodeurs affiché") }
        }
    }

    private fun exportLogs() {
        background({ LogsProvider.export(this) }) { r ->
            r.onSuccess { startActivity(it) }.onFailure { LightLog.e("Export des journaux", it) }
        }
    }
}

/** FEAT-030b — catalogues fusionnés et FLAC du dossier choisi. */
class FolderMedia(val catalog: DvdCatalog, val flacs: List<FlacFile>)

/** FEAT-030b — l'épisode en cours : pour le point de reprise et le changement de piste. */
class Playing(val ref: EpisodeRef, val chapters: EpisodeChapters, val tracks: List<EpisodeTrack>) {
    val failed = HashSet<String>()
    var lastSave = 0L
}

/** Préférences Android vues comme [KeyValueStore] (points de reprise). */
class PrefsStore(private val p: android.content.SharedPreferences) : KeyValueStore {
    override fun get(key: String): String? = p.getString(key, null)
    override fun put(key: String, value: String) { p.edit().putString(key, value).apply() }
    override fun remove(key: String) { p.edit().remove(key).apply() }
}

/** Cadre au rapport largeur / hauteur fixe (image 4:3 entière, centrée). */
class AspectFrame(context: Context, private val ratio: Float) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val (tw, th) = if (w > h * ratio) (h * ratio).toInt() to h else w to (w / ratio).toInt()
        super.onMeasure(MeasureSpec.makeMeasureSpec(tw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(th, MeasureSpec.EXACTLY))
    }
}
