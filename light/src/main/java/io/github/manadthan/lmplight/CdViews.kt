package io.github.manadthan.lmplight

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.media3.common.util.UnstableApi
import io.github.manadthan.lmplight.core.BackCover
import io.github.manadthan.lmplight.core.BoxCd
import io.github.manadthan.lmplight.core.CdDisc
import io.github.manadthan.lmplight.core.CdImage
import io.github.manadthan.lmplight.core.CdResume
import io.github.manadthan.lmplight.core.Jumps
import io.github.manadthan.lmplight.core.LightPalette

/**
 * FEAT-061 S2, S3, S5, S9 — page d'un CD : images (pochette, dos, disque) à gauche en paysage, au-dessus en portrait ; pistes ;
 * barre de lecture quand ce CD est écouté. Suit [CdMusic] tant qu'elle est affichée.
 */
@UnstableApi
@SuppressLint("ViewConstructor")
class CdAlbumView(
    context: Context,
    /** Un CD seul, ou les disques d'un coffret (FEAT-066 S3) : pistes à la suite, sous « Disque 1 », « Disque 2 »… */
    private val discs: List<BoxCd>,
    /** Page d'un coffret ; [openDisc] : page d'un de ses disques (images, reprise). */
    private val boxed: Boolean,
    private val resume: (CdDisc) -> CdResume?,
    private val play: (disc: CdDisc, track: Int, positionMs: Long) -> Unit,
    private val reload: () -> Unit,
    private val openDisc: (CdDisc) -> Unit = {},
) : LinearLayout(context), CdMusic.Listener {
    /** Ligne de la liste : une piste, ou l'en-tête d'un disque ([track] < 0). */
    private class Line(val disc: BoxCd, val track: Int)
    private val lines = discs.flatMap { d -> (if (boxed) listOf(Line(d, -1)) else emptyList()) + d.cd.tracks.indices.map { Line(d, it) } }

    /** FEAT-068 : page, pour le focus de la télécommande. */
    val id: String get() = (if (boxed) "coffret|" else "") + discs[0].cd.folder

    fun shows(d: CdDisc) = discs.any { it.cd == d }
    /** Le CD de cette page en cours d'écoute, ou null. */
    private fun current(): BoxCd? = discs.firstOrNull { CdMusic.isCurrent(it.cd) }

    private val bitmaps = HashMap<CdImage, Bitmap>()
    private val thumbs = CdImage.entries.associateWith { kind ->
        ImageView(context).apply {
            visibility = GONE
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = kind.title
            LightStyle.clipRounded(this, 8)
        }
    }
    private val images = LinearLayout(context).apply { thumbs.values.forEach { addView(it) } }
    private val side = FrameLayout(context).apply { visibility = GONE }
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val top = LinearLayout(context).apply { orientation = VERTICAL }
    private val list = ListView(context)
    private val bar = LinearLayout(context).apply { orientation = VERTICAL; visibility = GONE; setPadding(0, dp(8), 0, 0) }
    private val now = label("", 16f, bold = true)
    private val time = label("", 14f, secondary = true).apply { ellipsize = null }
    private val seek = SeekBar(context)
    private val toggle: ImageButton
    private var dragging = false
    private var topState: Any? = null

    private fun dp(v: Int) = LightStyle.dp(context, v)

    private fun label(s: String, size: Float, bold: Boolean = false, secondary: Boolean = false) = TextView(context).apply {
        text = s; textSize = size; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        setTextColor(if (secondary) LightPalette.TEXT_SECONDARY else LightPalette.TEXT_PRIMARY)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    init {
        toggle = LightStyle.hudIconButton(context, R.drawable.ic_hud_pause, "Pause", 56, accent = true) { CdMusic.toggle() }
        addView(side)
        addView(body)
        val first = (discs.firstOrNull { it.cd.readable } ?: discs[0]).cd
        val count = discs.sumOf { it.cd.tracks.size }
        val length = discs.sumOf { it.cd.durationMs }
        body.addView(label(listOfNotNull(first.artist, first.year, if (boxed) "${discs.size} disques" else null, if (first.readable) "$count pistes" else null,
            if (length > 0) Jumps.clock(length) else null).joinToString(" · "), 17f, secondary = true))
        body.addView(top, LayoutParams(MATCH, WRAP))
        list.divider = ColorDrawable(Color.TRANSPARENT)
        list.dividerHeight = dp(6)
        Tv.styleList(list)
        list.setPadding(0, dp(6), 0, dp(12))
        list.clipToPadding = false
        list.adapter = Tracks()
        list.setOnItemClickListener { _, _, i, _ ->
            val l = lines[i]
            if (l.track < 0) openDisc(l.disc.cd) else if (l.disc.cd.tracks[l.track].file != null) play(l.disc.cd, l.track, 0)
        }
        body.addView(list, LayoutParams(MATCH, 0, 1f))
        LightStyle.styleSeekBar(seek)
        seek.contentDescription = "Position dans la piste"
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, user: Boolean) { if (user) time.text = clock(p.toLong(), s.max.toLong()) }
            override fun onStartTrackingTouch(s: SeekBar) { dragging = true }
            override fun onStopTrackingTouch(s: SeekBar) { dragging = false; if (current() != null) CdMusic.seek(s.progress.toLong()) }
        })
        // FEAT-068 : flèches de la télécommande sur le curseur
        if (Tv.on) seek.setOnKeyListener { _, key, e ->
            val step = when (key) { KeyEvent.KEYCODE_DPAD_LEFT -> -10_000L; KeyEvent.KEYCODE_DPAD_RIGHT -> 10_000L; else -> 0L }
            if (step != 0L && e.action == KeyEvent.ACTION_DOWN && current() != null) {
                CdMusic.seek((CdMusic.positionMs + step).coerceIn(0L, CdMusic.durationMs.coerceAtLeast(0L)))
                progress()
            }
            step != 0L
        }
        bar.addView(now)
        bar.addView(seek, LayoutParams(MATCH, dp(40)))
        bar.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(time, LayoutParams(0, WRAP, 1f))
            addView(LightStyle.hudIconButton(context, R.drawable.ic_hud_skip_prev, "Piste précédente") { CdMusic.previous() })
            addView(toggle)
            addView(LightStyle.hudIconButton(context, R.drawable.ic_hud_skip_next, "Piste suivante") { CdMusic.next() })
        }, LayoutParams(MATCH, WRAP))
        body.addView(bar, LayoutParams(MATCH, WRAP))
        arrange()
    }

    private val tick = object : Runnable {
        override fun run() { progress(); postDelayed(this, 500) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        CdMusic.addListener(this)
        onCdChanged()
        post(tick)
    }

    override fun onDetachedFromWindow() {
        CdMusic.removeListener(this)
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private fun clock(pos: Long, length: Long) = "${Jumps.clock(pos)} / ${Jumps.clock(length)}"

    private fun progress() {
        if (dragging || current() == null) return
        val length = CdMusic.durationMs
        seek.max = length.toInt().coerceAtLeast(1)
        seek.progress = CdMusic.positionMs.toInt()
        time.text = if (CdMusic.buffering) "Mise en mémoire…" else clock(CdMusic.positionMs, length)
    }

    override fun onCdChanged() {
        val on = current()
        val mine = on != null
        bar.visibility = if (mine) VISIBLE else GONE
        if (on != null) {
            now.text = CdMusic.track?.let(on.cd.tracks::getOrNull)?.let { (if (boxed) "Disque ${on.number}, " else "") + "${it.number}. ${it.title}" }.orEmpty()
            toggle.setImageResource(if (CdMusic.playing) R.drawable.ic_hud_pause else R.drawable.ic_hud_play)
            toggle.contentDescription = if (CdMusic.playing) "Pause" else "Lecture"
        }
        val state = Triple(mine, CdMusic.error.takeIf { mine }, if (mine) emptyList() else discs.mapNotNull { d -> resume(d.cd)?.let { d to it } })
        if (state != topState) { topState = state; fillTop(mine, state.second, state.third) }
        progress()
        (list.adapter as BaseAdapter).notifyDataSetChanged()
    }

    /** Boutons « Écouter » / « Reprendre » (S5), ou ce qui ne va pas et « Réessayer » (S6, S7). */
    private fun fillTop(mine: Boolean, error: String?, from: List<Pair<BoxCd, CdResume>>) {
        top.removeAllViews()
        fun message(s: String) = top.addView(label(s, 16f).apply { maxLines = 4; setTextColor(LightPalette.WARNING); setPadding(0, dp(8), 0, 0) })
        fun buttons(vararg b: View) = top.addView(LightStyle.scrollRow(context, b.toList()), LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        when {
            discs.none { it.cd.readable } -> {
                message("CD indisponible : la liste de ses pistes est illisible ou n'a pas pu être lue sur Google Drive.")
                buttons(LightStyle.button(context, "Réessayer", accent = true) { reload() })
            }
            discs.none { it.cd.playable } -> message("CD indisponible : aucune de ses pistes n'est dans son dossier Google Drive.")
            error != null -> { message(error); buttons(LightStyle.button(context, "Réessayer", accent = true) { CdMusic.retry() }) }
            mine -> Unit
            else -> {
                val start = discs.first { it.cd.playable }.cd
                val resumes = from.map { (d, r) ->
                    val what = (if (boxed) "disque ${d.number}, " else "") + "piste ${d.cd.tracks[r.track].number} à ${Jumps.clock(r.positionMs)}"
                    LightStyle.button(context, "Reprendre $what", accent = true, iconRes = R.drawable.ic_hud_play) { play(d.cd, r.track, r.positionMs) }
                }
                buttons(*(resumes + if (resumes.isEmpty()) LightStyle.button(context, "Écouter", accent = true, iconRes = R.drawable.ic_hud_play) { play(start, 0, 0) }
                    else LightStyle.button(context, "Depuis le début") { play(start, 0, 0) }).toTypedArray())
            }
        }
    }

    private inner class Tracks : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int) = lines[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (lines[position].track < 0) 1 else 0
        override fun isEnabled(position: Int) = lines[position].let { it.track < 0 || it.disc.cd.tracks[it.track].file != null }
        override fun areAllItemsEnabled() = false
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val line = lines[position]
            if (line.track < 0) return head(line.disc, convertView as? LinearLayout)
            val disc = line.disc.cd
            val track = line.track
            val row = convertView as? LinearLayout ?: LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                addView(label("", 16f, secondary = true), LayoutParams(dp(40), WRAP))
                addView(label("", 17f).apply { maxLines = 2 }, LayoutParams(0, WRAP, 1f))
                addView(label("", 15f, secondary = true), LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
            }
            val t = disc.tracks[track]
            val current = CdMusic.isCurrent(disc) && CdMusic.track == track
            row.background = LightStyle.ripple(context, LightPalette.SURFACE, 12, strokeColor = if (current) LightPalette.ACCENT else LightPalette.BORDER)
            row.alpha = if (t.file == null) 0.5f else 1f
            (row.getChildAt(0) as TextView).text = if (current) "▶" else "${t.number}"
            (row.getChildAt(1) as TextView).apply {
                text = listOfNotNull(t.title, t.artist).joinToString(" — ")
                setTextColor(if (current) LightPalette.ACCENT else LightPalette.TEXT_PRIMARY)
            }
            (row.getChildAt(2) as TextView).text = if (t.file == null) "indisponible" else Jumps.clock(t.durationMs)
            row.contentDescription = "Piste ${t.number}, ${t.title}" + (if (current) ", en cours" else "") + (if (t.file == null) ", indisponible" else "")
            return row
        }
    }

    /** FEAT-066 S3 — en-tête d'un disque du coffret ; le toucher ouvre sa page. */
    private fun head(d: BoxCd, old: LinearLayout?): View {
        val row = old ?: LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(4), dp(14), dp(16), dp(4))
            addView(label("", 19f, bold = true), LayoutParams(0, WRAP, 1f))
            addView(label("", 15f, secondary = true), LayoutParams(WRAP, WRAP).apply { marginStart = dp(12) })
        }
        val length = if (!d.cd.playable) "indisponible" else Jumps.clock(d.cd.durationMs)
        (row.getChildAt(0) as TextView).text = d.label
        (row.getChildAt(1) as TextView).text = "$length  ›"
        row.contentDescription = "${d.label}, $length, ouvrir la page de ce disque"
        return row
    }

    /** S9 — une image arrivée ; les absentes ne laissent aucune place. */
    fun show(kind: CdImage, b: Bitmap, onClick: () -> Unit) {
        bitmaps[kind] = b
        thumbs.getValue(kind).apply {
            setImageBitmap(b)
            setOnClickListener { onClick() }
            visibility = VISIBLE
        }
        side.visibility = VISIBLE
        arrange()
    }

    /** Place les images selon l'orientation de l'écran ; la liste n'est pas refaite. */
    fun arrange() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        orientation = if (landscape) HORIZONTAL else VERTICAL
        body.layoutParams = if (landscape) LayoutParams(0, MATCH, 1f) else LayoutParams(MATCH, 0, 1f)
        side.layoutParams = LayoutParams(WRAP, WRAP).apply { if (landscape) marginEnd = dp(16) else bottomMargin = dp(10) }
        (images.parent as? ViewGroup)?.removeView(images)
        side.removeAllViews()
        images.orientation = if (landscape) VERTICAL else HORIZONTAL
        images.gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        side.addView((if (landscape) ScrollView(context) else HorizontalScrollView(context)).apply {
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            addView(images)
        })
        var first = true
        for (kind in CdImage.entries) {
            val b = bitmaps[kind] ?: continue
            val (w, h) = if (landscape) BackCover.fit(b.width, b.height, dp(280), dp(280)) else BackCover.fit(b.width, b.height, dp(300), dp(200))
            thumbs.getValue(kind).layoutParams = LayoutParams(w, h).apply { if (!first) { if (landscape) topMargin = dp(12) else marginStart = dp(12) } }
            first = false
        }
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
