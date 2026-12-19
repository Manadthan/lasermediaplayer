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
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import io.github.manadthan.lmplight.core.DecoderRule
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmplight.core.DriveFolder
import io.github.manadthan.lmplight.core.EpisodeRef
import io.github.manadthan.lmplight.core.EpisodeTimeline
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
 * Retour : lecture → épisodes → ISO → choix du dossier (sous-dossier → parent) → sortie.
 * Interface en vues Android simples (pas de Compose, pas d'AppCompat) : APK léger.
 */
@UnstableApi
class MainActivity : Activity() {
    private enum class Screen { HOME, ISOS, EPISODES, PLAYER, DECODERS }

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
        glView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        glView?.onResume()
    }

    @Deprecated("Retour Android (API 28)")
    override fun onBackPressed() {
        when (screen) {
            Screen.PLAYER -> { stopPlayer(); showEpisodes() }
            Screen.EPISODES -> showIsos(reload = false)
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

    private fun list(col: LinearLayout, items: List<String>, onClick: (Int) -> Unit) {
        val lv = ListView(this)
        lv.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply { textSize = 20f; minHeight = dp(56) }
        }
        lv.setOnItemClickListener { _, _, pos, _ -> onClick(pos) }
        col.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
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
        runCatching { source?.close() }; source = null; disc = null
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
            LightDisc.open(s)
        }) { r ->
            col.removeView(status)
            r.onSuccess { opened ->
                disc = opened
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
        list(col, d.episodes.map { it.label }) { i -> openEpisode(d.episodes[i]) }
    }

    // --- lecture ---------------------------------------------------------------------------------------------

    private fun openEpisode(ref: EpisodeRef) {
        val d = disc ?: return
        val src = source ?: return
        val target = iso ?: return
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
            LightLog.i("Épisode ${ref.episode} : ${cells.size} cellules, chronologie en ${SystemClock.elapsedRealtime() - t0} ms")
            tl
        }) { r ->
            r.onSuccess { tl -> startPlayer(ref, tl, target, choice, SystemClock.elapsedRealtime() - t0) }
                .onFailure { e ->
                    LightLog.e("Préparation de ${ref.label} : ${DriveBrowser.message(e)}")
                    val c = page(ref.label)
                    error(c, DriveBrowser.message(e)) { openEpisode(ref) }
                }
        }
    }

    private fun startPlayer(ref: EpisodeRef, tl: EpisodeTimeline, target: CloudIso, choice: VideoDecoderChoice, openMs: Long) {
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
        root.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        val p = EpisodePlayer(this, surface, "ép. ${ref.episode} (Vol. ${disc?.volume})", choice, object : EpisodePlayer.Listener {
            override fun onError(message: String) {
                overlay.removeAllViews(); overlay.addView(overlayText)
                overlayText.text = message
                overlay.addView(button("Réessayer") { overlay.visibility = View.GONE; player?.retry() })
                overlay.addView(button("Retour") { onBackPressed() })
                overlay.visibility = View.VISIBLE
            }
            override fun onEnded() { stopPlayer(); showEpisodes() }
        })
        player = p
        root.setOnClickListener { if (overlay.visibility != View.VISIBLE) p.togglePause() }
        p.play(tl, "https://www.googleapis.com/drive/v3/files/${target.key}?alt=media", auth, openMs)
    }

    private fun stopPlayer() {
        player?.release(); player = null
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

/** Cadre au rapport largeur / hauteur fixe (image 4:3 entière, centrée). */
class AspectFrame(context: Context, private val ratio: Float) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val (tw, th) = if (w > h * ratio) (h * ratio).toInt() to h else w to (w / ratio).toInt()
        super.onMeasure(MeasureSpec.makeMeasureSpec(tw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(th, MeasureSpec.EXACTLY))
    }
}
