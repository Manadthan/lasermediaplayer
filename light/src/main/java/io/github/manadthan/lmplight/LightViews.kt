package io.github.manadthan.lmplight

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import io.github.manadthan.lmplight.core.SubtitleSize
import io.github.manadthan.lmplight.core.SubtitleTrack
import java.io.File

/**
 * FEAT-030d S3 — texte des sous-titres lisible sur l'image : blanc à contour noir (trait dessiné sous le texte), sans
 * fond, centré en bas de l'image 4:3.
 */
class OutlineTextView(context: Context) : TextView(context) {
    private var stroking = false

    init {
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
        typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(4f, 0f, 2f, Color.BLACK)
    }

    override fun onDraw(canvas: Canvas) {
        val p = paint
        val color = currentTextColor
        stroking = true
        p.style = Paint.Style.STROKE
        p.strokeJoin = Paint.Join.ROUND
        p.strokeWidth = textSize * 0.14f
        setTextColor(Color.BLACK)
        super.onDraw(canvas)
        p.style = Paint.Style.FILL
        setTextColor(color)
        stroking = false
        super.onDraw(canvas)
    }

    // setTextColor pendant onDraw ne doit pas redemander un dessin
    override fun invalidate() { if (!stroking) super.invalidate() }
}

/**
 * FEAT-030d S3 / A3 — affichage des sous-titres pendant la lecture. Position = `EpisodePlayer.positionMs` : l'horloge du
 * FLAC convertie sur l'axe de la vidéo (la conversion des images, FEAT-030b) ; la réplique de cette position est
 * affichée, et le prochain changement (début ou fin d'une réplique) est programmé à l'instant exact (≤ 250 ms entre
 * deux vérifications : saut, pause, mise en mémoire).
 */
class SubtitleOverlay(private val frame: FrameLayout, private val position: () -> Long, private val playing: () -> Boolean) {
    private val main = Handler(Looper.getMainLooper())
    val view = OutlineTextView(frame.context).apply { visibility = View.GONE }
    var track: SubtitleTrack? = null; private set
    private var size = SubtitleSize.MEDIUM
    private var stopped = false

    private val tick = object : Runnable {
        override fun run() {
            if (stopped) return
            val t = track ?: return
            val pos = position()
            val text = t.textAt(pos)
            if (text != shown) {
                shown = text
                view.text = text ?: ""
                view.visibility = if (text == null) View.GONE else View.VISIBLE
            }
            val next = t.nextChangeAfter(pos)
            val delay = if (next != null && playing()) (next - pos).coerceIn(5, MAX_WAIT_MS) else MAX_WAIT_MS
            main.postDelayed(this, delay)
        }
    }
    private var shown: String? = null

    init {
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        frame.addView(view, lp)
        frame.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom -> if (bottom - top != oldBottom - oldTop) applySize() }
    }

    fun setSize(s: SubtitleSize) { size = s; applySize() }

    private fun applySize() {
        val h = frame.height.takeIf { it > 0 } ?: return
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, h * size.ofFrameHeight)
        val side = (frame.width * 0.06f).toInt()
        view.setPadding(side, 0, side, (h * 0.06f).toInt())
    }

    /** Sous-titres [t] (null : Aucun) : affichés tout de suite à la position courante. */
    fun show(t: SubtitleTrack?) {
        track = t
        shown = null
        view.visibility = View.GONE
        refresh()
    }

    /** Après un saut, un changement de piste, une reprise : la réplique de la nouvelle position, sans attendre. */
    fun refresh() {
        main.removeCallbacks(tick)
        if (track != null && !stopped) tick.run()
    }

    fun stop() { stopped = true; main.removeCallbacks(tick) }

    companion object { const val MAX_WAIT_MS = 250L }
}

/**
 * FEAT-030d S1 — jaquettes réduites à la taille d'affichage (`inSampleSize`, RGB 565), en mémoire bornée (LRU de
 * [MAX_BYTES]) ; les fichiers sont dans le cache disque de `CloudMediaCache`.
 */
object CoverBitmaps {
    const val MAX_BYTES = 12 * 1024 * 1024
    private val cache = object : LruCache<String, Bitmap>(MAX_BYTES) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun get(key: String): Bitmap? = cache.get(key)

    /** Décode [file] à au moins [width] px de large (puissance de 2 la plus proche au-dessus). */
    fun load(key: String, file: File, width: Int): Bitmap? {
        cache.get(key)?.let { return it }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, o)
        if (o.outWidth <= 0) return null
        var sample = 1
        while (o.outWidth / (sample * 2) >= width) sample *= 2
        val b = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 })
            ?: return null
        cache.put(key, b)
        return b
    }
}

/** Jaquette au rapport 2:3 (largeur imposée par la grille). */
class CoverFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(w * 3 / 2, MeasureSpec.EXACTLY))
    }
}

/** FEAT-039 S3 — SeekBar avec repères discrets aux frontières des chapitres. */
class ChapterSeekBar(context: Context) : android.widget.SeekBar(context) {
    private var fractions: FloatArray = FloatArray(0)
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 238, 242, 247)
        strokeWidth = LightStyle.dp(context, 2).toFloat().coerceAtLeast(2f)
    }

    fun setChapterFractions(values: FloatArray) {
        fractions = values
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (fractions.isEmpty()) return
        val left = paddingLeft.toFloat()
        val trackW = (width - paddingLeft - paddingRight).toFloat()
        if (trackW <= 0f) return
        val cy = height / 2f
        val halfH = LightStyle.dp(context, 5).toFloat()
        for (f in fractions) {
            if (f <= 0.01f || f >= 0.99f) continue
            val x = left + trackW * f
            canvas.drawLine(x, cy - halfH, x, cy + halfH, tickPaint)
        }
    }
}

/** FEAT-039 S4 — fine barre de progression horizontale (carte Reprendre et liste d'épisodes). */
class ThinProgressBar(context: Context) : View(context) {
    var progress: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = io.github.manadthan.lmplight.core.LightPalette.BORDER }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = io.github.manadthan.lmplight.core.LightPalette.ACCENT }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h / 2f
        canvas.drawRoundRect(0f, 0f, w, h, r, r, trackPaint)
        if (progress > 0f) {
            canvas.drawRoundRect(0f, 0f, (w * progress).coerceAtLeast(h), h, r, r, fillPaint)
        }
    }
}

/**
 * FEAT-040 S3 — tampon réutilisable 720×480 (ou 720×576) pour les sous-titres bitmap VOBSUB : évite l'allocation de
 * deux `Bitmap` ARGB_8888 à chaque réplique.
 */
class ReusableVobSubCanvas {
    private var bitmap: Bitmap? = null
    private var canvas: Canvas? = null
    private var height: Int = 0

    fun render(pixels: IntArray, width: Int, subHeight: Int, x: Int, y: Int): Bitmap {
        val canvasH = if (y + subHeight > 480) 576 else 480
        var bmp = bitmap
        if (bmp == null || bmp.isRecycled || height != canvasH) {
            bmp?.recycle()
            bmp = Bitmap.createBitmap(720, canvasH, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            canvas = Canvas(bmp)
            height = canvasH
        }
        bmp.eraseColor(Color.TRANSPARENT)
        if (width > 0 && subHeight > 0 && pixels.size >= width * subHeight) {
            @Suppress("DEPRECATION")
            canvas?.drawBitmap(pixels, 0, width, x.toFloat(), y.toFloat(), width, subHeight, true, null)
        }
        return bmp
    }

    fun release() {
        bitmap?.recycle()
        bitmap = null
        canvas = null
        height = 0
    }
}
