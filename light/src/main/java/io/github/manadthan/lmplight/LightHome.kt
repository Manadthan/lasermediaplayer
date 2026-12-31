package io.github.manadthan.lmplight

import android.annotation.SuppressLint
import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.os.Handler
import android.os.Parcelable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.manadthan.lmplight.core.BoxSet
import io.github.manadthan.lmplight.core.BoxState
import io.github.manadthan.lmplight.core.CdDisc
import io.github.manadthan.lmplight.core.CdEntry
import io.github.manadthan.lmplight.core.CoverShape
import io.github.manadthan.lmplight.core.CdImage
import io.github.manadthan.lmplight.core.CdResumeStore
import io.github.manadthan.lmplight.core.DiscState
import io.github.manadthan.lmplight.core.EpisodeBadges
import io.github.manadthan.lmplight.core.HomeCase
import io.github.manadthan.lmplight.core.HomeEpisode
import io.github.manadthan.lmplight.core.HomeFacts
import io.github.manadthan.lmplight.core.HomeFilter
import io.github.manadthan.lmplight.core.HomeKind
import io.github.manadthan.lmplight.core.HomeShelf
import io.github.manadthan.lmplight.core.HomeSort
import io.github.manadthan.lmplight.core.HomeStatus
import io.github.manadthan.lmplight.core.HomeView
import io.github.manadthan.lmplight.core.Jumps
import io.github.manadthan.lmplight.core.LastPlayed
import io.github.manadthan.lmplight.core.LibraryItem
import io.github.manadthan.lmplight.core.LightPalette
import io.github.manadthan.lmplight.core.Series
import io.github.manadthan.lmplight.core.SeriesDisc
import io.github.manadthan.lmplight.core.SeriesShelf
import io.github.manadthan.lmplight.core.ShelfEntry
import io.github.manadthan.lmplight.core.VolumeProgress
import io.github.manadthan.lmplight.core.TvFocusRule
import io.github.manadthan.lmplight.core.entries
import java.io.File
import java.util.concurrent.Executor

/** FEAT-047 — ce que l'accueil retrouve en revenant d'un autre écran (épisodes, lecture, réglages). */
class HomeState(var view: HomeView = HomeView.GRID, var sort: HomeSort = HomeSort.NAME) {
    /** Vue « Rangées » : série affichée seule (clé) ; null : « Toutes ». */
    var series: String? = null
    /** FEAT-066 : page de coffret ouverte (série, coffret) par-dessus la vue en cours ; son défilement. */
    var box: Pair<String, String>? = null
    var boxScroll: Parcelable? = null
    /** FEAT-109 : recherche et filtres, communs à la grille et à la liste. */
    var query = ""
    var filter = HomeFilter()
    /** Défilement de chaque vue, des rangées et des puces. */
    val scroll = HashMap<String, Parcelable>()
    val rowScroll = HashMap<String, Parcelable>()
    var chipScroll = 0
    /** Ordre des rangées à l'enregistrement du défilement : s'il a changé (lecture entre-temps), retour en haut. */
    var order: List<String> = emptyList()
}

/** FEAT-047 — contenu de l'accueil, calculé une fois par affichage de la bibliothèque. */
class HomeData(
    val items: List<LibraryItem>,
    val series: List<Series>,
    val resume: List<LastPlayed>,
    val pinned: Set<String>,
    /** Téléchargement en cours ou partiel : pourcentage affiché sur la jaquette. */
    val downloading: Map<String, Int>,
    val partial: Map<String, Int>,
    val progress: Map<String, VolumeProgress>,
    val last: Map<String, LastPlayed>,
    /** FEAT-061 : CD copiés ; rangée « CD audio » s'il y en a. */
    var cds: List<CdDisc> = emptyList(),
    /** FEAT-066 : cases de la rangée des CD (coffrets regroupés). */
    private val arrangeCds: (List<CdDisc>) -> List<CdEntry> = { l -> l.map { CdEntry.One(it) } },
    /** FEAT-109 : date d'arrivée et `discId` des ISO sur Drive ; reprises des CD. */
    private val added: Map<String, Long> = emptyMap(),
    private val driveIds: Map<String, String> = emptyMap(),
    private val cdResumes: CdResumeStore? = null,
) {
    private var built: Pair<List<CdDisc>, HomeShelf>? = null

    /** FEAT-109 — toutes les cases, refaites quand les CD arrivent. */
    val shelf: HomeShelf get() = built?.takeIf { it.first === cds }?.second ?: HomeShelf(series, cdEntries, HomeFacts(
        state = ::stateOf, touched = { !progressOf(it.item).isUnwatched }, pinned = { it.isoKey in pinned },
        playedAt = { last[it.isoKey]?.updatedAtMs ?: 0 }, addedAt = { added[it.isoKey] ?: 0 }, driveDiscId = { driveIds[it.isoKey] },
        cdStarted = { cdResumes?.get(it) != null }, cdPlayedAt = { cdResumes?.playedAt(it) ?: 0 },
    )).also { built = cds to it }

    val cdEntries: List<CdEntry> get() = arrangeCds(cds)
    fun stateOf(disc: SeriesDisc) = DiscState.of(progressOf(disc.item), last[disc.isoKey])
    fun box(at: Pair<String, String>): Pair<Series, BoxSet>? = series.firstOrNull { it.key == at.first }?.let { s ->
        s.entries.firstNotNullOfOrNull { (it as? ShelfEntry.Box)?.box?.takeIf { b -> b.key == at.second } }?.let { s to it }
    }
    fun progressOf(item: LibraryItem) = progress[item.iso.key] ?: VolumeProgress.UNKNOWN
    fun find(isoKey: String): Pair<Series, SeriesDisc>? =
        series.firstNotNullOfOrNull { s -> s.discs.firstOrNull { it.isoKey == isoKey }?.let { s to it } }
}

/**
 * FEAT-047 S5 — jaquettes hors du fil principal : celle du disque, sinon celle d'un disque de sa série (décodée une seule
 * fois, sous la clé du disque qui la fournit). [fileOf] peut lire le réseau (cache disque de `CloudMediaCache`).
 */
class CoverLoader(private val exec: Executor, private val main: Handler, private val fileOf: (SeriesDisc) -> File?) {
    private val sourceOf = HashMap<String, String>()
    private val none = HashSet<String>()
    private val waiting = HashMap<String, ArrayList<(Bitmap?) -> Unit>>()

    fun cached(disc: SeriesDisc): Bitmap? = CoverBitmaps.get(sourceOf[disc.isoKey] ?: disc.isoKey)

    fun load(series: Series, disc: SeriesDisc, width: Int, done: (Bitmap?) -> Unit) {
        val key = disc.isoKey
        if (key in none) return done(null)
        waiting[key]?.let { it += done; return }
        waiting[key] = arrayListOf(done)
        exec.execute {
            var from: String? = null
            var bmp: Bitmap? = null
            for (c in SeriesShelf.coverCandidates(series, disc)) {
                bmp = CoverBitmaps.get(c.isoKey) ?: runCatching { fileOf(c)?.let { CoverBitmaps.load(c.isoKey, it, width) } }.getOrNull()
                if (bmp != null) { from = c.isoKey; break }
            }
            main.post {
                if (from == null) none += key else sourceOf[key] = from
                waiting.remove(key)?.forEach { it(bmp) }
            }
        }
    }
}

/**
 * FEAT-047 — accueil de LMP Light. Vue « Rangées » : puces des séries, « Reprendre », une rangée de jaquettes par série, une
 * série seule en grille. FEAT-109 : vues « Grille » et « Liste » de toutes les cases, avec filtres et tri ; la recherche est dans
 * l'en-tête des trois. Une seule liste recyclée ([GridLayoutManager]) dont les rangées sont elles-mêmes recyclées : seules les
 * jaquettes visibles et leurs voisines sont chargées.
 */
@SuppressLint("ViewConstructor")
class LightHome(private val act: Activity, private val state: HomeState, private val covers: CoverLoader, private val cb: Callbacks) :
    LinearLayout(act) {

    interface Callbacks {
        fun openDisc(disc: SeriesDisc)
        fun resume(last: LastPlayed, disc: SeriesDisc)
        fun editSeries(series: Series)
        fun moveDisc(series: Series, disc: SeriesDisc)
        fun settings()
        fun toggleOffline()
        fun refresh()
        fun openCd(cd: CdDisc)
        /** FEAT-066 : page d'un coffret de CD ; corriger un coffret (appui long). */
        fun openCdBox(box: CdEntry.Box)
        fun editBox(series: Series, box: BoxSet)
        fun editCdBox(box: CdEntry.Box)
        fun moveCd(cd: CdDisc)
        /** Pochette de [cd], tout de suite si elle est en mémoire ; null : aucune. [small] : case de la grille. */
        fun cdCover(cd: CdDisc, small: Boolean, done: (Bitmap?) -> Unit)
        /** FEAT-109 : vue et tri à retrouver au prochain lancement. */
        fun keepView(view: HomeView, sort: HomeSort)
    }

    private sealed class Row {
        class Resume(val cards: List<LastPlayed>) : Row()
        class Shelf(val series: Series) : Row()
        class Cds(val cds: List<CdEntry>) : Row()
        class Title(val series: Series) : Row()
        class Cell(val series: Series, val entry: ShelfEntry) : Row()
        class Section(val title: String, val count: String) : Row()
        class Case(val case: HomeCase) : Row()
        class Episode(val episode: HomeEpisode) : Row()
        class BoxTitle(val series: Series, val box: BoxSet) : Row()
        class BoxDisc(val series: Series, val disc: SeriesDisc) : Row()
        class Message(val text: String, val action: String?, val onClick: () -> Unit) : Row()
    }

    var data: HomeData? = null
        private set
    /** Bandeaux posés par l'activité (mise à jour, état de la liste). */
    val notices = LinearLayout(act).apply { orientation = VERTICAL }
    private val top = LinearLayout(act).apply { orientation = VERTICAL }
    private val list = RecyclerView(act)
    private val pool = RecyclerView.RecycledViewPool().apply { setMaxRecycledViews(DISC, 24) }
    private var rows: List<Row> = emptyList()
    private var chips: HorizontalScrollView? = null
    private var offlineLabel = ""
    private var offlineOn = false
    private val boundRows = HashSet<RowHolder>()

    /** Ce que montre la liste. */
    private enum class Body { BOX, ROWS, SERIES, GRID, LIST }
    private var shownKey: String? = null
    /** Puces sous l'en-tête : séries, ou filtres et tri ; refaites sans toucher au champ de recherche. */
    private val under = LinearLayout(act).apply { orientation = VERTICAL }
    private var field: EditText? = null
    private val tabs = LinkedHashMap<HomeView, Button>()
    private val filterChips = LinkedHashMap<HomeFilterChip, Button>()
    private var sortChip: Button? = null
    private data class HomeFilterChip(val kind: HomeKind? = null, val status: HomeStatus? = null)

    /** FEAT-068 : vues refaites (série choisie, recherche, liste relue). */
    var onRendered: (() -> Unit)? = null
    /** FEAT-068 : marges de sécurité d'une TV, en plus de celles des rangées. */
    private val edge = if (Tv.on) Tv.EDGE_H - MARGIN else 0

    init {
        orientation = VERTICAL
        setBackgroundColor(LightPalette.BG_DEEP)
        if (Tv.on) setPadding(dp(edge), dp(Tv.EDGE_V - 12), dp(edge), dp(Tv.EDGE_V)) else isFocusableInTouchMode = true
        addView(top, LayoutParams(MATCH, WRAP))
        addView(notices, LayoutParams(MATCH, WRAP).apply { marginStart = dp(MARGIN); marginEnd = dp(MARGIN) })
        list.setPadding(0, dp(4), 0, dp(24))
        list.clipToPadding = false
        list.itemAnimator = null
        list.adapter = Adapter()
        addView(list, LayoutParams(MATCH, 0, 1f))
    }

    private fun dp(v: Int) = LightStyle.dp(act, v)
    private val landscape get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private val coverW get() = if (landscape) 168 else 156
    private val widthDp get() = resources.configuration.screenWidthDp - 2 * edge
    /** FEAT-109 S2 : grille serrée, 8 jaquettes par ligne sur 1024 dp ; la largeur restante va aux jaquettes. */
    private val caseMargin get() = if (widthDp < 600) 16 else MARGIN
    private val caseCols get() = ((widthDp - 2 * caseMargin + CASE_GAP) / (CASE_W + CASE_GAP)).coerceAtLeast(2)
    private val caseW get() = (widthDp - 2 * caseMargin + CASE_GAP) / caseCols - CASE_GAP
    private fun columns() = ((resources.configuration.screenWidthDp - 2 * edge - 2 * MARGIN + GAP) / (coverW + GAP)).coerceAtLeast(2)

    /** Bouton « Hors-ligne (n) » de l'en-tête. */
    fun setOffline(label: String, on: Boolean) { offlineLabel = label; offlineOn = on }

    fun show(d: HomeData?) { data = d; render() }

    /** FEAT-061 : CD lus après l'affichage de l'accueil ; positions de défilement gardées. */
    fun showCds(cds: List<CdDisc>) {
        val d = data ?: return
        if (d.cds == cds) return
        d.cds = cds
        save()
        if (state.box != null) return
        chips(rebuild = true)
        body()
    }

    /** Retour Android (FEAT-109 S10) ; faux : plus rien à refermer sur l'accueil. */
    fun back(): Boolean {
        when {
            state.box != null -> closeBox()
            state.view == HomeView.ROWS && state.series != null && (data?.series?.size ?: 0) > 1 -> select(null)
            state.query.isNotEmpty() -> { hideKeyboard(); field?.setText("") }
            state.filter.active && state.view != HomeView.ROWS -> filter(HomeFilter())
            else -> return false
        }
        return true
    }

    private fun select(key: String?) { save(); state.series = key; state.scroll.remove(Body.SERIES.name); render() }

    /** FEAT-066 S2 — page d'un coffret ; la vue d'où l'on vient garde sa position. */
    private fun openBox(series: Series, box: BoxSet) { save(); state.box = series.key to box.key; state.boxScroll = null; render() }

    private fun closeBox() { state.box = null; state.boxScroll = null; render() }

    /** S1 — change de vue ; l'en-tête reste en place, avec le focus sur le bouton touché. */
    private fun choose(v: HomeView) {
        if (v == state.view) return
        save()
        state.view = v; state.series = null
        cb.keepView(v, state.sort)
        tabs.forEach { (x, b) -> style(b, x == v) }
        chips()
        body()
    }

    private fun filter(f: HomeFilter) { state.filter = f; renewed() }

    private fun nextSort() { state.sort = state.sort.next(); cb.keepView(state.view, state.sort); renewed() }

    /** Autres cases dans la même vue : retour en haut. */
    private fun renewed() {
        state.scroll.keys.removeAll { it != Body.ROWS.name }
        chips()
        if (shownKey == key()) { fill(); list.scrollToPosition(0) } else body()
    }

    /** S7 — à chaque lettre ; seuls les puces et la liste changent. */
    private fun typed(q: String) {
        val was = searching
        if (!was) save()
        state.query = q
        if (searching && !was) state.series = null
        if (!searching && was) {
            if (state.view == HomeView.ROWS) state.filter = HomeFilter()   // ses puces ne se voient que pendant la recherche
            chips(); body()
        } else if (searching) { state.scroll.remove(key()); chips(); if (shownKey == key()) { fill(); list.scrollToPosition(0) } else body() }
    }

    private fun showEverything() { state.query = ""; state.filter = HomeFilter(); state.scroll.keys.removeAll { it != Body.ROWS.name }; render() }

    private fun hideKeyboard() {
        (act.getSystemService(Activity.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
        if (Tv.on) list.requestFocus() else requestFocus()
    }

    /**
     * FEAT-068 S2 — haut / bas à la télécommande : rangée voisine amenée à l'écran, élément le plus proche en largeur.
     * RecyclerView seul recycle la rangée qui a le focus quand la suivante dépasse de l'écran, et le focus part en haut.
     * [focused] : bas de la liste, on n'en sort pas ; haut de la liste : [above].
     */
    private fun nextRow(focused: View, down: Boolean, cols: Int): View? {
        val item = list.findContainingItemView(focused) ?: return null
        val x = centerX(focused)
        // du bouton « tout afficher » à ses jaquettes
        if (down && focused is Button) (item as? ViewGroup)?.let { inner(it) }?.let { r -> closest(r, x)?.let { return it } }
        var pos = list.getChildAdapterPosition(item)
        if (pos < 0) return null
        while (true) {
            pos = TvFocusRule.neighbour(pos, down, cols, rows.size) { cell(rows[it]) } ?: return if (down) focused else above(x)
            val target = reveal(pos, down) ?: return focused
            val next = closest(inner(target) ?: target, x) ?: continue
            if (focused.isAttachedToWindow) return next
            // le défilement a recyclé la case qui avait le focus : Android planterait en cherchant sa place
            next.requestFocus()
            return focused
        }
    }

    /** FEAT-109 S14 — bandeau, puce ou bouton au-dessus de la liste : un titre de partie, sans focus, y retiendrait RecyclerView. */
    private fun above(x: Int): View? = listOf(notices, under, top).firstNotNullOfOrNull { closest(it, x) }

    private fun inner(item: View): RecyclerView? = (item as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { g.getChildAt(it) as? RecyclerView } }

    private fun centerX(v: View): Int { val at = IntArray(2); v.getLocationOnScreen(at); return at[0] + v.width / 2 }

    private fun closest(root: View, x: Int): View? =
        root.getFocusables(View.FOCUS_DOWN).filter { it.isShown && it !is RecyclerView && it !is HorizontalScrollView }.minByOrNull { kotlin.math.abs(centerX(it) - x) }

    /** Amène l'élément [pos] entier à l'écran (défilement immédiat). */
    private fun reveal(pos: Int, down: Boolean): View? {
        val lm = list.layoutManager ?: return null
        val step = (list.height / 3).coerceAtLeast(1) * if (down) 1 else -1
        var left = 40
        while (lm.findViewByPosition(pos) == null && left-- > 0) list.scrollBy(0, step)
        val v = lm.findViewByPosition(pos) ?: return null
        val low = v.bottom - (list.height - list.paddingBottom)
        val high = v.top - list.paddingTop
        if (high < 0) list.scrollBy(0, high) else if (low > 0) list.scrollBy(0, minOf(low, high))
        return lm.findViewByPosition(pos)
    }

    private val searching get() = state.query.isNotBlank()
    private val shown get() = when {
        state.box != null -> Body.BOX
        state.view == HomeView.ROWS && !searching -> if (state.series == null && (data?.series?.size ?: 0) > 1) Body.ROWS else Body.SERIES
        state.view == HomeView.LIST -> Body.LIST
        else -> Body.GRID
    }
    /** Vue dont on garde le défilement. */
    private fun key() = shown.name + if (searching && state.box == null) "|recherche" else ""
    /** Élément d'une grille : un par colonne ; tout autre élément prend la ligne. */
    private fun cell(r: Row?) = r is Row.Cell || (r is Row.Case && shown == Body.GRID)

    /** Garde les positions de défilement ; appelé avant de quitter l'accueil ou de changer de vue. */
    fun save() {
        if (rows.isEmpty()) return
        list.layoutManager?.onSaveInstanceState()?.let { pos -> shownKey?.let { k -> if (k == Body.BOX.name) state.boxScroll = pos else state.scroll[k] = pos } }
        if (shownKey == Body.ROWS.name) state.order = order()
        boundRows.forEach { it.save() }
        chips?.let { state.chipScroll = it.scrollX }
    }

    private fun order() = data?.let { d -> d.resume.map { it.isoKey } + d.series.map { it.key } }.orEmpty()

    fun render() {
        val d = data
        if (d != null && state.series != null && d.series.none { it.key == state.series }) state.series = null
        // coffret séparé, ou réduit à un disque : retour à la vue précédente
        val box = state.box?.let { d?.box(it) }
        if (d != null && box == null) state.box = null
        if (offlineOn) state.filter = state.filter.offline()
        top.removeAllViews(); under.removeAllViews()
        chips = null; field = null
        tabs.clear(); filterChips.clear()
        if (box != null) top.addView(bar(icon(R.drawable.ic_hud_back, "Retour") { closeBox() },
            label(box.first.name, 20f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(8), 0, 0, 0) }))
        else { header(); chips(rebuild = true) }
        body()
        onRendered?.invoke()
    }

    /** La liste de la vue en cours, à la position où elle a été laissée. */
    private fun body() {
        val now = shown
        shownKey = key()
        val cases = now == Body.GRID || now == Body.LIST
        val cols = when (now) { Body.GRID -> caseCols; Body.LIST -> 1; else -> columns() }
        val side = dp(when { now == Body.ROWS -> 0; cases -> caseMargin - CASE_GAP / 2; else -> MARGIN - GAP / 2 })
        val lm = object : GridLayoutManager(act, cols) {
            override fun onInterceptFocusSearch(focused: View, direction: Int): View? =
                if (Tv.on && (direction == View.FOCUS_DOWN || direction == View.FOCUS_UP)) nextRow(focused, direction == View.FOCUS_DOWN, cols)
                else super.onInterceptFocusSearch(focused, direction)
        }
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = if (cell(rows.getOrNull(position))) 1 else cols
        }
        list.setPadding(side, dp(4), side, dp(24))
        list.layoutManager = lm
        fill()
        if (now == Body.ROWS && state.order != order()) { state.scroll.remove(Body.ROWS.name); state.rowScroll.clear() }
        (if (now == Body.BOX) state.boxScroll else state.scroll[shownKey!!])?.let(lm::onRestoreInstanceState)
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun fill() {
        val d = data
        rows = when {
            d == null -> emptyList()
            state.box != null -> d.box(state.box!!)?.let { (s, b) -> listOf(Row.BoxTitle(s, b)) + b.discs.map { Row.BoxDisc(s, it) } }.orEmpty()
            d.series.isEmpty() && (d.cds.isEmpty() || (state.view == HomeView.ROWS && !searching)) -> listOf(
                if (offlineOn) Row.Message("Aucun disque téléchargé hors-ligne.", null) {}
                else Row.Message("Aucun ISO dans ce dossier ni ses sous-dossiers.", "Réglages") { cb.settings() },
            ) + cdRow(d)
            shown == Body.GRID || shown == Body.LIST -> cases(d)
            else -> {
                // S8 : une seule série → directement en grille
                val one = d.series.singleOrNull() ?: d.series.firstOrNull { it.key == state.series }
                val resume = if (d.resume.isEmpty() || (one != null && d.series.size > 1)) emptyList() else listOf(Row.Resume(d.resume))
                if (one == null) resume + d.series.map { Row.Shelf(it) } + cdRow(d)
                else resume + Row.Title(one) + one.entries.map { Row.Cell(one, it) } + if (d.series.size == 1) cdRow(d) else emptyList()
            }
        }
        list.adapter!!.notifyDataSetChanged()
    }

    /** FEAT-109 S2, S3, S7, S11 — les cases de DVD, puis de CD, puis les épisodes trouvés. */
    private fun cases(d: HomeData): List<Row> {
        val r = d.shelf.show(state.filter, state.sort, state.query)
        if (r.isEmpty) return listOf(Row.Message("Rien ne correspond à cette recherche ou à ce filtre.", "Tout afficher") { showEverything() })
        fun count(n: Int, one: String) = if (n > 1) "$n ${one}s" else "$n $one"
        fun section(title: String, l: List<HomeCase>) = if (l.isEmpty()) emptyList()
            else listOf(Row.Section(title, "${count(l.size, "case")}, ${count(l.sumOf { it.discCount }, "disque")}")) + l.map { Row.Case(it) }
        return section("DVD", r.dvds) + section("CD audio", r.cds) + if (r.episodes.isEmpty()) emptyList()
            else listOf(Row.Section("Épisodes et films", count(r.episodes.size, "résultat"))) + r.episodes.map { Row.Episode(it) }
    }

    private fun cdRow(d: HomeData): List<Row> = if (d.cds.isEmpty()) emptyList() else listOf(Row.Cds(d.cdEntries))

    // --- en-têtes ----------------------------------------------------------------------------------------------

    private fun label(s: String, size: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(act).apply {
        text = s; textSize = size
        setTextColor(if (secondary) LightPalette.TEXT_SECONDARY else LightPalette.TEXT_PRIMARY)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private fun chip(s: String, selected: Boolean, onClick: () -> Unit) = Button(act).apply {
        isAllCaps = false; text = s; textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minHeight = dp(48); minimumHeight = dp(48); minWidth = dp(48); minimumWidth = dp(48)
        setPadding(dp(20), 0, dp(20), 0)
        stateListAnimator = null
        style(this, selected)
        setOnClickListener { onClick() }
    }

    private fun style(b: Button, selected: Boolean) {
        b.isSelected = selected
        b.setTextColor(if (selected) LightPalette.BG_DEEP else LightPalette.TEXT_PRIMARY)
        b.background = LightStyle.ripple(act, if (selected) LightPalette.TEXT_PRIMARY else LightPalette.SURFACE, 24,
            strokeColor = if (selected) null else LightPalette.BORDER, darkRipple = selected)
    }

    private fun icon(res: Int, description: String, onClick: () -> Unit) = LightStyle.hudIconButton(act, res, description, 48, onClick = onClick)

    private fun bar(vararg views: View) = LinearLayout(act).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(MARGIN), dp(12), dp(MARGIN - 4), dp(8))
        views.forEach { addView(it) }
    }

    private fun chipRow(views: List<View>) = LightStyle.scrollRow(act, views, gapDp = 10).apply {
        clipToPadding = false
        setPadding(dp(MARGIN), dp(2), dp(MARGIN), dp(8))
    }

    /** FEAT-109 S1, S7 — en-tête des trois vues : une ligne, deux sous 900 dp, trois sur un téléphone. */
    private fun header() {
        val title = label("LMP Light", 24f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        // Hors-ligne, aucune requête Drive (S9) : pas de bouton « Actualiser »
        val actions = listOfNotNull(chip(offlineLabel, offlineOn) { cb.toggleOffline() }, Space(dp(8)),
            if (offlineOn) null else icon(R.drawable.ic_hud_refresh, "Actualiser la liste des ISO") { cb.refresh() },
            icon(R.drawable.ic_hud_settings, "Réglages") { cb.settings() })
        val search = searchField()
        val picker = viewPicker()
        fun row(vararg v: View) = top.addView(bar(*v))
        if (widthDp >= ONE_LINE_DP) row(title, search, picker, Space(dp(12)), *actions.toTypedArray())
        else {
            title.layoutParams = LayoutParams(0, WRAP, 1f)
            if (widthDp < 600) title.text = ""                             // téléphone : pas la place à côté des boutons
            row(title, *actions.toTypedArray())
            if (widthDp >= 600) row(search, picker) else { row(search); row(picker) }
        }
        top.addView(under, LayoutParams(MATCH, WRAP))
    }

    private fun viewPicker() = LinearLayout(act).apply {
        background = LightStyle.roundedBg(act, LightPalette.SURFACE, radiusDp = 24, strokeColor = LightPalette.BORDER)
        for (v in HomeView.entries) {
            val b = chip(v.label, state.view == v) { choose(v) }.apply {
                contentDescription = "Vue ${v.label}"
                setPadding(dp(14), 0, dp(14), 0)
                Tv.mark(this, "vue|$v", 0)
            }
            tabs[v] = b
            addView(b, LayoutParams(WRAP, WRAP))
        }
    }

    /**
     * Puces de la vue : séries en « Rangées » ; type, état et tri sinon. Des filtres déjà là changent sur place : le focus y reste.
     * [rebuild] : séries ou CD changés.
     */
    private fun chips(rebuild: Boolean = false) {
        val d = data
        val filters = state.view != HomeView.ROWS || searching
        if (!filters || d == null) {
            if (filterChips.isNotEmpty() || rebuild || chips == null) { under.removeAllViews(); filterChips.clear(); chips = null; if (d != null) seriesChips(d) }
            return
        }
        if (filterChips.isEmpty()) {
            under.removeAllViews(); chips = null
            val kinds = if (offlineOn) listOf(HomeKind.ALL) else HomeKind.entries
            val statuses = HomeStatus.entries.filter { !offlineOn || it != HomeStatus.PINNED }
            fun add(c: HomeFilterChip, tap: () -> Unit) = chip("", false, tap).also { filterChips[c] = it; Tv.mark(it, "puce|$c", 0) }
            val views = kinds.map { k -> add(HomeFilterChip(kind = k)) { filter(if (offlineOn) HomeFilter() else state.filter.copy(kind = k)) } } +
                Space(dp(6)) + statuses.map { s -> add(HomeFilterChip(status = s)) { filter(state.filter.toggle(s)) } } + Space(dp(6)) +
                chip("", false) { nextSort() }.also { sortChip = it; Tv.mark(it, "tri", 0) }
            under.addView(chipRow(views), LayoutParams(MATCH, WRAP))
        }
        for ((c, b) in filterChips) {
            val wanted = if (c.status != null) state.filter.copy(status = c.status) else if (offlineOn) HomeFilter() else state.filter.copy(kind = c.kind!!)
            style(b, if (c.status != null) state.filter.status == c.status else if (offlineOn) !state.filter.active else state.filter.kind == c.kind)
            b.text = "${c.status?.label ?: c.kind!!.label} (${d.shelf.count(wanted, state.query)})"
        }
        sortChip?.apply { text = "Tri : ${state.sort.label}"; contentDescription = "Tri : ${state.sort.label}. Toucher pour « ${state.sort.next().label} »" }
    }

    private fun seriesChips(d: HomeData) {
        if (d.series.size < 2) return
        val views = listOf(chip("Toutes", state.series == null) { if (state.series != null) select(null) }) +
            d.series.map { s -> chip(s.name, state.series == s.key) { if (state.series != s.key) select(s.key) } } +
            // FEAT-061 : la rangée des CD est la dernière ; la puce y mène
            (if (d.cds.isEmpty()) emptyList() else listOf(chip("CD audio", false) {
                if (state.series != null) select(null)
                list.scrollToPosition(rows.lastIndex)
            }))
        chips = chipRow(views).also { row ->
            under.addView(row, LayoutParams(MATCH, WRAP))
            row.post { row.scrollTo(state.chipScroll, 0) }
        }
    }

    private inner class Space(w: Int) : View(act) { init { layoutParams = LayoutParams(w, 1) } }

    /** Champ de recherche et son bouton « Effacer » ; le clavier ne s'ouvre qu'au toucher. */
    private fun searchField(): View {
        val edit = LightStyle.styleEditText(act, EditText(act)).apply {
            setText(state.query)
            hint = "Titre, artiste, épisode ou son numéro"
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            minimumHeight = dp(48)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, _, _ -> hideKeyboard(); true }
        }
        Tv.mark(edit, "recherche", 0)
        val clear = icon(R.drawable.ic_home_close, "Effacer la recherche") { edit.setText(""); if (Tv.on) edit.requestFocus() }
        fun paint() { clear.visibility = if (state.query.isEmpty()) View.GONE else View.VISIBLE }
        paint()
        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val q = s?.toString().orEmpty()
                if (q == state.query) return
                typed(q)
                paint()
            }
        })
        field = edit
        return LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(edit, LayoutParams(0, WRAP, 1f))
            addView(clear)
            layoutParams = LayoutParams(0, WRAP, 1f).apply { marginStart = if (widthDp >= ONE_LINE_DP) dp(20) else 0; marginEnd = dp(12) }
        }
    }

    // --- liste -------------------------------------------------------------------------------------------------

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Resume, is Row.Shelf, is Row.Cds -> ROW
            is Row.Title -> TITLE
            is Row.Cell -> DISC
            is Row.Case -> if (shown == Body.GRID) CASE else LINE
            is Row.Section -> SECTION
            is Row.Episode -> EPISODE
            is Row.BoxTitle, is Row.BoxDisc -> BOX
            is Row.Message -> MESSAGE
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder = when (viewType) {
            ROW -> RowHolder()
            DISC -> DiscHolder(inGrid = true)
            CASE, LINE -> CaseHolder(inGrid = viewType == CASE)
            else -> object : RecyclerView.ViewHolder(LinearLayout(act).apply { layoutParams = RecyclerView.LayoutParams(MATCH, WRAP) }) {}
        }

        override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Resume -> (h as RowHolder).let { toEdges(it); it.bindResume(r.cards) }
                is Row.Cds -> (h as RowHolder).let { toEdges(it); it.bindCds(r.cds) }
                is Row.Shelf -> (h as RowHolder).bindShelf(r.series)
                is Row.Cell -> (h as DiscHolder).bind(r.series, r.entry, null, 5)
                is Row.Case -> (h as CaseHolder).bind(r.case)
                is Row.Section -> bindSection(h.itemView as LinearLayout, r)
                is Row.Episode -> bindEpisode(h.itemView as LinearLayout, r.episode)
                is Row.BoxTitle -> bindBoxTitle(h.itemView as LinearLayout, r.series, r.box)
                is Row.BoxDisc -> bindBoxDisc(h.itemView as LinearLayout, r.series, r.disc)
                is Row.Title -> (h.itemView as LinearLayout).apply {
                    removeAllViews()
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(GAP / 2), dp(8), dp(GAP / 2), dp(14))
                    addView(LinearLayout(act).apply {
                        orientation = VERTICAL
                        addView(label(r.series.name, 26f, bold = true))
                        addView(label(r.series.countLabel, 15f, secondary = true))
                    }, LayoutParams(0, WRAP, 1f))
                    if (!r.series.isOther) addView(LightStyle.button(act, "Renommer ou ranger") { cb.editSeries(r.series) }.apply { minimumHeight = dp(48) })
                }
                is Row.Message -> (h.itemView as LinearLayout).apply {
                    removeAllViews()
                    orientation = VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(16), dp(40), dp(16), dp(20))
                    addView(label(r.text, 17f, secondary = true).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(14)) })
                    r.action?.let { a -> addView(LightStyle.button(act, a, accent = true) { r.onClick() }.apply { minimumHeight = dp(48); Tv.mark(this, "message", Tv.ACTION) }, LayoutParams(WRAP, WRAP)) }
                }
            }
        }

        /** Série seule : la liste a déjà les marges de la grille, la rangée va jusqu'aux bords. */
        private fun toEdges(h: RowHolder) {
            val out = -list.paddingStart
            (h.itemView.layoutParams as MarginLayoutParams).apply { marginStart = out; marginEnd = out; leftMargin = out; rightMargin = out }
        }

        override fun onViewRecycled(h: RecyclerView.ViewHolder) {
            (h as? RowHolder)?.let { it.save(); boundRows -= it }
            (h as? DiscHolder)?.unbind()
            (h as? CaseHolder)?.unbind()
        }
    }

    private fun bindSection(v: LinearLayout, r: Row.Section) = v.run {
        removeAllViews()
        gravity = Gravity.BOTTOM
        setPadding(dp(CASE_GAP / 2), dp(10), dp(CASE_GAP / 2), dp(8))
        addView(label(r.title, 20f, bold = true).apply { isAccessibilityHeading = true })
        addView(label(r.count, 15f, secondary = true), LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
    }

    /** FEAT-109 S7 — un épisode ou un film trouvé ; un toucher ouvre son disque. */
    private fun bindEpisode(v: LinearLayout, e: HomeEpisode) {
        v.removeAllViews()
        v.setPadding(dp(CASE_GAP / 2), dp(4), dp(CASE_GAP / 2), dp(4))
        v.addView(LinearLayout(act).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            background = LightStyle.ripple(act, LightPalette.SURFACE, 12, strokeColor = LightPalette.BORDER)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addView(label(e.title, 16f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(label(e.place, 14f, secondary = true))
            contentDescription = "${e.title}, ${e.place}, ouvrir le disque"
            Tv.mark(this, "episode|${e.disc.isoKey}|${e.title}")
            setOnClickListener { cb.openDisc(e.disc) }
        }, LayoutParams(MATCH, WRAP))
    }

    /** FEAT-066 S2 — haut de la page d'un coffret : jaquette, nom, nombre de disques. */
    private fun bindBoxTitle(v: LinearLayout, s: Series, box: BoxSet) = v.run {
        removeAllViews()
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = null
        setOnClickListener(null); isClickable = false
        setOnLongClickListener(null); isLongClickable = false
        contentDescription = null
        setPadding(dp(GAP / 2), dp(4), dp(GAP / 2), dp(16))
        val image = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Jaquette ${box.name}"
        }
        val placeholder = label(box.name, 18f, bold = true).apply { gravity = Gravity.CENTER; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        val frame = FrameLayout(act).apply {
            background = LightStyle.coverPlaceholderBg(act)
            LightStyle.clipRounded(this, 12)
            addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(placeholder, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        addView(frame, LayoutParams(dp(140), dp(210)))
        showCover(image, s, box.discs[0]) { missing ->
            placeholder.visibility = if (missing) View.VISIBLE else View.GONE
            fitCover(frame, image, 140, 210)
        }
        addView(LinearLayout(act).apply {
            orientation = VERTICAL
            addView(label(box.name, 26f, bold = true))
            addView(label(box.countLabel, 16f, secondary = true))
            addView(LightStyle.button(act, "Séparer ou ranger") { cb.editBox(s, box) }.apply { minimumHeight = dp(48) },
                LayoutParams(WRAP, WRAP).apply { topMargin = dp(16) })
        }, LayoutParams(0, WRAP, 1f).apply { marginStart = dp(24) })
    }

    /** FEAT-066 S2 — un disque du coffret : numéro, contenu connu, état. */
    private fun bindBoxDisc(v: LinearLayout, s: Series, disc: SeriesDisc) {
        val d = data ?: return
        val key = disc.isoKey
        val st = d.stateOf(disc)
        val pinned = key in d.pinned
        val number = disc.box?.number ?: 0
        val content = disc.films.ifEmpty { listOf(disc.detail) }.joinToString(" · ")
        v.removeAllViews()
        v.orientation = VERTICAL
        v.setPadding(dp(GAP / 2), dp(5), dp(GAP / 2), dp(5))
        val card = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(80)
            background = LightStyle.ripple(act, LightPalette.SURFACE, 12, strokeColor = LightPalette.BORDER)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            addView(numberPill(26f).apply { text = "$number" }, LayoutParams(dp(56), dp(56)))
            addView(LinearLayout(act).apply {
                orientation = VERTICAL
                addView(label("Disque $number", 18f, bold = true))
                addView(label(content, 15f, secondary = true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
                st.fraction?.let { f -> addView(ThinProgressBar(act).apply { progress = f }, LayoutParams(MATCH, dp(6)).apply { topMargin = dp(8) }) }
            }, LayoutParams(0, WRAP, 1f).apply { marginStart = dp(16) })
            fun mark(res: Int, tint: Int) = addView(ImageView(act).apply {
                setImageResource(res)
                setColorFilter(tint, PorterDuff.Mode.SRC_IN)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(dp(24), dp(24)).apply { marginStart = dp(14) })
            if (!pinned) EpisodeBadges.forVolume(false, d.downloading[key], d.partial[key])?.let { addView(LightStyle.badge(act, it), LayoutParams(WRAP, WRAP).apply { marginStart = dp(14) }) }
            if (pinned) mark(R.drawable.ic_hud_offline, LightPalette.TEXT_PRIMARY)
            if (st.seen) mark(R.drawable.ic_home_check, LightPalette.SUCCESS)
            contentDescription = (listOf("Disque $number", content) + stateWords(st, pinned)).joinToString(", ")
            Tv.mark(this, "disque|$key")
            setOnClickListener { cb.openDisc(disc) }
            setOnLongClickListener { cb.moveDisc(s, disc); true }
        }
        v.addView(card, LayoutParams(MATCH, WRAP))
    }

    private fun stateWords(st: DiscState, pinned: Boolean) =
        listOfNotNull(if (st.seen) "vu" else null, if (st.fraction != null) "commencé" else null, if (pinned) "hors-ligne" else null)

    /** FEAT-066 — pastille : numéro du disque, dessiné par l'appli. */
    private fun numberPill(size: Float) = label("", size, bold = true).apply {
        gravity = Gravity.CENTER
        setTextColor(LightPalette.ACCENT_ON)
        background = LightStyle.roundedBg(act, LightPalette.ACCENT, radiusDp = 10)
    }

    /** Boîte carrée : sa case [frame] (et sa pile) l'est aussi, l'image n'est pas coupée ; sinon [w] × [h]. */
    private fun fitCover(frame: View, image: ImageView, w: Int, h: Int) {
        val d = image.drawable
        val px = dp(if (d != null && CoverShape.isSquare(d.intrinsicWidth, d.intrinsicHeight)) w else h)
        frame.layoutParams.let { if (it.height != px) { it.height = px; frame.requestLayout() } }
    }

    /** Deux cartes qui dépassent derrière une jaquette : un coffret. */
    private inner class Stack(private val cover: View, w: Int, h: Int, private val step: Int = STEP) : FrameLayout(act) {
        private val backs = listOf(2, 1).map { i ->
            View(act).apply {
                background = LightStyle.roundedBg(act, if (i == 2) LightPalette.SURFACE else LightPalette.SURFACE_ELEVATED, radiusDp = 12, strokeColor = LightPalette.BORDER)
            }.also { addView(it, FrameLayout.LayoutParams(MATCH, MATCH).apply { setMargins(dp(step * i), dp(step * (2 - i)), dp(step * (2 - i)), dp(step * i)) }) }
        }
        init { addView(cover, FrameLayout.LayoutParams(MATCH, MATCH)); layoutParams = LinearLayout.LayoutParams(dp(w), dp(h)); show(false) }
        fun show(stacked: Boolean) {
            backs.forEach { it.visibility = if (stacked) VISIBLE else GONE }
            val m = if (stacked) dp(step * 2) else 0
            (cover.layoutParams as FrameLayout.LayoutParams).let { if (it.topMargin != m) { it.setMargins(0, m, m, 0); cover.requestLayout() } }
        }
    }

    /** Une rangée : titre, nombre de disques, jaquettes (ou cartes « Reprendre ») qui défilent horizontalement. */
    private inner class RowHolder : RecyclerView.ViewHolder(LinearLayout(act)) {
        private val title = label("", 22f, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val count = Button(act).apply {
            isAllCaps = false; textSize = 15f
            setTextColor(LightPalette.TEXT_SECONDARY)
            background = LightStyle.ripple(act, Color.TRANSPARENT, 24)
            minHeight = dp(48); minimumHeight = dp(48)
            stateListAnimator = null
            setPadding(dp(12), 0, dp(12), 0)
        }
        private val lm = LinearLayoutManager(act, LinearLayoutManager.HORIZONTAL, false).apply { initialPrefetchItemCount = 5 }
        private val row = RecyclerView(act)
        private var key: String? = null

        init {
            (itemView as LinearLayout).apply {
                orientation = VERTICAL
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(14) }
                addView(LinearLayout(act).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(48)
                    setPadding(dp(MARGIN), 0, dp(MARGIN - 12), 0)
                    addView(title, LayoutParams(0, WRAP, 1f))
                    addView(count, LayoutParams(WRAP, WRAP))
                }, LayoutParams(MATCH, WRAP))
                row.layoutManager = lm
                row.itemAnimator = null
                row.clipToPadding = false
                row.setPadding(dp(MARGIN - GAP / 2), 0, dp(MARGIN - GAP / 2), 0)
                addView(row, LayoutParams(MATCH, WRAP))
            }
        }

        fun save() { key?.let { k -> lm.onSaveInstanceState()?.let { state.rowScroll[k] = it } } }

        private fun attach(k: String, a: RecyclerView.Adapter<*>) {
            key = k
            boundRows += this
            row.adapter = a
            val pos = state.rowScroll[k]
            if (pos != null) lm.onRestoreInstanceState(pos) else lm.scrollToPositionWithOffset(0, 0)
        }

        fun bindResume(cards: List<LastPlayed>) {
            title.text = "Reprendre"
            count.visibility = View.GONE
            row.setRecycledViewPool(null)
            attach(RESUME_KEY, object : RecyclerView.Adapter<ResumeHolder>() {
                override fun getItemCount() = cards.size
                override fun getItemViewType(position: Int) = RESUME   // une rangée recyclée peut changer de sorte
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ResumeHolder()
                override fun onBindViewHolder(h: ResumeHolder, position: Int) = h.bind(cards[position])
            })
        }

        fun bindCds(cds: List<CdEntry>) {
            title.text = "CD audio"
            count.visibility = View.GONE
            row.setRecycledViewPool(null)
            attach(CD_KEY, object : RecyclerView.Adapter<CdHolder>() {
                override fun getItemCount() = cds.size
                override fun getItemViewType(position: Int) = CD
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = CdHolder()
                override fun onBindViewHolder(h: CdHolder, position: Int) = h.bind(cds[position])
            })
        }

        fun bindShelf(s: Series) {
            title.text = s.name
            count.visibility = View.VISIBLE
            count.text = "${s.countLabel} ›"
            count.contentDescription = "${s.name}, ${s.countLabel}, tout afficher"
            count.setOnClickListener { select(s.key) }
            row.setRecycledViewPool(pool)
            val lines = if (s.discs.any { it.films.isNotEmpty() }) 4 else 1
            val cases = s.entries
            attach(s.key, object : RecyclerView.Adapter<DiscHolder>() {
                override fun getItemCount() = cases.size
                override fun getItemViewType(position: Int) = DISC
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = DiscHolder(inGrid = false)
                override fun onBindViewHolder(h: DiscHolder, position: Int) = h.bind(s, cases[position], null, lines)
                override fun onViewRecycled(h: DiscHolder) = h.unbind()
            })
        }
    }

    private fun showCover(image: ImageView, series: Series, disc: SeriesDisc, onMissing: (Boolean) -> Unit) {
        image.tag = disc.isoKey
        image.animate().cancel()
        image.alpha = 1f
        val now = covers.cached(disc)
        image.setImageBitmap(now)
        onMissing(now == null)
        if (now != null) return
        covers.load(series, disc, dp(168)) { b ->
            if (b == null || image.tag != disc.isoKey) return@load
            image.setImageBitmap(b)
            onMissing(false)
            image.alpha = 0f
            image.animate().alpha(1f).setDuration(150).start()
        }
    }

    /** Pastille d'état posée sur une jaquette. */
    private fun mark(res: Int, tint: Int) = ImageView(act).apply {
        setImageResource(res)
        setColorFilter(tint, PorterDuff.Mode.SRC_IN)
        setPadding(dp(6), dp(6), dp(6), dp(6))
        background = LightStyle.circleRipple(act, LightPalette.HUD_SCRIM)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** FEAT-109 S2, S3 — une case, DVD ou CD : jaquette et deux lignes dans la grille, une ligne entière dans la liste. */
    private inner class CaseHolder(private val inGrid: Boolean) : RecyclerView.ViewHolder(LinearLayout(act)) {
        private val w = if (inGrid) caseW else LINE_W
        private val image = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val placeholder = label("", if (inGrid) 14f else 9f, bold = true).apply { gravity = Gravity.CENTER; setPadding(dp(4), dp(4), dp(4), dp(4)); maxLines = 4; ellipsize = TextUtils.TruncateAt.END }
        private val offline = mark(R.drawable.ic_hud_offline, LightPalette.TEXT_PRIMARY)
        private val seen = mark(R.drawable.ic_home_check, LightPalette.SUCCESS)
        private val transfer = FrameLayout(act)
        private val bar = ThinProgressBar(act)
        private val pill = numberPill(15f)
        private val status = label("", 15f, secondary = true)
        private val name = label("", if (inGrid) 14f else 17f, bold = true).apply { maxLines = if (inGrid) 3 else 2; ellipsize = TextUtils.TruncateAt.END }
        private val detail = label("", 13f, secondary = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val cover = FrameLayout(act).apply {
            background = LightStyle.coverPlaceholderBg(act)
            LightStyle.clipRounded(this, if (inGrid) 10 else 6)
            addView(placeholder, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        private val stack = Stack(cover, w, w * 3 / 2, CASE_STEP)

        init {
            (itemView as LinearLayout).apply {
                layoutParams = RecyclerView.LayoutParams(MATCH, WRAP)
                background = LightStyle.ripple(act, Color.TRANSPARENT, 10)
                addView(stack)
                if (inGrid) {
                    orientation = VERTICAL
                    setPadding(dp(CASE_GAP / 2), dp(4), dp(CASE_GAP / 2), dp(8))
                    fun corner(g: Int, size: Int = 26) = FrameLayout.LayoutParams(dp(size), dp(size), g).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }
                    cover.addView(offline, corner(Gravity.TOP or Gravity.START))
                    cover.addView(seen, corner(Gravity.TOP or Gravity.END))
                    cover.addView(transfer, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
                    cover.addView(pill, corner(Gravity.BOTTOM or Gravity.START, 28).apply { bottomMargin = dp(14) })
                    cover.addView(bar, FrameLayout.LayoutParams(MATCH, dp(5), Gravity.BOTTOM).apply { setMargins(dp(5), 0, dp(5), dp(5)) })
                    addView(name, LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
                    addView(detail, LayoutParams(MATCH, WRAP).apply { topMargin = dp(1) })
                } else {
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(84)
                    setPadding(dp(CASE_GAP / 2), dp(6), dp(CASE_GAP / 2), dp(6))
                    addView(LinearLayout(act).apply { orientation = VERTICAL; addView(name); addView(detail, LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) }) },
                        LayoutParams(0, WRAP, 1f).apply { marginStart = dp(16) })
                    fun end(v: View, w: Int, h: Int) = addView(v, LayoutParams(w, h).apply { marginStart = dp(12) })
                    end(transfer, WRAP, WRAP)
                    end(offline, dp(30), dp(30))
                    end(bar, dp(72), dp(6))
                    end(status, WRAP, WRAP)
                    end(seen, dp(30), dp(30))
                }
            }
        }

        fun bind(c: HomeCase) {
            val discs = if (c.discCount > 1) "${c.discCount} disques" else null
            val st = (c as? HomeCase.Dvd)?.state
            name.text = c.title
            placeholder.text = c.title
            detail.text = if (inGrid) c.subtitle else listOfNotNull(c.subtitle, discs).joinToString(" · ")
            stack.show(inGrid && discs != null)
            show(pill, inGrid && discs != null)
            pill.text = "${c.discCount}"
            show(offline, st?.offline == true)
            show(seen, st?.disc?.seen == true)
            show(bar, st?.disc?.fraction != null)
            bar.progress = st?.disc?.fraction ?: 0f
            status.text = when {
                st?.disc?.seen == true -> "Vu"
                st?.disc?.fraction != null -> "${kotlin.math.round(st.disc.fraction!! * 100).toInt()} %"
                c.inProgress -> "En cours"
                else -> ""
            }
            show(status, status.text.isNotEmpty())
            transfer.removeAllViews()
            when (c) { is HomeCase.Dvd -> bindDvd(c); is HomeCase.Cd -> bindCd(c) }
            itemView.contentDescription = listOfNotNull(if (c is HomeCase.Cd) "CD audio" else null, c.title, c.subtitle, discs,
                if (st?.disc?.seen == true) "vu" else if (c.inProgress) "commencé" else null, if (c.pinned) "téléchargé" else null).joinToString(", ")
        }

        private fun bindDvd(c: HomeCase.Dvd) {
            val d = data ?: return
            showCover(image, c.series, c.discs[0]) { missing ->
                show(placeholder, missing)
                fitCover(stack, image, w, w * 3 / 2)
            }
            when (val e = c.entry) {
                is ShelfEntry.One -> {
                    val key = e.disc.isoKey
                    if (!c.pinned) EpisodeBadges.forVolume(false, d.downloading[key], d.partial[key])?.let { transfer.addView(LightStyle.badge(act, it)) }
                    Tv.mark(itemView, "disque|$key")
                    itemView.setOnClickListener { cb.openDisc(e.disc) }
                    itemView.setOnLongClickListener { cb.moveDisc(c.series, e.disc); true }
                }
                is ShelfEntry.Box -> {
                    Tv.mark(itemView, "coffret|${c.series.key}|${e.box.key}")
                    itemView.setOnClickListener { openBox(c.series, e.box) }
                    itemView.setOnLongClickListener { cb.editBox(c.series, e.box); true }
                }
            }
        }

        private fun bindCd(c: HomeCase.Cd) {
            val cd = c.discs.firstOrNull { it.images[CdImage.FRONT] != null } ?: c.discs[0]
            stack.layoutParams.let { if (it.height != dp(w)) { it.height = dp(w); stack.requestLayout() } }   // pochette carrée
            image.tag = cd.folder
            image.animate().cancel(); image.alpha = 1f
            image.setImageBitmap(null)
            show(placeholder, true)
            if (cd.images[CdImage.FRONT] != null) cb.cdCover(cd, small = true) { b -> if (b != null && image.tag == cd.folder) { image.setImageBitmap(b); show(placeholder, false) } }
            when (val e = c.entry) {
                is CdEntry.One -> {
                    Tv.mark(itemView, "cd|${e.cd.folder}")
                    itemView.setOnClickListener { cb.openCd(e.cd) }
                    itemView.setOnLongClickListener { cb.moveCd(e.cd); true }
                }
                is CdEntry.Box -> {
                    Tv.mark(itemView, "cd|coffret|${e.discs[0].cd.folder}")
                    itemView.setOnClickListener { cb.openCdBox(e) }
                    itemView.setOnLongClickListener { cb.editCdBox(e); true }
                }
            }
        }

        private fun show(v: View, on: Boolean) { v.visibility = if (on) View.VISIBLE else View.GONE }

        fun unbind() { image.tag = null; image.setImageBitmap(null) }
    }

    /** Une jaquette, son état et son nom. */
    private inner class DiscHolder(inGrid: Boolean) : RecyclerView.ViewHolder(LinearLayout(act)) {
        private val image = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val placeholder = label("", 20f, bold = true).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(12), dp(12), dp(12)); maxLines = 5 }
        private val offline = mark(R.drawable.ic_hud_offline, LightPalette.TEXT_PRIMARY)
        private val seen = mark(R.drawable.ic_home_check, LightPalette.SUCCESS)
        private val transfer = FrameLayout(act)
        private val bar = ThinProgressBar(act)
        private val pill = numberPill(24f)
        private val stack: Stack
        private val name = label("", 16f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val detail = label("", 14f, secondary = true).apply { ellipsize = TextUtils.TruncateAt.END }

        init {
            val w = coverW
            val cover: FrameLayout
            (itemView as LinearLayout).apply {
                orientation = VERTICAL
                background = LightStyle.ripple(act, Color.TRANSPARENT, 12)
                setPadding(dp(GAP / 2), dp(4), dp(GAP / 2), dp(10))
                layoutParams = RecyclerView.LayoutParams(if (inGrid) MATCH else dp(w + GAP), WRAP)
                cover = FrameLayout(act).apply {
                    background = LightStyle.coverPlaceholderBg(act)
                    LightStyle.clipRounded(this, 12)
                    addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
                    addView(placeholder, FrameLayout.LayoutParams(MATCH, MATCH))
                    fun corner(g: Int) = FrameLayout.LayoutParams(dp(32), dp(32), g).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) }
                    addView(offline, corner(Gravity.TOP or Gravity.START))
                    addView(seen, corner(Gravity.TOP or Gravity.END))
                    addView(transfer, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.TOP or Gravity.START).apply { setMargins(dp(8), dp(8), dp(8), dp(8)) })
                    addView(pill, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), 0, 0, dp(20)) })
                    addView(bar, FrameLayout.LayoutParams(MATCH, dp(6), Gravity.BOTTOM).apply { setMargins(dp(8), 0, dp(8), dp(8)) })
                }
                stack = Stack(cover, w, w * 3 / 2)
                addView(stack)
                addView(name, LayoutParams(dp(w), WRAP).apply { topMargin = dp(8) })
                addView(detail, LayoutParams(dp(w), WRAP).apply { topMargin = dp(2) })
            }
        }

        fun bind(series: Series, entry: ShelfEntry, seriesName: String?, detailLines: Int) = when (entry) {
            is ShelfEntry.One -> bind(series, entry.disc, seriesName, detailLines)
            is ShelfEntry.Box -> bind(series, entry.box)
        }

        /** FEAT-066 S1 — un coffret : jaquette en pile, nom, nombre de disques, état de l'ensemble. */
        private fun bind(series: Series, box: BoxSet) {
            val d = data ?: return
            val st = BoxState.of(box.discs.map(d::stateOf), box.discs.map { it.isoKey in d.pinned })
            stack.show(true)
            pill.visibility = View.GONE
            showCover(image, series, box.discs[0], ::covered)
            placeholder.text = box.name
            state(st.disc, st.offline)
            transfer.removeAllViews()
            name.text = box.name
            detail.maxLines = 1
            detail.text = box.countLabel
            itemView.contentDescription = (listOf(series.name, "coffret ${box.name}", box.countLabel) + stateWords(st.disc, st.offline)).distinct().joinToString(", ")
            Tv.mark(itemView, "coffret|${series.key}|${box.key}")
            itemView.setOnClickListener { openBox(series, box) }
            itemView.setOnLongClickListener { cb.editBox(series, box); true }
        }

        private fun covered(missing: Boolean) {
            placeholder.visibility = if (missing) View.VISIBLE else View.GONE
            fitCover(stack, image, coverW, coverW * 3 / 2)
        }

        private fun state(st: DiscState, pinned: Boolean) {
            offline.visibility = if (pinned) View.VISIBLE else View.GONE
            seen.visibility = if (st.seen) View.VISIBLE else View.GONE
            bar.visibility = if (st.fraction != null) View.VISIBLE else View.GONE
            bar.progress = st.fraction ?: 0f
        }

        private fun bind(series: Series, disc: SeriesDisc, seriesName: String?, detailLines: Int) {
            val d = data ?: return
            val key = disc.isoKey
            val st = d.stateOf(disc)
            stack.show(false)
            pill.visibility = if (disc.box != null) View.VISIBLE else View.GONE
            pill.text = disc.box?.number?.toString().orEmpty()
            val pinned = key in d.pinned
            showCover(image, series, disc, ::covered)
            placeholder.text = disc.label
            state(st, pinned)
            transfer.removeAllViews()
            if (!pinned) EpisodeBadges.forVolume(false, d.downloading[key], d.partial[key])?.let { transfer.addView(LightStyle.badge(act, it)) }
            name.text = disc.label
            detail.maxLines = detailLines
            // coffret : un film par ligne
            val lines = disc.films.ifEmpty { listOf(disc.detail) }
            detail.text = (listOfNotNull(seriesName) + lines).joinToString("\n")
            itemView.contentDescription = listOfNotNull(
                seriesName ?: series.name, disc.label, disc.detail,
                if (st.seen) "vu" else null, if (st.fraction != null) "commencé" else null, if (pinned) "hors-ligne" else null,
            ).joinToString(", ")
            Tv.mark(itemView, "disque|$key")
            itemView.setOnClickListener { cb.openDisc(disc) }
            itemView.setOnLongClickListener { cb.moveDisc(series, disc); true }
        }

        fun unbind() { image.tag = null; image.setImageBitmap(null) }
    }

    /** FEAT-061 S1 — un CD : pochette carrée, album, artiste. */
    private inner class CdHolder : RecyclerView.ViewHolder(LinearLayout(act)) {
        private val image = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val placeholder = label("", 18f, bold = true).apply { gravity = Gravity.CENTER; setPadding(dp(12), dp(12), dp(12), dp(12)); maxLines = 4 }
        private val name = label("", 16f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val stack: Stack
        private val artist = label("", 14f, secondary = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }

        init {
            val w = coverW
            (itemView as LinearLayout).apply {
                orientation = VERTICAL
                background = LightStyle.ripple(act, Color.TRANSPARENT, 12)
                setPadding(dp(GAP / 2), dp(4), dp(GAP / 2), dp(10))
                layoutParams = RecyclerView.LayoutParams(dp(w + GAP), WRAP)
                stack = Stack(FrameLayout(act).apply {
                    background = LightStyle.coverPlaceholderBg(act)
                    LightStyle.clipRounded(this, 12)
                    addView(placeholder, FrameLayout.LayoutParams(MATCH, MATCH))
                    addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
                }, w, w)
                addView(stack)
                addView(name, LayoutParams(dp(w), WRAP).apply { topMargin = dp(8) })
                addView(artist, LayoutParams(dp(w), WRAP).apply { topMargin = dp(2) })
            }
        }

        fun bind(e: CdEntry) {
            stack.show(e is CdEntry.Box)
            when (e) {
                is CdEntry.One -> bind(e.cd.folder, e.cd, e.cd.title, if (e.cd.playable) e.cd.artist.orEmpty() else "Indisponible", { cb.openCd(e.cd) }) { cb.moveCd(e.cd) }
                is CdEntry.Box -> bind("coffret|${e.discs[0].cd.folder}", (e.discs.firstOrNull { it.cd.images[CdImage.FRONT] != null } ?: e.discs[0]).cd, e.title,
                    listOfNotNull(e.artist, e.countLabel).joinToString(" · "), { cb.openCdBox(e) }) { cb.editCdBox(e) }
            }
        }

        private fun bind(key: String, cd: CdDisc, title: String, who: String, open: () -> Unit, edit: () -> Unit) {
            name.text = title
            artist.text = who
            placeholder.text = title
            image.tag = cd.folder
            image.setImageBitmap(null)
            if (cd.images[CdImage.FRONT] != null) cb.cdCover(cd, small = false) { b -> if (b != null && image.tag == cd.folder) image.setImageBitmap(b) }
            itemView.contentDescription = listOf("CD audio", title, who).filter { it.isNotEmpty() }.joinToString(", ")
            Tv.mark(itemView, "cd|$key")
            itemView.setOnClickListener { open() }
            itemView.setOnLongClickListener { edit(); true }
        }
    }

    /** S3 — carte « Reprendre » : jaquette, disque et épisode, position ; un toucher relance la lecture. */
    private inner class ResumeHolder : RecyclerView.ViewHolder(FrameLayout(act)) {
        private val image = ImageView(act).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = LightStyle.coverPlaceholderBg(act)
            LightStyle.clipRounded(this, 8)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val pill = numberPill(18f)
        private val series = label("", 14f, secondary = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        private val name = label("", 16f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        private val time = label("", 14f, secondary = true)
        private val bar = ThinProgressBar(act)
        private val frame = FrameLayout(act).apply {
            addView(image, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(pill, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(4), 0, 0, dp(4)) })
        }
        private val card = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = LightStyle.ripple(act, LightPalette.SURFACE, 12, strokeColor = LightPalette.BORDER)
            setPadding(dp(10), dp(10), dp(14), dp(10))
            addView(frame, LayoutParams(dp(70), dp(105)))
            addView(LinearLayout(act).apply {
                orientation = VERTICAL
                addView(series)
                addView(name, LayoutParams(MATCH, WRAP).apply { topMargin = dp(2) })
                addView(time, LayoutParams(MATCH, WRAP).apply { topMargin = dp(4) })
                addView(bar, LayoutParams(MATCH, dp(6)).apply { topMargin = dp(8) })
            }, LayoutParams(0, WRAP, 1f).apply { marginStart = dp(14) })
        }

        init {
            (itemView as FrameLayout).apply {
                layoutParams = RecyclerView.LayoutParams(dp(304 + GAP), WRAP)
                setPadding(dp(GAP / 2), dp(4), dp(GAP / 2), dp(6))
                addView(card, FrameLayout.LayoutParams(MATCH, dp(126)))
            }
        }

        fun bind(last: LastPlayed) {
            val (s, disc) = data?.find(last.isoKey) ?: return
            showCover(image, s, disc) { fitCover(frame, image, 70, 105) }
            pill.visibility = if (disc.box != null) View.VISIBLE else View.GONE
            pill.text = disc.box?.number?.toString().orEmpty()
            series.text = s.name
            name.text = "${disc.label} · ${last.title}"
            val known = last.durationMs > 0L
            time.text = if (known) "${Jumps.clock(last.positionMs)} / ${Jumps.clock(last.durationMs)}" else "à ${Jumps.clock(last.positionMs)}"
            bar.visibility = if (known) View.VISIBLE else View.GONE
            bar.progress = last.progressFraction
            card.contentDescription = "Reprendre ${s.name}, ${name.text}, ${time.text}"
            Tv.mark(card, "reprise|${last.isoKey}")
            card.setOnClickListener { cb.resume(last, disc) }
        }
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val MARGIN = 32
        const val GAP = 20
        const val ROW = 1
        const val TITLE = 2
        const val DISC = 3
        const val MESSAGE = 4
        const val BOX = 5
        const val RESUME = 6
        const val CD = 7
        const val CASE = 8
        const val LINE = 9
        const val SECTION = 10
        const val EPISODE = 11
        /** FEAT-109 — grille serrée : jaquette d'au moins 106 dp, vignette de la liste, en-tête sur une ligne. */
        const val CASE_W = 106
        const val CASE_GAP = 12
        const val CASE_STEP = 4
        const val LINE_W = 48
        const val ONE_LINE_DP = 900
        /** Décalage des cartes d'une pile (dp). */
        const val STEP = 7
        const val RESUME_KEY = "|reprendre"
        const val CD_KEY = "|cd"
    }
}
