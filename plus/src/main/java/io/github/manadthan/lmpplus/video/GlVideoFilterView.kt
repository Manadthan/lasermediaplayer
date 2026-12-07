package io.github.manadthan.lmpplus.video

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

private const val TAG = "LmpPlus/GlFilter"

/**
 * Vue OpenGL ES 3.0 multi-passes qui reçoit la sortie vidéo de libVLC via une SurfaceTexture :
 * - Si tous les filtres sont désactivés (passthrough / Puriste) : blit direct OES → écran.
 * - Passe 1 (FBO A, résolution source) : preprocess.frag (Overscan H/V, Deblock 8×8, Deband spatial, Chroma Sharpen).
 * - Passe 2 optionnelle (FBO B) : fsr_easu.frag (AMD FSR 1.0 EASU) ou anime4k_restore.frag (Anime4K léger).
 * - Passe finale (écran) : enhance.frag (Bicubic / Bicubic AR / 1:1, CAS/RCAS, 3D LUT 17³, Gamut 3×3, Dither, CRT).
 */
class GlVideoFilterView(
    context: Context,
    private val onSurfaceReady: (Surface) -> Unit,
    private val onSurfaceDestroyed: () -> Unit,
) : GLSurfaceView(context) {

    private val renderer = FilterVideoRenderer(
        context = context.applicationContext,
        onSurfaceCreated = { surface -> post { onSurfaceReady(surface) } },
        onSurfaceReleased = { post { onSurfaceDestroyed() } },
    )

    init {
        setEGLContextClientVersion(3)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        renderer.onFrameAvailableCallback = { requestRender() }
    }

    fun updateFilterConfig(config: VideoFilterConfig) {
        renderer.updateConfig(config)
        requestRender()
    }

    fun updateSourceSize(width: Int, height: Int, aspectRatio: Float = 4f / 3f) {
        renderer.updateSourceSize(width, height, aspectRatio)
        requestRender()
    }

    /** Retourne le rectangle exact de l'image rendue dans cette vue (clics tactiles menus DVD). */
    fun currentVideoRect(): Rect = renderer.videoRect()

    /** Dimensions courantes de la source DVD (ex. 720×480 NTSC ou 720×576 PAL). */
    fun currentSourceSize(): Pair<Int, Int> = renderer.currentSourceSize()

    fun releaseSurface() {
        queueEvent { renderer.release() }
    }
}

private class FboTarget {
    var fboId: Int = 0
        private set
    var texId: Int = 0
        private set
    var width: Int = 0
        private set
    var height: Int = 0
        private set

    fun ensureSize(w: Int, h: Int): Boolean {
        val tw = w.coerceAtLeast(1)
        val th = h.coerceAtLeast(1)
        if (fboId != 0 && texId != 0 && width == tw && height == th) return true
        release()

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        texId = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, tw, th, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fbo = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        fboId = fbo[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboId)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, texId, 0,
        )
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)

        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            Log.e(TAG, "FBO incomplet (${tw}x${th}), status=0x${status.toString(16)}")
            release()
            return false
        }
        width = tw
        height = th
        return true
    }

    fun release() {
        if (fboId != 0) {
            GLES30.glDeleteFramebuffers(1, intArrayOf(fboId), 0)
            fboId = 0
        }
        if (texId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(texId), 0)
            texId = 0
        }
        width = 0
        height = 0
    }
}

private class FilterVideoRenderer(
    private val context: Context,
    private val onSurfaceCreated: (Surface) -> Unit,
    private val onSurfaceReleased: () -> Unit,
) : GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    var onFrameAvailableCallback: (() -> Unit)? = null

    @Volatile private var config: VideoFilterConfig = VideoFilterConfig()
    @Volatile private var sourceWidth: Int = 720
    @Volatile private var sourceHeight: Int = 480
    @Volatile private var targetAspect: Float = 4f / 3f
    @Volatile private var viewWidth: Int = 1
    @Volatile private var viewHeight: Int = 1

    private val frameAvailable = AtomicBoolean(false)
    private var lastBufferWidth = 720
    private var lastBufferHeight = 480

    // Programmes GLSL
    private var passthroughProgram = 0
    private var preprocessProgram = 0
    private var fsrEasuProgram = 0
    private var anime4kProgram = 0
    private var enhanceProgram = 0

    // Uniforms passthrough
    private var ptTexLoc = -1
    private var ptTexMatrixLoc = -1

    // Uniforms preprocess (Passe 1)
    private var preTexLoc = -1
    private var preTexMatrixLoc = -1
    private var preSourceSizeLoc = -1
    private var preOverscanLoc = -1
    private var preDeblockLoc = -1
    private var preDebandLoc = -1
    private var preChromaSharpenLoc = -1

    // Uniforms FSR EASU (Passe 2A)
    private var fsrInputTexLoc = -1
    private var fsrSourceSizeLoc = -1

    // Uniforms Anime4K Restore (Passe 2B)
    private var a4kInputTexLoc = -1
    private var a4kSourceSizeLoc = -1

    // Uniforms enhance (Passe finale)
    private var enhInputTexLoc = -1
    private var enhColorLutLoc = -1
    private var enhInputSizeLoc = -1
    private var enhSourceSizeLoc = -1
    private var enhViewportSizeLoc = -1
    private var enhUpscaleModeLoc = -1
    private var enhCasStrengthLoc = -1
    private var enhUseRcasLoc = -1
    private var enhColorGainLoc = -1
    private var enhGammaLoc = -1
    private var enhBlackLiftLoc = -1
    private var enhSaturationLoc = -1
    private var enhUseColorLutLoc = -1
    private var enhUseGamutLoc = -1
    private var enhGamutMatrixLoc = -1
    private var enhDitherStrengthLoc = -1
    private var enhScanlineStrengthLoc = -1
    private var enhCrtMaskStrengthLoc = -1
    private var enhCrtHalationLoc = -1

    // Textures & FBOs
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var loadedLutMode: ColorLutMode? = null
    private val preprocessFbo = FboTarget()
    private val upscaleFbo = FboTarget()

    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null

    private val texMatrix = FloatArray(16).apply { android.opengl.Matrix.setIdentityM(this, 0) }

    // Fullscreen quad : (x, y, u, v)
    private val quadBuffer: FloatBuffer = ByteBuffer
        .allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer()
        .apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                    1f, -1f, 1f, 0f,
                    -1f, 1f, 0f, 1f,
                    1f, 1f, 1f, 1f,
                ),
            )
            position(0)
        }

    fun updateConfig(newConfig: VideoFilterConfig) {
        config = newConfig
    }

    fun updateSourceSize(width: Int, height: Int, aspect: Float) {
        if (width > 0 && height > 0) {
            sourceWidth = width
            sourceHeight = height
        }
        if (aspect > 0.1f) {
            targetAspect = aspect
        }
    }

    fun currentSourceSize(): Pair<Int, Int> = sourceWidth to sourceHeight

    fun videoRect(): Rect {
        val vw = viewWidth.coerceAtLeast(1)
        val vh = viewHeight.coerceAtLeast(1)
        val viewAspect = vw.toFloat() / vh.toFloat()
        return if (viewAspect > targetAspect) {
            val drawW = (vh * targetAspect).toInt()
            val left = (vw - drawW) / 2
            Rect(left, 0, left + drawW, vh)
        } else {
            val drawH = (vw / targetAspect).toInt()
            val top = (vh - drawH) / 2
            Rect(0, top, vw, top + drawH)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, eglConfig: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)

        passthroughProgram = buildProgram(VERTEX_SHADER_OES, PASSTHROUGH_FRAGMENT_SHADER)
        if (passthroughProgram != 0) {
            ptTexLoc = GLES30.glGetUniformLocation(passthroughProgram, "uTexture")
            ptTexMatrixLoc = GLES30.glGetUniformLocation(passthroughProgram, "uTexMatrix")
        }

        preprocessProgram = buildProgram(VERTEX_SHADER_OES, loadShaderAsset("shaders/preprocess.frag"))
        if (preprocessProgram != 0) {
            preTexLoc = GLES30.glGetUniformLocation(preprocessProgram, "uTexture")
            preTexMatrixLoc = GLES30.glGetUniformLocation(preprocessProgram, "uTexMatrix")
            preSourceSizeLoc = GLES30.glGetUniformLocation(preprocessProgram, "uSourceSize")
            preOverscanLoc = GLES30.glGetUniformLocation(preprocessProgram, "uOverscan")
            preDeblockLoc = GLES30.glGetUniformLocation(preprocessProgram, "uDeblockStrength")
            preDebandLoc = GLES30.glGetUniformLocation(preprocessProgram, "uDebandStrength")
            preChromaSharpenLoc = GLES30.glGetUniformLocation(preprocessProgram, "uChromaSharpen")
        }

        fsrEasuProgram = buildProgram(VERTEX_SHADER_2D, loadShaderAsset("shaders/fsr_easu.frag"))
        if (fsrEasuProgram != 0) {
            fsrInputTexLoc = GLES30.glGetUniformLocation(fsrEasuProgram, "uInputTex")
            fsrSourceSizeLoc = GLES30.glGetUniformLocation(fsrEasuProgram, "uSourceSize")
        }

        anime4kProgram = buildProgram(VERTEX_SHADER_2D, loadShaderAsset("shaders/anime4k_restore.frag"))
        if (anime4kProgram != 0) {
            a4kInputTexLoc = GLES30.glGetUniformLocation(anime4kProgram, "uInputTex")
            a4kSourceSizeLoc = GLES30.glGetUniformLocation(anime4kProgram, "uSourceSize")
        }

        enhanceProgram = buildProgram(VERTEX_SHADER_2D, loadShaderAsset("shaders/enhance.frag"))
        if (enhanceProgram != 0) {
            enhInputTexLoc = GLES30.glGetUniformLocation(enhanceProgram, "uInputTex")
            enhColorLutLoc = GLES30.glGetUniformLocation(enhanceProgram, "uColorLut")
            enhInputSizeLoc = GLES30.glGetUniformLocation(enhanceProgram, "uInputSize")
            enhSourceSizeLoc = GLES30.glGetUniformLocation(enhanceProgram, "uSourceSize")
            enhViewportSizeLoc = GLES30.glGetUniformLocation(enhanceProgram, "uViewportSize")
            enhUpscaleModeLoc = GLES30.glGetUniformLocation(enhanceProgram, "uUpscaleMode")
            enhCasStrengthLoc = GLES30.glGetUniformLocation(enhanceProgram, "uCasStrength")
            enhUseRcasLoc = GLES30.glGetUniformLocation(enhanceProgram, "uUseRcas")
            enhColorGainLoc = GLES30.glGetUniformLocation(enhanceProgram, "uColorGain")
            enhGammaLoc = GLES30.glGetUniformLocation(enhanceProgram, "uGamma")
            enhBlackLiftLoc = GLES30.glGetUniformLocation(enhanceProgram, "uBlackLift")
            enhSaturationLoc = GLES30.glGetUniformLocation(enhanceProgram, "uSaturation")
            enhUseColorLutLoc = GLES30.glGetUniformLocation(enhanceProgram, "uUseColorLut")
            enhUseGamutLoc = GLES30.glGetUniformLocation(enhanceProgram, "uUseGamut")
            enhGamutMatrixLoc = GLES30.glGetUniformLocation(enhanceProgram, "uGamutMatrix")
            enhDitherStrengthLoc = GLES30.glGetUniformLocation(enhanceProgram, "uDitherStrength")
            enhScanlineStrengthLoc = GLES30.glGetUniformLocation(enhanceProgram, "uScanlineStrength")
            enhCrtMaskStrengthLoc = GLES30.glGetUniformLocation(enhanceProgram, "uCrtMaskStrength")
            enhCrtHalationLoc = GLES30.glGetUniformLocation(enhanceProgram, "uCrtHalation")
        }

        val textures = IntArray(1)
        GLES30.glGenTextures(1, textures, 0)
        oesTextureId = textures[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val st = SurfaceTexture(oesTextureId).apply {
            setDefaultBufferSize(sourceWidth, sourceHeight)
            setOnFrameAvailableListener(this@FilterVideoRenderer)
        }
        lastBufferWidth = sourceWidth
        lastBufferHeight = sourceHeight
        surfaceTexture = st
        val surf = Surface(st)
        surface = surf
        onSurfaceCreated(surf)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width.coerceAtLeast(1)
        viewHeight = height.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        val st = surfaceTexture ?: return
        val sw = sourceWidth.coerceAtLeast(1)
        val sh = sourceHeight.coerceAtLeast(1)
        if (sw != lastBufferWidth || sh != lastBufferHeight) {
            st.setDefaultBufferSize(sw, sh)
            lastBufferWidth = sw
            lastBufferHeight = sh
        }
        if (frameAvailable.compareAndSet(true, false)) {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        }

        val rect = videoRect()
        val glBottom = viewHeight - rect.bottom
        val cfg = config

        // Chemin rapide sans FBO quand tous les filtres sont désactivés (Puriste) ou si un shader manque
        if (cfg.isPassthrough || preprocessProgram == 0 || enhanceProgram == 0 || !preprocessFbo.ensureSize(sw, sh)) {
            drawPassthrough(rect, glBottom)
            return
        }

        // ---- Passe 1 : Prétraitement OES -> FBO A (résolution source) ----
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, preprocessFbo.fboId)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(preprocessProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(preTexLoc, 0)
        if (preTexMatrixLoc >= 0) GLES30.glUniformMatrix4fv(preTexMatrixLoc, 1, false, texMatrix, 0)
        GLES30.glUniform2f(preSourceSizeLoc, sw.toFloat(), sh.toFloat())
        GLES30.glUniform2f(preOverscanLoc, cfg.overscanX, cfg.overscanY)
        GLES30.glUniform1f(preDeblockLoc, cfg.deblockStrength)
        GLES30.glUniform1f(preDebandLoc, cfg.debandStrength)
        GLES30.glUniform1f(preChromaSharpenLoc, cfg.chromaSharpen)
        drawQuad()

        // ---- Passe 2 optionnelle : FSR EASU ou Anime4K Restore -> FBO B ----
        var finalInputTex = preprocessFbo.texId
        var finalInputW = sw
        var finalInputH = sh
        var finalUpscaleMode = when (cfg.upscaleMode) {
            UpscaleMode.BILINEAR -> 0
            UpscaleMode.BICUBIC -> 1
            UpscaleMode.BICUBIC_AR -> 2
            UpscaleMode.FSR -> 0       // Fallback bilinéaire si FBO B échoue, sinon 1:1 après EASU
            UpscaleMode.ANIME4K -> 2   // Bicubic AR sur l'image restaurée par Anime4K
        }
        var useRcas = 0

        if (cfg.upscaleMode == UpscaleMode.FSR && fsrEasuProgram != 0 &&
            upscaleFbo.ensureSize(rect.width(), rect.height())
        ) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, upscaleFbo.fboId)
            GLES30.glViewport(0, 0, upscaleFbo.width, upscaleFbo.height)
            GLES30.glUseProgram(fsrEasuProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, preprocessFbo.texId)
            GLES30.glUniform1i(fsrInputTexLoc, 0)
            GLES30.glUniform2f(fsrSourceSizeLoc, sw.toFloat(), sh.toFloat())
            drawQuad()

            finalInputTex = upscaleFbo.texId
            finalInputW = upscaleFbo.width
            finalInputH = upscaleFbo.height
            finalUpscaleMode = 0
            useRcas = 1
        } else if (cfg.upscaleMode == UpscaleMode.ANIME4K && anime4kProgram != 0 &&
            upscaleFbo.ensureSize(sw, sh)
        ) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, upscaleFbo.fboId)
            GLES30.glViewport(0, 0, sw, sh)
            GLES30.glUseProgram(anime4kProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, preprocessFbo.texId)
            GLES30.glUniform1i(a4kInputTexLoc, 0)
            GLES30.glUniform2f(a4kSourceSizeLoc, sw.toFloat(), sh.toFloat())
            drawQuad()

            finalInputTex = upscaleFbo.texId
            finalInputW = sw
            finalInputH = sh
            finalUpscaleMode = 2
        }

        // ---- Table 3D LUT (upload paresseux uniquement au changement de mode) ----
        val useLut = if (cfg.colorLut != ColorLutMode.OFF) {
            ensureColorLut(cfg.colorLut)
            if (lutTextureId != 0) 1 else 0
        } else {
            0
        }

        // ---- Passe finale : enhance.frag -> écran ----
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glViewport(rect.left, glBottom, rect.width(), rect.height())

        GLES30.glUseProgram(enhanceProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, finalInputTex)
        GLES30.glUniform1i(enhInputTexLoc, 0)

        if (useLut != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
            GLES30.glUniform1i(enhColorLutLoc, 1)
        }

        GLES30.glUniform2f(enhInputSizeLoc, finalInputW.toFloat(), finalInputH.toFloat())
        GLES30.glUniform2f(enhSourceSizeLoc, sw.toFloat(), sh.toFloat())
        GLES30.glUniform2f(enhViewportSizeLoc, rect.width().toFloat(), rect.height().toFloat())
        GLES30.glUniform1i(enhUpscaleModeLoc, finalUpscaleMode)
        GLES30.glUniform1f(enhCasStrengthLoc, cfg.casStrength)
        GLES30.glUniform1i(enhUseRcasLoc, useRcas)
        GLES30.glUniform3f(enhColorGainLoc, cfg.redGain, cfg.greenGain, cfg.blueGain)
        GLES30.glUniform1f(enhGammaLoc, cfg.gamma)
        GLES30.glUniform1f(enhBlackLiftLoc, cfg.blackLift)
        GLES30.glUniform1f(enhSaturationLoc, cfg.saturation)
        GLES30.glUniform1i(enhUseColorLutLoc, useLut)
        GLES30.glUniform1i(enhUseGamutLoc, if (cfg.gamut != GamutMode.OFF) 1 else 0)
        if (enhGamutMatrixLoc >= 0) {
            GLES30.glUniformMatrix3fv(enhGamutMatrixLoc, 1, false, cfg.gamut.matrix3x3ColumnMajor(), 0)
        }
        val dither = if (cfg.debandStrength > 0.001f) cfg.debandStrength else if (useLut != 0) 0.35f else 0f
        GLES30.glUniform1f(enhDitherStrengthLoc, dither)
        GLES30.glUniform1f(enhScanlineStrengthLoc, cfg.scanlineStrength)
        GLES30.glUniform1f(enhCrtMaskStrengthLoc, cfg.crtMaskStrength)
        GLES30.glUniform1f(enhCrtHalationLoc, cfg.crtHalation)

        drawQuad()
    }

    private fun drawPassthrough(rect: Rect, glBottom: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        if (passthroughProgram == 0) return
        GLES30.glViewport(rect.left, glBottom, rect.width(), rect.height())
        GLES30.glUseProgram(passthroughProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(ptTexLoc, 0)
        if (ptTexMatrixLoc >= 0) GLES30.glUniformMatrix4fv(ptTexMatrixLoc, 1, false, texMatrix, 0)
        drawQuad()
    }

    private fun ensureColorLut(mode: ColorLutMode) {
        if (loadedLutMode == mode && lutTextureId != 0) return
        if (lutTextureId == 0) {
            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            lutTextureId = tex[0]
        }
        val bytes = ColorLutGenerator.generateRgb8(mode)
        val buffer = ByteBuffer.allocateDirect(bytes.size).apply {
            put(bytes)
            position(0)
        }
        val size = ColorLutGenerator.SIZE
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexImage3D(
            GLES30.GL_TEXTURE_3D, 0, GLES30.GL_RGB8,
            size, size, size, 0,
            GLES30.GL_RGB, GLES30.GL_UNSIGNED_BYTE, buffer,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_3D, GLES30.GL_TEXTURE_WRAP_R, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, 0)
        loadedLutMode = mode
    }

    private fun drawQuad() {
        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)

        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    override fun onFrameAvailable(st: SurfaceTexture?) {
        frameAvailable.set(true)
        onFrameAvailableCallback?.invoke()
    }

    fun release() {
        surface?.release()
        surface = null
        surfaceTexture?.release()
        surfaceTexture = null
        preprocessFbo.release()
        upscaleFbo.release()
        listOf(passthroughProgram, preprocessProgram, fsrEasuProgram, anime4kProgram, enhanceProgram).forEach {
            if (it != 0) GLES30.glDeleteProgram(it)
        }
        passthroughProgram = 0
        preprocessProgram = 0
        fsrEasuProgram = 0
        anime4kProgram = 0
        enhanceProgram = 0
        if (oesTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(oesTextureId), 0)
            oesTextureId = 0
        }
        if (lutTextureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(lutTextureId), 0)
            lutTextureId = 0
            loadedLutMode = null
        }
        onSurfaceReleased()
    }

    private fun loadShaderAsset(path: String): String = try {
        context.assets.open(path).bufferedReader().use { it.readText() }
    } catch (e: Exception) {
        Log.e(TAG, "Asset shader $path illisible", e)
        ""
    }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        if (fragmentSrc.isBlank()) return 0
        val vShader = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc)
        val fShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSrc)
        if (vShader == 0 || fShader == 0) {
            if (vShader != 0) GLES30.glDeleteShader(vShader)
            if (fShader != 0) GLES30.glDeleteShader(fShader)
            return 0
        }

        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, vShader)
        GLES30.glAttachShader(program, fShader)
        GLES30.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        GLES30.glDeleteShader(vShader)
        GLES30.glDeleteShader(fShader)

        if (linkStatus[0] == 0) {
            Log.e(TAG, "Link shader échoué : ${GLES30.glGetProgramInfoLog(program)}")
            GLES30.glDeleteProgram(program)
            return 0
        }
        return program
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            Log.e(TAG, "Compilation shader échouée : ${GLES30.glGetShaderInfoLog(shader)}")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        private const val VERTEX_SHADER_OES = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
uniform mat4 uTexMatrix;
out vec2 vTexCoord;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vTexCoord = (uTexMatrix * vec4(aTexCoord, 0.0, 1.0)).xy;
}
"""

        private const val VERTEX_SHADER_2D = """#version 300 es
layout(location = 0) in vec2 aPosition;
layout(location = 1) in vec2 aTexCoord;
out vec2 vTexCoord;
void main() {
    gl_Position = vec4(aPosition, 0.0, 1.0);
    vTexCoord = aTexCoord;
}
"""

        private const val PASSTHROUGH_FRAGMENT_SHADER = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTexture;
in vec2 vTexCoord;
out vec4 fragColor;
void main() {
    fragColor = texture(uTexture, vTexCoord);
}
"""
    }
}
