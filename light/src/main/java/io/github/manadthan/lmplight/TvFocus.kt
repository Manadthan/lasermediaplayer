package io.github.manadthan.lmplight

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.Button
import android.widget.ListView
import android.widget.ScrollView
import io.github.manadthan.lmplight.core.TvFocusAnchor
import io.github.manadthan.lmplight.core.TvFocusItem
import io.github.manadthan.lmplight.core.TvFocusRule
import io.github.manadthan.lmplight.core.TvPlayerKeys

/** FEAT-068 — l'appareil est une TV (télécommande, pas d'écran tactile) ; fixé au démarrage, faux sur tablette. */
object Tv {
    var on = false
        private set

    fun init(context: Context) {
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        val pm = context.packageManager
        on = isTv(ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION, pm::hasSystemFeature)
    }

    /** Un seul indice suffit : sans le mode TV, rien ne montre à la télécommande où elle est. */
    fun isTv(uiModeTv: Boolean, has: (String) -> Boolean): Boolean =
        uiModeTv || has("android.software.leanback") || has("android.hardware.type.television") || !has("android.hardware.touchscreen")

    /** Marges de sécurité : 5 % des bords d'un écran de 960 × 540 dp. */
    const val EDGE_H = 48
    const val EDGE_V = 27

    /** Contour du focus : trait clair doublé d'un trait sombre, visible sur tous les fonds. */
    fun ring(context: Context, radiusPx: Float): Drawable {
        fun stroke(color: Int, widthDp: Int) = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(Color.TRANSPARENT)
            setStroke(LightStyle.dp(context, widthDp), color)
        }
        return LayerDrawable(arrayOf(stroke(Color.BLACK, 5), stroke(Color.WHITE, 3)))
    }

    /** Ligne choisie d'une liste : contour sur TV, rien au toucher (comme avant). */
    fun styleList(list: ListView) {
        if (on) {
            list.selector = ring(list.context, LightStyle.dp(list.context, 12).toFloat())
            list.setDrawSelectorOnTop(true)
            mark(list, "liste", LIST)
        } else list.selector = ColorDrawable(Color.TRANSPARENT)
    }

    const val ACTION = 1
    const val LIST = 2
    const val FIELD = 3

    /** Contenu d'un écran : reçoit le focus à l'arrivée ; [key] : le retrouver au retour. Sans effet hors TV. */
    fun mark(v: View, key: String, priority: Int = LIST) { if (on) v.setTag(R.id.tv_focus, TvFocusItem(key, priority)) }
}

/**
 * FEAT-068 S2 / S9 — focus de la télécommande hors du lecteur : contour visible, élément d'arrivée, retour à l'élément
 * d'où l'on vient. [screenId] : écran affiché, null quand le focus est géré ailleurs (lecteur).
 */
class TvFocus(private val act: Activity, private val screenId: () -> String?) {
    private val decor: View = act.window.decorView
    private val anchors = HashMap<String, TvFocusAnchor>()
    private var current: String? = null
    /** Vues refaites ou écran nouveau : focus à placer, jusqu'à ce que le contenu soit là ou qu'une touche soit pressée. */
    private var pending = true
    private var ringed: View? = null
    /** Écrans partagés par des contenus différents (ranger un disque, séparer un coffret) : toujours pris au début. */
    private val forgetful = setOf("SERIES_EDIT")

    init {
        decor.viewTreeObserver.addOnGlobalFocusChangeListener { _, now -> outline(now) }
        decor.viewTreeObserver.addOnGlobalLayoutListener { place() }
    }

    /** À appeler quand les vues de l'écran sont refaites. */
    fun rebuilt() { pending = true }

    /** Avant chaque touche : l'élément où est l'utilisateur ; après une flèche, celui où il arrive. */
    fun onKey(e: KeyEvent) {
        if (e.action == KeyEvent.ACTION_DOWN && decor.isInTouchMode) { pending = true; place() }
        (decor.findFocus() as? ListView)?.let(::chooseRow)
        remember()
        if (e.action != KeyEvent.ACTION_DOWN) return
        pending = false
        if (e.keyCode in TvPlayerKeys.UP..TvPlayerKeys.RIGHT) decor.post { if (!pending) remember() }
    }

    private fun content(): ViewGroup? = act.findViewById(android.R.id.content)

    private fun focusables(root: View): List<View> = root.getFocusables(View.FOCUS_DOWN).filter { it.isShown }

    private fun item(v: View) = v.getTag(R.id.tv_focus) as? TvFocusItem
        ?: TvFocusItem((v.contentDescription ?: (v as? Button)?.text)?.toString()?.takeIf { it.isNotEmpty() })

    private fun remember() {
        val id = current ?: return
        if (id != screenId()) return
        val v = decor.findFocus() ?: return
        val all = focusables(content() ?: return)
        val i = all.indexOf(v)
        if (i >= 0) anchors[id] = TvFocusAnchor(item(v).key, i, all.size, (v as? AbsListView)?.selectedItemPosition ?: -1)
    }

    private fun place() {
        val id = screenId() ?: return
        if (id != current) {
            current = id; pending = true
            if (id in forgetful) anchors.remove(id)
        }
        val root = content() ?: return
        val now = decor.findFocus()?.takeIf { it.isShown }
        if (!pending && now != null) return
        val all = focusables(root)
        val anchor = anchors[id]
        val pick = TvFocusRule.pick(all.map(::item), anchor) ?: return
        val v = all[pick.index]
        if (pick.settled) pending = false
        if (pick.fromAnchor && v is ListView && anchor != null && anchor.row in 0 until v.count) v.setSelection(anchor.row)
        if (v !== now || v.isInTouchMode) focus(v)
    }

    /**
     * Après un curseur de souris (celui du navigateur, au retour de la connexion Google), Android reste en mode tactile :
     * un bouton y refuse le focus et une liste n'a pas de ligne choisie. Une TV en sort toujours.
     */
    private fun focus(v: View) {
        if (v.isInTouchMode) v.requestFocusFromTouch() else v.requestFocus()
        (v as? ListView)?.let(::chooseRow)
    }

    private fun chooseRow(list: ListView) {
        if (list.count > 0 && list.selectedItemPosition < 0) list.setSelection(list.firstVisiblePosition.coerceAtLeast(0))
    }

    /** Focus dans une carte posée sur l'image (S6) : son action principale. */
    fun enter(card: ViewGroup) {
        card.post {
            val all = focusables(card)
            TvFocusRule.pick(all.map(::item), null)?.let { focus(all[it.index]) }
        }
    }

    private fun outline(now: View?) {
        ringed?.foreground = null
        ringed = null
        // une liste montre sa ligne choisie ; un texte qui défile n'a pas besoin de contour
        if (now == null || now is AbsListView || now is ScrollView) return
        val o = Outline()
        now.background?.getOutline(o)
        val r = if (o.radius > 0f) o.radius else LightStyle.dp(act, 10).toFloat()
        now.foreground = Tv.ring(act, r)
        ringed = now
    }
}
