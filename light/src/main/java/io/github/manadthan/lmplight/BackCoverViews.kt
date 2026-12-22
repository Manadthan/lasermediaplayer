package io.github.manadthan.lmplight

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import io.github.manadthan.lmplight.core.BackCover
import io.github.manadthan.lmplight.core.BoxImage
import io.github.manadthan.lmplight.core.ZoomGeometry
import java.io.File
import java.io.IOException

/** FEAT-051 — décodage du dos de la boîte ou du disque, redressé selon l'orientation EXIF (photo prise au téléphone). Hors du fil principal. */
object BackCoverImages {
    /** Vignette : plus grand côté affiché ≤ 420 dp. */
    const val THUMB_SIDE = 1400
    /** Disque : affiché à 200 dp au plus. */
    const val DISK_THUMB_SIDE = 900
    /** Plein écran : assez pour lire les petits textes agrandis. */
    const val FULL_SIDE = 4096

    fun decode(file: File, maxSide: Int, config: Bitmap.Config): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("image illisible")
        val o = BitmapFactory.Options().apply {
            inSampleSize = BackCover.sampleSize(bounds.outWidth, bounds.outHeight, maxSide)
            inPreferredConfig = config
        }
        val b = BitmapFactory.decodeFile(file.path, o) ?: throw IOException("image illisible")
        val degrees = when (runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return b
        }
        val turned = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(degrees) }, true)
        if (turned !== b) b.recycle()
        return turned
    }
}

/**
 * FEAT-051 S1 / FEAT-053 — page d'un DVD : [body] (actions, liste) et les vignettes du dos et du disque. Paysage : colonne à
 * gauche, disque sous le dos ; portrait : rangée au-dessus de la liste, qui garde sa hauteur. Sans image, [body] seul (S3).
 */
class BackCoverRow(context: Context) : LinearLayout(context) {
    val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val bitmaps = HashMap<BoxImage, Bitmap>()
    private val thumbs = BoxImage.entries.associateWith { kind ->
        ImageView(context).apply {
            visibility = View.GONE
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = kind.title
            LightStyle.clipRounded(this, 8)
        }
    }
    private val images = LinearLayout(context).apply { thumbs.values.forEach { addView(it) } }
    /** Défile si les deux images dépassent la hauteur de l'écran. */
    private val side = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        visibility = View.GONE
        addView(images)
    }

    init {
        addView(side)
        addView(body)
        arrange()
    }

    fun show(kind: BoxImage, b: Bitmap, onClick: () -> Unit) {
        bitmaps[kind] = b
        thumbs.getValue(kind).apply {
            setImageBitmap(b)
            setOnClickListener { onClick() }
            visibility = View.VISIBLE
        }
        side.visibility = View.VISIBLE
        arrange()
    }

    /** Place les vignettes selon l'orientation de l'écran ; la liste n'est pas refaite. */
    fun arrange() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        fun dp(v: Int) = LightStyle.dp(context, v)
        orientation = if (landscape) HORIZONTAL else VERTICAL
        body.layoutParams = if (landscape) LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            else LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        side.layoutParams = LayoutParams(wrap, wrap).apply { if (landscape) marginEnd = dp(16) else bottomMargin = dp(10) }
        images.orientation = if (landscape) VERTICAL else HORIZONTAL
        images.gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        for ((kind, b) in bitmaps) {
            val (w, h) = when {
                !landscape -> BackCover.fit(b.width, b.height, dp(340), dp(200))
                kind == BoxImage.DISK -> BackCover.fit(b.width, b.height, dp(260), dp(200))
                else -> BackCover.fit(b.width, b.height, dp(260), dp(420))
            }
            thumbs.getValue(kind).layoutParams = LayoutParams(w, h).apply {
                if (kind == BoxImage.DISK && BoxImage.BACK in bitmaps) { if (landscape) topMargin = dp(12) else marginStart = dp(12) }
            }
        }
    }
}

/** FEAT-051 S2 — le dos ou le disque en plein écran ; Retour ferme et rend la mémoire. La page du DVD reste en place dessous. */
class BackCoverDialog(context: Context, title: String) : Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
    private val view = ZoomImageView(context).apply { contentDescription = "$title, plein écran" }

    init {
        setContentView(view)
        setOnDismissListener { view.setBitmap(null) }
    }

    fun show(b: Bitmap) { view.setBitmap(b) }
}

/** Image agrandie au pincement, déplacée au doigt, double toucher pour agrandir ou revenir à l'image entière. */
class ZoomImageView(context: Context) : View(context) {
    private var bitmap: Bitmap? = null
    private var geometry: ZoomGeometry? = null
    private val matrix = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            geometry?.zoomBy(d.scaleFactor, d.focusX, d.focusY)
            invalidate()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            geometry?.pan(-distanceX, -distanceY)
            invalidate()
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            geometry?.toggle(e.x, e.y)
            invalidate()
            return true
        }
    })

    init { setBackgroundColor(Color.BLACK) }

    fun setBitmap(b: Bitmap?) { bitmap = b; measureImage(); invalidate() }

    private fun measureImage() {
        val b = bitmap
        geometry = if (b == null || width == 0 || height == 0) null
            else ZoomGeometry(width.toFloat(), height.toFloat(), b.width.toFloat(), b.height.toFloat())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = measureImage()

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaler.onTouchEvent(event)
        gestures.onTouchEvent(event)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        val g = geometry ?: return
        matrix.setScale(g.scale, g.scale)
        matrix.postTranslate(g.left, g.top)
        canvas.drawBitmap(b, matrix, paint)
    }
}
