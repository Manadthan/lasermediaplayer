package io.github.manadthan.lmplight

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.video.VideoDecoderOutputBufferRenderer
import io.github.manadthan.lmplight.core.Anime90sFilterParams
import io.github.manadthan.lmplight.core.AspectMode
import io.github.manadthan.lmplight.core.DeinterlaceAction
import io.github.manadthan.lmplight.core.DeinterlaceRule
import io.github.manadthan.lmplight.core.FrameFlagMap
import io.github.manadthan.lmplight.core.ImageProfile
import io.github.manadthan.lmplight.core.LightFilterParams
import io.github.manadthan.lmplight.core.LightSmpteCrop
import io.github.manadthan.lmplight.core.RenderGovernor
import io.github.manadthan.lmplight.core.RenderPipelineChoice
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * FEAT-030e — vue GLES 3.0 du décodeur MPEG-2 intégré de LMP Light : remplace `VideoDecoderGLSurfaceView` de Media3
 * pour appliquer en GPU (sans copie CPU) :
 * - proportions SMPTE (S1, Q1 : 708 colonnes en 4:3 = `SmpteCrop` de Plus) ou brutes ;
 * - désentrelacement adaptatif au mouvement sur les seules images entrelacées (S2 / S3 / S5, drapeaux MPEG-2 via
 *   [flags]) ;
 * - profil Puriste (1 passe directe) ou Léger (S4 : FBO à la définition du DVD + `light.frag` + `light_screen.frag`,
 *   identiques à FEAT-029b de Plus), avec retour automatique à Puriste si > 2 % de retard sur 25 s (Q4) ;
 * - journal `Rendu bilan` toutes les ~25 s (S6, lu par `./lab.sh rp6-report`).
 */
@UnstableApi
class LightVideoView(
    context: Context,
    initialProfile: ImageProfile,
    aspectMode: AspectMode,
    @Volatile var flags: FrameFlagMap = FrameFlagMap(),
    diagLowBudget: Boolean = false,
    private val displayAspect: Float = 4f / 3f,
    private val onFallback: (String) -> Unit = {},
) : GLSurfaceView(context), VideoDecoderOutputBufferRenderer {

    @Volatile private var aspectMode: AspectMode = aspectMode
    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicReference<VideoDecoderOutputBuffer?>()
    private val governor = RenderGovernor(
        initialProfile = initialProfile,
        aspectMode = aspectMode,
        budgetMs = if (diagLowBudget) RenderGovernor.DIAGNOSTIC_LOW_BUDGET_MS else RenderGovernor.DEFAULT_BUDGET_MS,
    )
    private val renderer = Renderer()

    /** Décalage de période Media3 (µs) pour retrouver les drapeaux dans [flags]. */
    @Volatile var streamOffsetUs: Long = 0L

    val activeProfile: ImageProfile get() = governor.profile
    val activeAspectMode: AspectMode get() = aspectMode

    @Volatile private var splitActive: Boolean = false
    @Volatile private var splitFraction: Float = 0.5f
    @Volatile private var holdOriginal: Boolean = false
    @Volatile var onSplitStateChanged: ((Boolean) -> Unit)? = null

    val isSplitActive: Boolean get() = splitActive && io.github.manadthan.lmplight.core.SplitCompare.isAllowed(governor.profile)
    val currentSplitFraction: Float get() = splitFraction

    /** FEAT-041 S1 / S4 — active ou déplace l'écran partagé avant/après (Puriste à gauche, profil actif à droite). */
    fun setSplitCompare(active: Boolean, fraction: Float = splitFraction) {
        val allowed = active && io.github.manadthan.lmplight.core.SplitCompare.isAllowed(governor.profile)
        splitActive = allowed
        splitFraction = io.github.manadthan.lmplight.core.SplitCompare.clamp(fraction)
        main.post { onSplitStateChanged?.invoke(allowed) }
        requestRender()
    }

    /** FEAT-041 S1 — aperçu temporaire « Original » (Puriste) tant que le bouton est maintenu. */
    fun setHoldOriginal(hold: Boolean) {
        if (holdOriginal == hold) return
        holdOriginal = hold
        requestRender()
    }

    /** FEAT-039 S3 — bascule de profil Image à chaud sur le fil GL sans interrompre le flux. */
    fun setImageProfile(profile: ImageProfile) {
        governor.setProfile(profile)
        if (!io.github.manadthan.lmplight.core.SplitCompare.isAllowed(profile) && splitActive) {
            splitActive = false
            main.post { onSplitStateChanged?.invoke(false) }
        }
        queueEvent { renderer.markConfigChanged() }
        requestRender()
    }

    /** FEAT-039 S3 — bascule de proportions (SMPTE / Brutes) à chaud sur le fil GL. */
    fun setAspectMode(mode: AspectMode) {
        aspectMode = mode
        governor.setAspectMode(mode)
        queueEvent { renderer.markConfigChanged() }
        requestRender()
    }

    init {
        setEGLContextClientVersion(3)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    /** Appelé sur le thread GL dès qu'une image décodée vient d'être rendue (1re image / fin de saut). */
    @Volatile var onFrameRendered: (() -> Unit)? = null

    override fun setOutputBuffer(outputBuffer: VideoDecoderOutputBuffer) {
        pending.getAndSet(outputBuffer)?.release()
        requestRender()
    }

    /** Écrit le dernier `Rendu bilan` partiel en fin de lecture. */
    fun flushReport() {
        governor.take(minFramesForFallback = Int.MAX_VALUE)?.let { LightLog.i(it.line) }
        pending.getAndSet(null)?.release()
    }

    private inner class Renderer : GLSurfaceView.Renderer {
        private var viewW = 0
        private var viewH = 0
        private var current: VideoDecoderOutputBuffer? = null

        private val yuvTex = IntArray(3)
        private val texW = IntArray(3)
        private val texH = IntArray(3)

        private var yuvProg = 0
        private var lightProg = 0
        private var screenProg = 0
        private var animeSrcProg = 0
        private var animeUpProg = 0
        private var lightOk = false
        private var animeOk = false

        // FBO 1× à la définition du DVD (alloués si Léger ou Anime 90s est actif)
        private var fboW = 0
        private var fboH = 0
        private val fbos = IntArray(2)
        private val fboTex = IntArray(2)

        // FEAT-036 — FBO 2× (ex. 1440×960) alloué uniquement en mode Anime 90s, libéré lors d'un repli
        private var fbo2xW = 0
        private var fbo2xH = 0
        private var fbo2x = 0
        private var fbo2xTex = 0

        // Uniforms yuv_render.frag
        private var uYuvMat = -1; private var uYuvY = -1; private var uYuvU = -1; private var uYuvV = -1
        private var uYuvColor = -1; private var uYuvSize = -1; private var uYuvDei = -1

        // Uniforms light.frag
        private var uLightMat = -1; private var uLightTex = -1; private var uLightStep = -1
        private var uLightSharpen = -1; private var uLightUseColor = -1; private var uLightGain = -1
        private var uLightBlack = -1; private var uLightGamma = -1; private var uLightSat = -1
        private var uLightUseGamut = -1; private var uLightGamut = -1; private var uLightDither = -1

        // Uniforms anime90s_source.frag
        private var uASrcMat = -1; private var uASrcTex = -1; private var uASrcSize = -1; private var uASrcStep = -1
        private var uASrcDeblock = -1; private var uASrcDeband = -1; private var uASrcChroma = -1
        private var uASrcUseColor = -1; private var uASrcGain = -1; private var uASrcBlack = -1
        private var uASrcGamma = -1; private var uASrcSat = -1; private var uASrcUseGamut = -1; private var uASrcGamut = -1

        // Uniforms anime90s_upscale2x.frag
        private var uAUpMat = -1; private var uAUpTex = -1; private var uAUpSize = -1

        // Uniforms light_screen.frag
        private var uScreenMat = -1; private var uScreenTex = -1

        private var lastReportAt = 0L
        private var geometryLogged = false

        // Quad YUV (ligne 0 en haut de l'écran : texCoord.y = 0 en haut, 1 en bas)
        private val quadYuv: FloatBuffer = floatBuf(floatArrayOf(
            -1f, -1f, 0f, 1f,
             1f, -1f, 1f, 1f,
            -1f,  1f, 0f, 0f,
             1f,  1f, 1f, 0f,
        ))

        // Quad FBO (coordonnées GL standard : texCoord.y = 0 en bas, 1 en haut)
        private val quadFbo: FloatBuffer = floatBuf(floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f,
        ))

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            val vert = loadAsset("shaders/light_vertex.vert")
            yuvProg = linkProgram(vert, loadAsset("shaders/yuv_render.frag"))
            if (yuvProg != 0) {
                uYuvMat = GLES30.glGetUniformLocation(yuvProg, "uTexMatrix")
                uYuvY = GLES30.glGetUniformLocation(yuvProg, "uTexY")
                uYuvU = GLES30.glGetUniformLocation(yuvProg, "uTexU")
                uYuvV = GLES30.glGetUniformLocation(yuvProg, "uTexV")
                uYuvColor = GLES30.glGetUniformLocation(yuvProg, "uColorMatrix")
                uYuvSize = GLES30.glGetUniformLocation(yuvProg, "uSourceSize")
                uYuvDei = GLES30.glGetUniformLocation(yuvProg, "uDeinterlace")
            }
            lightProg = linkProgram(vert, loadAsset("shaders/light.frag"))
            screenProg = linkProgram(vert, loadAsset("shaders/light_screen.frag"))
            lightOk = lightProg != 0 && screenProg != 0
            if (lightOk) {
                uLightMat = GLES30.glGetUniformLocation(lightProg, "uTexMatrix")
                uLightTex = GLES30.glGetUniformLocation(lightProg, "uTexture")
                uLightStep = GLES30.glGetUniformLocation(lightProg, "uTexelStep")
                uLightSharpen = GLES30.glGetUniformLocation(lightProg, "uSharpen")
                uLightUseColor = GLES30.glGetUniformLocation(lightProg, "uUseColor")
                uLightGain = GLES30.glGetUniformLocation(lightProg, "uColorGain")
                uLightBlack = GLES30.glGetUniformLocation(lightProg, "uBlackLift")
                uLightGamma = GLES30.glGetUniformLocation(lightProg, "uGamma")
                uLightSat = GLES30.glGetUniformLocation(lightProg, "uSaturation")
                uLightUseGamut = GLES30.glGetUniformLocation(lightProg, "uUseGamut")
                uLightGamut = GLES30.glGetUniformLocation(lightProg, "uGamutMatrix")
                uLightDither = GLES30.glGetUniformLocation(lightProg, "uDitherStrength")
                uScreenMat = GLES30.glGetUniformLocation(screenProg, "uTexMatrix")
                uScreenTex = GLES30.glGetUniformLocation(screenProg, "uTexture")
            }
            animeSrcProg = linkProgram(vert, loadAsset("shaders/anime90s_source.frag"))
            animeUpProg = linkProgram(vert, loadAsset("shaders/anime90s_upscale2x.frag"))
            animeOk = animeSrcProg != 0 && animeUpProg != 0 && screenProg != 0
            if (animeOk) {
                uASrcMat = GLES30.glGetUniformLocation(animeSrcProg, "uTexMatrix")
                uASrcTex = GLES30.glGetUniformLocation(animeSrcProg, "uTexture")
                uASrcSize = GLES30.glGetUniformLocation(animeSrcProg, "uSourceSize")
                uASrcStep = GLES30.glGetUniformLocation(animeSrcProg, "uTexelStep")
                uASrcDeblock = GLES30.glGetUniformLocation(animeSrcProg, "uDeblockStrength")
                uASrcDeband = GLES30.glGetUniformLocation(animeSrcProg, "uDebandStrength")
                uASrcChroma = GLES30.glGetUniformLocation(animeSrcProg, "uChromaSharpen")
                uASrcUseColor = GLES30.glGetUniformLocation(animeSrcProg, "uUseColor")
                uASrcGain = GLES30.glGetUniformLocation(animeSrcProg, "uColorGain")
                uASrcBlack = GLES30.glGetUniformLocation(animeSrcProg, "uBlackLift")
                uASrcGamma = GLES30.glGetUniformLocation(animeSrcProg, "uGamma")
                uASrcSat = GLES30.glGetUniformLocation(animeSrcProg, "uSaturation")
                uASrcUseGamut = GLES30.glGetUniformLocation(animeSrcProg, "uUseGamut")
                uASrcGamut = GLES30.glGetUniformLocation(animeSrcProg, "uGamutMatrix")
                uAUpMat = GLES30.glGetUniformLocation(animeUpProg, "uTexMatrix")
                uAUpTex = GLES30.glGetUniformLocation(animeUpProg, "uTexture")
                uAUpSize = GLES30.glGetUniformLocation(animeUpProg, "uSourceSize")
                if (uScreenMat < 0) {
                    uScreenMat = GLES30.glGetUniformLocation(screenProg, "uTexMatrix")
                    uScreenTex = GLES30.glGetUniformLocation(screenProg, "uTexture")
                }
            }
            GLES30.glGenTextures(3, yuvTex, 0)
            for (i in 0..2) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, yuvTex[i])
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            }
            texW.fill(0); texH.fill(0)
            fboW = 0; fboH = 0; fbos.fill(0); fboTex.fill(0)
            fbo2xW = 0; fbo2xH = 0; fbo2x = 0; fbo2xTex = 0
            lastReportAt = SystemClock.elapsedRealtime()
            geometryLogged = false
        }

        fun markConfigChanged() {
            geometryLogged = false
            lastReportAt = SystemClock.elapsedRealtime()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewW = width; viewH = height
            geometryLogged = false
        }

        override fun onDrawFrame(gl: GL10?) {
            val next = pending.getAndSet(null)
            if (next != null) {
                current?.release()
                current = next
            }
            val buf = current ?: return
            val planes = buf.yuvPlanes ?: return
            val strides = buf.yuvStrides ?: return
            if (yuvProg == 0 || viewW <= 0 || viewH <= 0) return

            val t0 = System.nanoTime()
            val sw = buf.width
            val sh = buf.height
            uploadYuv(sw, sh, planes, strides)

            val action = DeinterlaceRule.decide(flags.get(buf.timeUs - streamOffsetUs))
            val colorMat = if (buf.colorspace == VideoDecoderOutputBuffer.COLORSPACE_BT709) BT709 else BT601
            val crop = LightSmpteCrop.sideFraction(aspectMode == AspectMode.SMPTE, sw, sh, displayAspect)
            val cropMat = LightSmpteCrop.cropMatrix(crop)
            val rect = LightSmpteCrop.viewportRect(viewW, viewH, displayAspect)

            if (!geometryLogged) {
                geometryLogged = true
                val ratio = LightSmpteCrop.smpteCircleRatio(sw, sh, rect, crop)
                LightLog.i(String.format(java.util.Locale.ROOT,
                    "Rendu géométrie source=%dx%d vue=%dx%d image=%dx%d+%d+%d proportions=%s rognage=%.0f col. rond_smpte=%.3f profil=%s",
                    sw, sh, viewW, viewH, rect.width, rect.height, rect.left, rect.top,
                    aspectMode.label, sw * (1f - 2f * crop), ratio, governor.profile.label))
            }

            val requested = governor.profile
            val needFbo1x = requested != ImageProfile.PURIST || action != DeinterlaceAction.NONE
            val fbo1xOk = if (needFbo1x) ensureFbos(sw, sh) else false
            val fbo2xOk = if (requested == ImageProfile.ANIME_90S && animeOk && fbo1xOk) ensureFbo2x(sw * 2, sh * 2) else false
            if (requested != ImageProfile.ANIME_90S && fbo2x != 0) releaseFbo2x()
            val active = RenderPipelineChoice.resolve(requested, lightOk, animeOk, fbo1xOk, fbo2xOk)
            if (active != requested) {
                val reason = when {
                    requested == ImageProfile.ANIME_90S && !animeOk -> "shader Anime 90s"
                    requested == ImageProfile.ANIME_90S && !fbo2xOk -> "FBO 2×"
                    !lightOk -> "shader Léger"
                    else -> "FBO 1×"
                }
                governor.forceFallback(reason, active)?.let { msg ->
                    LightLog.w(msg)
                    main.post { onFallback(msg) }
                }
            }

            val effectiveActive = if (holdOriginal) ImageProfile.PURIST else active
            val useSplit = splitActive && !holdOriginal && io.github.manadthan.lmplight.core.SplitCompare.isAllowed(effectiveActive)

            fun drawScreenOrSplit(outTex: Int) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, viewW, viewH)
                GLES30.glClearColor(0f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                GLES30.glViewport(rect.left, rect.top, rect.width, rect.height)
                if (useSplit) {
                    val splitPx = io.github.manadthan.lmplight.core.SplitCompare.splitPixelX(rect.left, rect.width, splitFraction)
                    val leftW = (splitPx - rect.left).coerceIn(0, rect.width)
                    val rightW = (rect.width - leftW).coerceAtLeast(0)
                    GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                    if (leftW > 0) {
                        GLES30.glScissor(rect.left, rect.top, leftW, rect.height)
                        drawYuv(cropMat, colorMat, sw, sh, action)
                    }
                    if (rightW > 0) {
                        GLES30.glScissor(splitPx, rect.top, rightW, rect.height)
                        drawScreen(outTex, I4)
                    }
                    GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
                } else {
                    drawScreen(outTex, I4)
                }
            }

            when (effectiveActive) {
                ImageProfile.ANIME_90S -> {
                    // Passe 1 (DVD 720×480 -> FBO 0) : YUV -> RVB + désentrelacement auto ELA
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[0])
                    GLES30.glViewport(0, 0, sw, sh)
                    drawYuv(I4, colorMat, sw, sh, action)

                    // Passe 2 (DVD 720×480 -> FBO 1) : anime90s_source.frag (deblock, flat denoise, deband, chroma, couleur, gamut, SMPTE + overscan)
                    val animeMat = LightSmpteCrop.multiply(
                        LightSmpteCrop.overscanMatrix(Anime90sFilterParams.OVERSCAN_X, Anime90sFilterParams.OVERSCAN_Y),
                        cropMat,
                    )
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[1])
                    GLES30.glViewport(0, 0, sw, sh)
                    drawAnime90sSource(fboTex[0], animeMat, sw, sh)

                    // Passe 3 (2× 1440×960 -> FBO 2×) : anime90s_upscale2x.frag (reconstruction traits & diagonales)
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo2x)
                    GLES30.glViewport(0, 0, sw * 2, sh * 2)
                    drawAnime90sUpscale(fboTex[1], sw, sh)

                    // Passe 4 (écran) : light_screen.frag (1 seule lecture bilinéaire pure, ou glScissor avant/après)
                    drawScreenOrSplit(fbo2xTex)
                }
                ImageProfile.LIGHT -> {
                    // Passe 1 (DVD 720×480 -> FBO 0) : YUV -> RVB + désentrelacement auto
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[0])
                    GLES30.glViewport(0, 0, sw, sh)
                    drawYuv(I4, colorMat, sw, sh, action)

                    // Passe 2 (DVD 720×480 -> FBO 1) : light.frag (netteté, couleur, gamut SMPTE-C, rognage SMPTE + overscan)
                    val lightMat = LightSmpteCrop.multiply(
                        LightSmpteCrop.overscanMatrix(LightFilterParams.OVERSCAN_X, LightFilterParams.OVERSCAN_Y),
                        cropMat,
                    )
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[1])
                    GLES30.glViewport(0, 0, sw, sh)
                    drawLight(fboTex[0], lightMat, sw, sh)

                    // Passe 3 (écran) : light_screen.frag (1 lecture bilinéaire, ou glScissor avant/après)
                    drawScreenOrSplit(fboTex[1])
                }
                ImageProfile.PURIST -> {
                    if (action != DeinterlaceAction.NONE && fbo1xOk && screenProg != 0) {
                        // Puriste entrelacé : désentrelacement ELA à 1:1 dans FBO 0 puis mise à l'échelle bilinéaire propre
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[0])
                        GLES30.glViewport(0, 0, sw, sh)
                        drawYuv(I4, colorMat, sw, sh, action)
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                        GLES30.glViewport(0, 0, viewW, viewH)
                        GLES30.glClearColor(0f, 0f, 0f, 1f)
                        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                        GLES30.glViewport(rect.left, rect.top, rect.width, rect.height)
                        drawScreen(fboTex[0], cropMat)
                    } else {
                        // Puriste progressif (1 passe directe -> écran : YUV -> RVB + SMPTE, 0 FBO)
                        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                        GLES30.glViewport(0, 0, viewW, viewH)
                        GLES30.glClearColor(0f, 0f, 0f, 1f)
                        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                        GLES30.glViewport(rect.left, rect.top, rect.width, rect.height)
                        drawYuv(cropMat, colorMat, sw, sh, action)
                    }
                }
            }

            val renderMs = (System.nanoTime() - t0) / 1_000_000.0
            governor.record(renderMs, null, action != DeinterlaceAction.NONE)

            onFrameRendered?.invoke()
            val now = SystemClock.elapsedRealtime()
            if (now - lastReportAt >= RenderGovernor.WINDOW_S * 1000L) {
                lastReportAt = now
                governor.take()?.let { report ->
                    LightLog.i(report.line)
                    report.fallbackMessage?.let { msg ->
                        LightLog.w(msg)
                        if (!io.github.manadthan.lmplight.core.SplitCompare.isAllowed(governor.profile) && splitActive) {
                            splitActive = false
                            main.post { onSplitStateChanged?.invoke(false) }
                        }
                        main.post { onFallback(msg) }
                    }
                }
            }
        }

        private fun uploadYuv(sw: Int, sh: Int, planes: Array<ByteBuffer>, strides: IntArray) {
            val widths = intArrayOf(sw, (sw + 1) / 2, (sw + 1) / 2)
            val heights = intArrayOf(sh, (sh + 1) / 2, (sh + 1) / 2)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            for (i in 0..2) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, yuvTex[i])
                GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, strides[i])
                planes[i].position(0)
                if (texW[i] != widths[i] || texH[i] != heights[i]) {
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, widths[i], heights[i], 0,
                        GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, planes[i])
                    texW[i] = widths[i]; texH[i] = heights[i]
                } else {
                    GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, widths[i], heights[i],
                        GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, planes[i])
                }
            }
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ROW_LENGTH, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }

        private fun drawYuv(texMat: FloatArray, colorMat: FloatArray, sw: Int, sh: Int, action: DeinterlaceAction) {
            GLES30.glUseProgram(yuvProg)
            GLES30.glUniformMatrix4fv(uYuvMat, 1, false, texMat, 0)
            for (i in 0..2) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, yuvTex[i])
            }
            GLES30.glUniform1i(uYuvY, 0)
            GLES30.glUniform1i(uYuvU, 1)
            GLES30.glUniform1i(uYuvV, 2)
            GLES30.glUniformMatrix3fv(uYuvColor, 1, false, colorMat, 0)
            GLES30.glUniform2f(uYuvSize, sw.toFloat(), sh.toFloat())
            GLES30.glUniform1i(uYuvDei, action.uniform)
            drawQuad(quadYuv)
        }

        private fun drawLight(srcTex: Int, texMat: FloatArray, sw: Int, sh: Int) {
            GLES30.glUseProgram(lightProg)
            GLES30.glUniformMatrix4fv(uLightMat, 1, false, texMat, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(uLightTex, 0)
            GLES30.glUniform2f(uLightStep, 1f / sw, 1f / sh)
            GLES30.glUniform1f(uLightSharpen, LightFilterParams.SHARPEN)
            GLES30.glUniform1i(uLightUseColor, 1)
            GLES30.glUniform3f(uLightGain, 1f, 1f, 1f)
            GLES30.glUniform1f(uLightBlack, LightFilterParams.BLACK_LIFT)
            GLES30.glUniform1f(uLightGamma, LightFilterParams.GAMMA)
            GLES30.glUniform1f(uLightSat, LightFilterParams.SATURATION)
            GLES30.glUniform1i(uLightUseGamut, 1)
            GLES30.glUniformMatrix3fv(uLightGamut, 1, false, LightFilterParams.GAMUT_NTSC_SMPTE_C, 0)
            GLES30.glUniform1f(uLightDither, LightFilterParams.DITHER)
            drawQuad(quadFbo)
        }

        private fun drawAnime90sSource(srcTex: Int, texMat: FloatArray, sw: Int, sh: Int) {
            GLES30.glUseProgram(animeSrcProg)
            GLES30.glUniformMatrix4fv(uASrcMat, 1, false, texMat, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(uASrcTex, 0)
            GLES30.glUniform2f(uASrcSize, sw.toFloat(), sh.toFloat())
            GLES30.glUniform2f(uASrcStep, 1f / sw, 1f / sh)
            GLES30.glUniform1f(uASrcDeblock, Anime90sFilterParams.DEBLOCK_STRENGTH)
            GLES30.glUniform1f(uASrcDeband, Anime90sFilterParams.DEBAND_STRENGTH)
            GLES30.glUniform1f(uASrcChroma, Anime90sFilterParams.CHROMA_SHARPEN)
            GLES30.glUniform1i(uASrcUseColor, 1)
            GLES30.glUniform3f(uASrcGain, 1f, 1f, 1f)
            GLES30.glUniform1f(uASrcBlack, Anime90sFilterParams.BLACK_LIFT)
            GLES30.glUniform1f(uASrcGamma, Anime90sFilterParams.GAMMA)
            GLES30.glUniform1f(uASrcSat, Anime90sFilterParams.SATURATION)
            GLES30.glUniform1i(uASrcUseGamut, 1)
            GLES30.glUniformMatrix3fv(uASrcGamut, 1, false, LightFilterParams.GAMUT_NTSC_SMPTE_C, 0)
            drawQuad(quadFbo)
        }

        private fun drawAnime90sUpscale(srcTex: Int, sw: Int, sh: Int) {
            GLES30.glUseProgram(animeUpProg)
            GLES30.glUniformMatrix4fv(uAUpMat, 1, false, I4, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(uAUpTex, 0)
            GLES30.glUniform2f(uAUpSize, sw.toFloat(), sh.toFloat())
            drawQuad(quadFbo)
        }

        private fun drawScreen(srcTex: Int, texMat: FloatArray) {
            GLES30.glUseProgram(screenProg)
            GLES30.glUniformMatrix4fv(uScreenMat, 1, false, texMat, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(uScreenTex, 0)
            drawQuad(quadFbo)
        }

        private fun drawQuad(buf: FloatBuffer) {
            buf.position(0)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, buf)
            buf.position(2)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, buf)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        }

        private fun ensureFbos(w: Int, h: Int): Boolean {
            if (fbos[0] != 0 && fboW == w && fboH == h) return true
            if (fbos[0] != 0) {
                GLES30.glDeleteFramebuffers(2, fbos, 0)
                GLES30.glDeleteTextures(2, fboTex, 0)
                fbos.fill(0); fboTex.fill(0)
            }
            GLES30.glGenFramebuffers(2, fbos, 0)
            GLES30.glGenTextures(2, fboTex, 0)
            for (i in 0..1) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTex[i])
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, fboTex[i], 0)
                if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                    return false
                }
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            fboW = w; fboH = h
            return true
        }

        private fun ensureFbo2x(w: Int, h: Int): Boolean {
            if (fbo2x != 0 && fbo2xW == w && fbo2xH == h) return true
            releaseFbo2x()
            val fb = IntArray(1)
            val tx = IntArray(1)
            GLES30.glGenFramebuffers(1, fb, 0)
            GLES30.glGenTextures(1, tx, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tx[0])
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fb[0])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tx[0], 0)
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glDeleteFramebuffers(1, fb, 0)
                GLES30.glDeleteTextures(1, tx, 0)
                return false
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            fbo2x = fb[0]; fbo2xTex = tx[0]; fbo2xW = w; fbo2xH = h
            return true
        }

        private fun releaseFbo2x() {
            if (fbo2x != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(fbo2x), 0)
                GLES30.glDeleteTextures(1, intArrayOf(fbo2xTex), 0)
                fbo2x = 0; fbo2xTex = 0; fbo2xW = 0; fbo2xH = 0
            }
        }

        private fun loadAsset(path: String): String =
            runCatching { context.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("")

        private fun compile(type: Int, src: String): Int {
            if (src.isBlank()) return 0
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                LightLog.e("Shader GL erreur : ${GLES30.glGetShaderInfoLog(s)}")
                GLES30.glDeleteShader(s)
                return 0
            }
            return s
        }

        private fun linkProgram(vertSrc: String, fragSrc: String): Int {
            val v = compile(GLES30.GL_VERTEX_SHADER, vertSrc)
            val f = compile(GLES30.GL_FRAGMENT_SHADER, fragSrc)
            if (v == 0 || f == 0) {
                if (v != 0) GLES30.glDeleteShader(v)
                if (f != 0) GLES30.glDeleteShader(f)
                return 0
            }
            val p = GLES30.glCreateProgram()
            GLES30.glAttachShader(p, v); GLES30.glAttachShader(p, f)
            GLES30.glLinkProgram(p)
            GLES30.glDeleteShader(v); GLES30.glDeleteShader(f)
            val ok = IntArray(1)
            GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                LightLog.e("Programme GL erreur : ${GLES30.glGetProgramInfoLog(p)}")
                GLES30.glDeleteProgram(p)
                return 0
            }
            return p
        }
    }

    companion object {
        private val I4 = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        // BT.601 / BT.709 limited-range YUV -> RGB (colonne-majeur, = Media3 VideoDecoderGLSurfaceView)
        private val BT601 = floatArrayOf(
            1.164f,  1.164f, 1.164f,
            0.000f, -0.392f, 2.017f,
            1.596f, -0.813f, 0.000f,
        )
        private val BT709 = floatArrayOf(
            1.164f,  1.164f, 1.164f,
            0.000f, -0.213f, 2.112f,
            1.793f, -0.533f, 0.000f,
        )

        private fun floatBuf(a: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }
    }
}
