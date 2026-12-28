package io.github.manadthan.lmplight

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import io.github.manadthan.lmplight.core.BadgeKind
import io.github.manadthan.lmplight.core.LightPalette
import io.github.manadthan.lmplight.core.UiBadge

/**
 * FEAT-038 — fabrique de vues du thème sombre cinéma (pur SDK Android API 28, zéro Compose / AppCompat).
 * Toutes les couleurs viennent de [LightPalette] dans `light-core` (contraste WCAG AA vérifié en JVM).
 */
object LightStyle {

    fun dp(ctx: Context, value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), ctx.resources.displayMetrics).toInt()

    fun roundedBg(ctx: Context, fill: Int, radiusDp: Int = 10, strokeColor: Int? = null, strokeDp: Int = 1): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(ctx, radiusDp).toFloat()
            setColor(fill)
            if (strokeColor != null) setStroke(dp(ctx, strokeDp).coerceAtLeast(1), strokeColor)
        }

    fun ripple(ctx: Context, fill: Int, radiusDp: Int = 10, strokeColor: Int? = null, darkRipple: Boolean = false): Drawable {
        val content = roundedBg(ctx, fill, radiusDp, strokeColor)
        val mask = roundedBg(ctx, Color.WHITE, radiusDp)
        val rippleColor = if (darkRipple) LightPalette.RIPPLE_DARK else LightPalette.RIPPLE_LIGHT
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun circleRipple(ctx: Context, fill: Int, strokeColor: Int? = null, darkRipple: Boolean = false): Drawable {
        val content = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(fill)
            if (strokeColor != null) setStroke(dp(ctx, 1).coerceAtLeast(1), strokeColor)
        }
        val mask = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        val rippleColor = if (darkRipple) LightPalette.RIPPLE_DARK else LightPalette.RIPPLE_LIGHT
        return RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask)
    }

    fun clipRounded(view: View, radiusDp: Int) {
        val r = dp(view.context, radiusDp).toFloat()
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, r)
            }
        }
        view.clipToOutline = true
    }

    fun coverPlaceholderBg(ctx: Context): Drawable = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(LightPalette.SURFACE_ELEVATED, LightPalette.BG),
    ).apply { cornerRadius = dp(ctx, 10).toFloat() }

    fun hudGradient(topToBottom: Boolean): Drawable = GradientDrawable(
        if (topToBottom) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.BOTTOM_TOP,
        intArrayOf(LightPalette.HUD_GRADIENT_EDGE, Color.TRANSPARENT),
    )

    fun button(
        ctx: Context,
        label: String,
        accent: Boolean = false,
        iconRes: Int? = null,
        onClick: () -> Unit,
    ): Button = Button(ctx).apply {
        text = label
        isAllCaps = false
        textSize = LightType.BUTTON
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (accent) LightPalette.ACCENT_ON else LightPalette.TEXT_PRIMARY)
        background = ripple(
            ctx,
            fill = if (accent) LightPalette.ACCENT else LightPalette.SURFACE_ELEVATED,
            radiusDp = 10,
            strokeColor = if (accent) null else LightPalette.BORDER,
            darkRipple = accent,
        )
        minHeight = dp(ctx, LightType.HUD_ICON_DP)
        minimumHeight = dp(ctx, LightType.HUD_ICON_DP)
        minWidth = dp(ctx, LightType.HUD_ICON_DP)
        setPadding(dp(ctx, 16), dp(ctx, 10), dp(ctx, 16), dp(ctx, 10))
        stateListAnimator = null
        if (iconRes != null) {
            val d = ctx.getDrawable(iconRes)?.mutate()
            d?.setColorFilter(if (accent) LightPalette.ACCENT_ON else LightPalette.TEXT_PRIMARY, PorterDuff.Mode.SRC_IN)
            val sz = dp(ctx, 18)
            d?.setBounds(0, 0, sz, sz)
            setCompoundDrawables(d, null, null, null)
            compoundDrawablePadding = dp(ctx, 8)
        }
        setOnClickListener { onClick() }
    }

    fun chip(ctx: Context, label: String, selected: Boolean, onClick: () -> Unit): Button = Button(ctx).apply {
        text = label
        isAllCaps = false
        textSize = LightType.CHIP
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (selected) LightPalette.ACCENT_ON else LightPalette.TEXT_PRIMARY)
        background = ripple(
            ctx,
            fill = if (selected) LightPalette.ACCENT else LightPalette.SURFACE_ELEVATED,
            radiusDp = 20,
            strokeColor = if (selected) LightPalette.ACCENT else LightPalette.BORDER,
            darkRipple = selected,
        )
        minHeight = dp(ctx, LightType.HUD_ICON_DP)
        minimumHeight = dp(ctx, LightType.HUD_ICON_DP)
        minWidth = dp(ctx, LightType.HUD_ICON_DP)
        setPadding(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 8))
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    fun hudIconButton(
        ctx: Context,
        iconRes: Int,
        description: String,
        sizeDp: Int = LightType.HUD_ICON_DP,
        accent: Boolean = false,
        onClick: () -> Unit,
    ): ImageButton = ImageButton(ctx).apply {
        setImageResource(iconRes)
        contentDescription = description
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setColorFilter(if (accent) LightPalette.ACCENT_ON else LightPalette.TEXT_PRIMARY, PorterDuff.Mode.SRC_IN)
        background = circleRipple(
            ctx,
            fill = if (accent) LightPalette.ACCENT else LightPalette.HUD_PILL_BG,
            strokeColor = if (accent) null else LightPalette.BORDER,
            darkRipple = accent,
        )
        val pad = dp(ctx, if (sizeDp >= LightType.HUD_PRIMARY_DP) 14 else 11)
        setPadding(pad, pad, pad, pad)
        val px = dp(ctx, sizeDp)
        layoutParams = LinearLayout.LayoutParams(px, px).apply {
            marginStart = dp(ctx, 4)
            marginEnd = dp(ctx, 4)
        }
        setOnClickListener { onClick() }
    }

    fun hudPillButton(
        ctx: Context,
        iconRes: Int?,
        label: String,
        onClick: () -> Unit,
    ): Button = Button(ctx).apply {
        text = label
        isAllCaps = false
        textSize = LightType.HUD_PILL
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(LightPalette.TEXT_PRIMARY)
        background = ripple(ctx, LightPalette.HUD_PILL_BG, radiusDp = 22, strokeColor = LightPalette.BORDER)
        minHeight = dp(ctx, LightType.HUD_ICON_DP)
        minimumHeight = dp(ctx, LightType.HUD_ICON_DP)
        setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8))
        stateListAnimator = null
        if (iconRes != null) {
            val d = ctx.getDrawable(iconRes)?.mutate()
            d?.setColorFilter(LightPalette.TEXT_PRIMARY, PorterDuff.Mode.SRC_IN)
            val sz = dp(ctx, 18)
            d?.setBounds(0, 0, sz, sz)
            setCompoundDrawables(d, null, null, null)
            compoundDrawablePadding = dp(ctx, 6)
        }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(ctx, 4)
            marginEnd = dp(ctx, 4)
        }
        setOnClickListener { onClick() }
    }

    fun badge(ctx: Context, b: UiBadge): TextView = TextView(ctx).apply {
        text = b.label
        textSize = LightType.CAPTION
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val (bg, fg) = when (b.kind) {
            BadgeKind.RESUME -> LightPalette.ACCENT_SOFT to LightPalette.ACCENT
            BadgeKind.WATCHED -> LightPalette.WATCHED_SOFT to LightPalette.WATCHED
            BadgeKind.AUDIO -> LightPalette.SURFACE_ELEVATED to LightPalette.TEXT_PRIMARY
            BadgeKind.SUBTITLE -> LightPalette.SUBTITLE_SOFT to LightPalette.SUBTITLE_BADGE
            BadgeKind.OFFLINE -> LightPalette.SUCCESS to LightPalette.ACCENT_ON
            BadgeKind.DOWNLOADING -> LightPalette.ACCENT to LightPalette.ACCENT_ON
            BadgeKind.PARTIAL -> LightPalette.HUD_PILL_BG to LightPalette.WARNING
        }
        setTextColor(fg)
        background = roundedBg(ctx, bg, radiusDp = 6)
        setPadding(dp(ctx, 8), dp(ctx, 3), dp(ctx, 8), dp(ctx, 3))
    }

    fun scrollRow(ctx: Context, views: List<View>, gapDp: Int = 8, centered: Boolean = false): HorizontalScrollView {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (centered) Gravity.CENTER else Gravity.CENTER_VERTICAL
            views.forEachIndexed { i, v ->
                val lp = (v.layoutParams as? LinearLayout.LayoutParams)
                    ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (i > 0) lp.marginStart = dp(ctx, gapDp)
                addView(v, lp)
            }
        }
        return HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = centered
            addView(row, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    fun styleSeekBar(seek: SeekBar) {
        seek.progressTintList = ColorStateList.valueOf(LightPalette.ACCENT)
        seek.thumbTintList = ColorStateList.valueOf(LightPalette.ACCENT)
        seek.progressBackgroundTintList = ColorStateList.valueOf(LightPalette.BORDER)
    }

    fun styleEditText(ctx: Context, edit: EditText): EditText = edit.apply {
        setTextColor(LightPalette.TEXT_PRIMARY)
        setHintTextColor(LightPalette.TEXT_SECONDARY)
        textSize = LightType.BODY
        background = roundedBg(ctx, LightPalette.SURFACE_ELEVATED, radiusDp = 10, strokeColor = LightPalette.BORDER)
        setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12))
    }

    fun card(ctx: Context, clickable: Boolean = false): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = if (clickable) ripple(ctx, LightPalette.SURFACE, radiusDp = 12, strokeColor = LightPalette.BORDER)
        else roundedBg(ctx, LightPalette.SURFACE, radiusDp = 12, strokeColor = LightPalette.BORDER)
        setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12))
    }
}

/** FEAT-097 S1 — échelle typographique et dimensions partagées de LMP Light. */
object LightType {
    const val TITLE = 20f
    const val SUBTITLE = 18f
    const val BODY = 16f
    const val BUTTON = 15.5f
    const val CHIP = 14.5f
    const val HUD_PILL = 14f
    const val CAPTION = 12.5f

    const val HUD_ICON_DP = 48
    const val HUD_PRIMARY_DP = 56
    const val PROGRESS_HEIGHT_DP = 6
}
