package io.github.manadthan.lmpplus.video

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Debug
import android.util.Log
import android.view.Display
import android.view.Surface
import io.github.manadthan.lmpplus.storage.SessionLog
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
 * - FEAT-029b, profil « Anime 90s Léger » : passe source OES → FBO A à la définition du DVD (light.frag : netteté
 *   légère de la luminance, couleur, gamut ; overscan dans la matrice de texture), puis passe écran à une lecture
 *   bilinéaire par pixel + dithering (light_screen.frag). Le coût suit le travail par pixel de l'écran.
 * - Passe 1 (FBO A, résolution source) : preprocess.frag (Overscan H/V, Deblock 8×8, Deband spatial, Chroma Sharpen).
 * - Passe 2 optionnelle (FBO B) : fsr_easu.frag (AMD FSR 1.0 EASU) ou une chaîne Anime4K (FEAT-022) :
 *   Restore CNN (M) + CNN ×2 (M), Restore seul (FEAT-022b), CNN ×2 (M) seul, ou Anime4K léger ; repli automatique
 *   selon la cadence mesurée ([Anime4kGovernor]) ou en cas d'échec de compilation / FBO flottant.
 * - Passe finale (écran) : enhance.frag (Bicubic / Bicubic AR / 1:1, CAS/RCAS, 3D LUT 17³, Gamut 3×3, Dither, CRT).
 *   Écran partagé (FEAT-022) : moitié gauche sans Anime4K (Bicubic AR), moitié droite avec, séparées d'un trait.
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
    private var isFloat: Boolean = false

    fun ensureSize(w: Int, h: Int, floatingPoint: Boolean = false): Boolean {
        val tw = w.coerceAtLeast(1)
        val th = h.coerceAtLeast(1)
        if (fboId != 0 && texId != 0 && width == tw && height == th && isFloat == floatingPoint) return true
        release()

        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        texId = tex[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        val internalFormat = if (floatingPoint) GLES30.GL_RGBA16F else GLES30.GL_RGBA8
        val dataType = if (floatingPoint) GLES30.GL_HALF_FLOAT else GLES30.GL_UNSIGNED_BYTE
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, internalFormat, tw, th, 0,
            GLES30.GL_RGBA, dataType, null,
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
            Log.e(TAG, "FBO incomplet (${tw}x${th}, float=$floatingPoint), status=0x${status.toString(16)}")
            release()
            return false
        }
        width = tw
        height = th
        isFloat = floatingPoint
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

    /** FEAT-022c : logcat `LmpPlus/GlFilter` + dbz.log (export des journaux sans PC). Lignes rares seulement. */
    private fun diag(priority: Int, msg: String, t: Throwable? = null) =
        SessionLog.tagged(context, TAG, priority, msg, t)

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
    private var lightProgram = 0
    private var lightScreenProgram = 0
    private var preprocessProgram = 0
    private var fsrEasuProgram = 0
    private var anime4kProgram = 0
    private var enhanceProgram = 0

    // Uniforms passthrough
    private var ptTexLoc = -1
    private var ptTexMatrixLoc = -1

    // FEAT-029 / FEAT-029b : uniforms du profil Léger (light.frag, passe source ; light_screen.frag, passe écran)
    private var lightScreenTexLoc = -1
    private var lightScreenDitherLoc = -1
    private var lightTexLoc = -1
    private var lightTexMatrixLoc = -1
    private var lightTexelStepLoc = -1
    private var lightSharpenLoc = -1
    private var lightUseColorLoc = -1
    private var lightColorGainLoc = -1
    private var lightBlackLiftLoc = -1
    private var lightGammaLoc = -1
    private var lightSaturationLoc = -1
    private var lightUseGamutLoc = -1
    private var lightGamutMatrixLoc = -1
    private var lightDitherLoc = -1
    /** FEAT-029b S6 : raison de l'absence des programmes Léger (null : compilés), ligne écrite une fois par lecture. */
    private var lightFailReason: String? = null
    private var lightWarned = false
    /** FEAT-029 : uniforms recalculés seulement quand la configuration change (aucune allocation par image). */
    private var lightParamsCfg: VideoFilterConfig? = null
    private var lightParams: LightPassParams? = null
    private val lightTexMatrix = FloatArray(16)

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
    private var enhPassModeLoc = -1

    // Textures & FBOs
    private var oesTextureId = 0
    private var lutTextureId = 0
    private var loadedLutMode: ColorLutMode? = null
    private val preprocessFbo = FboTarget()
    private val upscaleFbo = FboTarget()
    /** FEAT-025b : sortie de la passe source (CAS + couleur) à la définition de l'entrée de la passe écran. */
    private val colorFbo = FboTarget()
    private var colorPassWarned = false

    // Anime4K v3.2 CNN ×2 (M) : 9 passes compilées paresseusement + 8 FBO RGBA16F
    private var glRendererName: String? = null
    private var cnnInitialized = false
    private var cnnFailed = false

    // FEAT-022 : Anime4K v4.0 Restore CNN (M) : 8 passes (réutilise les FBO RGBA16F du CNN) -> restoreFbo (RGBA8)
    private var restoreInitialized = false
    private var restoreFailed = false
    private val restorePrograms = IntArray(8)
    private val restoreSourceSizeLocs = IntArray(8) { -1 }
    private val restoreSingleTexLocs = IntArray(7) { -1 }
    private val restorePass7TexLocs = IntArray(8) { -1 }
    private val restoreFbo = FboTarget()

    // FEAT-022 : cadence et repli de la chaîne Anime4K de cette lecture
    private val governor = Anime4kGovernor()
    private var lastLoggedChain: Anime4kChain? = null

    // FEAT-025 : cadence de la source (arrivées libVLC), bilan de rendu de tout profil, chaîne mémorisée par appareil
    private val cadence = SourceCadence()
    private val renderReport = RenderReport()
    private val chainMemory = Anime4kMemory(context)
    private var governorKey: String? = null

    // FEAT-025b : repli des filtres coûteux (sans Anime4K), fréquence réelle de l'écran pour le budget
    private val filterGovernor = FilterGovernor()
    private var framesSinceRefreshCheck = 0

    // FEAT-028 : temps GPU par passe (requêtes asynchrones), null si l'extension manque
    private var gpuTimings: GpuPassTimings? = null
    private var gpuTiming = false

    // FEAT-027 : matrice de texture avec rognage SMPTE (texMatrix × recadrage)
    private val drawTexMatrix = FloatArray(16)
    private val cnnPrograms = IntArray(9)
    private val cnnSourceSizeLocs = IntArray(9) { -1 }
    private val cnnSingleTexLocs = IntArray(7) { -1 }
    private val cnnPass7TexLocs = IntArray(7) { -1 }
    private var cnnPass8MainLoc = -1
    private var cnnPass8LastLoc = -1
    private val cnnFbos = Array(8) { FboTarget() }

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
        // FEAT-025b S5 : un autre profil ou interrupteur choisi par l'utilisateur rétablit les filtres coupés
        if (newConfig != config) filterGovernorResetPending = true
        config = newConfig
    }

    @Volatile private var filterGovernorResetPending = false

    // Dernière géométrie journalisée (thread GL seulement)
    private var geoSw = -1
    private var geoSh = -1
    private var geoAspect = -1f
    private var geoVw = -1
    private var geoVh = -1
    private var geoCrop = -1f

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
        val glRenderer = GLES30.glGetString(GLES30.GL_RENDERER)
        glRendererName = glRenderer
        SessionLog.saveGpu(context, glRenderer)
        val auto = GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, glRenderer)
        diag(Log.INFO, "GPU=$glRenderer · Anime4K Auto=${auto?.logName}")
        // FEAT-028 S5 : temps GPU par passe si le GPU offre les requêtes de temps
        gpuTimings?.release()
        gpuTimings = if (GlTimerQueries.supported(GLES30.glGetString(GLES30.GL_EXTENSIONS))) {
            GpuPassTimings(GlTimerQueries())
        } else {
            diag(Log.INFO, "Temps GPU par passe indisponible (${GlTimerQueries.EXTENSION} absente) : bilans « gpu=indisponible »")
            null
        }
        renderReport.gpuSupported = gpuTimings != null

        passthroughProgram = buildProgram(VERTEX_SHADER_OES, PASSTHROUGH_FRAGMENT_SHADER)
        if (passthroughProgram != 0) {
            ptTexLoc = GLES30.glGetUniformLocation(passthroughProgram, "uTexture")
            ptTexMatrixLoc = GLES30.glGetUniformLocation(passthroughProgram, "uTexMatrix")
        }

        // FEAT-029 : profil Léger en une seule passe (repli passthrough si le programme manque, S8)
        val lightSrc = loadShaderAsset("shaders/light.frag")
        lightProgram = buildProgram(VERTEX_SHADER_OES, lightSrc)
        val lightScreenSrc = loadShaderAsset("shaders/light_screen.frag")
        lightScreenProgram = buildProgram(VERTEX_SHADER_2D, lightScreenSrc)
        lightWarned = false
        lightFailReason = when {
            lightSrc.isBlank() -> "asset shaders/light.frag illisible"
            lightProgram == 0 -> "compilation ou lien de light.frag échoué (ligne précédente)"
            lightScreenSrc.isBlank() -> "asset shaders/light_screen.frag illisible"
            lightScreenProgram == 0 -> "compilation ou lien de light_screen.frag échoué (ligne précédente)"
            else -> null
        }
        if (lightScreenProgram != 0) {
            lightScreenTexLoc = GLES30.glGetUniformLocation(lightScreenProgram, "uTexture")
            lightScreenDitherLoc = GLES30.glGetUniformLocation(lightScreenProgram, "uDitherStrength")
        }
        if (lightProgram != 0) {
            lightTexLoc = GLES30.glGetUniformLocation(lightProgram, "uTexture")
            lightTexMatrixLoc = GLES30.glGetUniformLocation(lightProgram, "uTexMatrix")
            lightTexelStepLoc = GLES30.glGetUniformLocation(lightProgram, "uTexelStep")
            lightSharpenLoc = GLES30.glGetUniformLocation(lightProgram, "uSharpen")
            lightUseColorLoc = GLES30.glGetUniformLocation(lightProgram, "uUseColor")
            lightColorGainLoc = GLES30.glGetUniformLocation(lightProgram, "uColorGain")
            lightBlackLiftLoc = GLES30.glGetUniformLocation(lightProgram, "uBlackLift")
            lightGammaLoc = GLES30.glGetUniformLocation(lightProgram, "uGamma")
            lightSaturationLoc = GLES30.glGetUniformLocation(lightProgram, "uSaturation")
            lightUseGamutLoc = GLES30.glGetUniformLocation(lightProgram, "uUseGamut")
            lightGamutMatrixLoc = GLES30.glGetUniformLocation(lightProgram, "uGamutMatrix")
            lightDitherLoc = GLES30.glGetUniformLocation(lightProgram, "uDitherStrength")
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
            enhPassModeLoc = GLES30.glGetUniformLocation(enhanceProgram, "uPassMode")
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
        updateRefreshRate()
    }

    /** FEAT-025b S3 : période réelle de l'écran (le RP6 passe à 120 Hz sur secteur, MatchDisplayRate). */
    private fun updateRefreshRate() {
        val hz = runCatching {
            (context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate
        }.getOrNull() ?: return
        if (hz > 10f) cadence.setRefreshMs(1000.0 / hz)
    }

    /** Ce qu'une passe de rendu a dessiné (FEAT-025 : mesure du rendu pour tout profil). */
    private class Drawn(val newFrame: Boolean, val cfg: VideoFilterConfig, val chain: Anime4kChain?)

    override fun onDrawFrame(gl: GL10?) {
        val frameStartNs = System.nanoTime()
        val cpuStartNs = Debug.threadCpuTimeNanos()
        // FEAT-028 S4 : résultats GPU des images précédentes déjà prêts (jamais d'attente)
        gpuTimings?.poll()?.forEach(renderReport::onGpu)
        val drawn = drawFrame() ?: return
        if (!drawn.newFrame) return
        val cpuSubmitNs = Debug.threadCpuTimeNanos()
        // FEAT-025 : temps de rendu de chaque nouvelle image (tout profil), retard par rapport à la source
        GLES30.glFinish()
        val endNs = System.nanoTime()
        val cpuEndNs = Debug.threadCpuTimeNanos()
        val sample = cadence.onRendered(
            frameStartNs / 1e6, endNs / 1e6,
            cpuMs = (cpuEndNs - cpuStartNs) / 1e6, cpuSubmitMs = (cpuSubmitNs - cpuStartNs) / 1e6,
        )
        val label = RenderReport.label(drawn.cfg, drawn.chain)
        if (sample.counted) gpuTimings?.endFrame(label) else gpuTimings?.abandonFrame()
        for (r in renderReport.onFrame(label, sample)) {
            diag(Log.INFO, RenderReport.format(r))
        }
        if (++framesSinceRefreshCheck >= 120) { framesSinceRefreshCheck = 0; updateRefreshRate() }
        // FEAT-025b S4 : sans Anime4K (ou Anime4K replié sur « aucune »), dernier recours sur les filtres coûteux
        val noAnime4k = drawn.chain == null || drawn.chain == Anime4kChain.NONE
        // FEAT-029 S5 : le Léger (une passe) n'a rien à céder au repli des filtres coûteux
        if (!drawn.cfg.isPassthrough && !drawn.cfg.isSinglePass) {
            filterGovernor.onFrame(drawn.cfg, noAnime4k, sample)?.let { diag(Log.WARN, FilterGovernor.format(it)) }
        }
        val chain = drawn.chain ?: return
        if (chain == Anime4kChain.NONE) return
        for (ev in governor.onFrame(chain, sample)) {
            when (ev) {
                is Anime4kGovernor.Event.Report -> diag(Log.INFO, Anime4kGovernor.formatReport(ev))
                is Anime4kGovernor.Event.Degrade -> {
                    diag(Log.WARN, Anime4kGovernor.formatDegrade(ev))
                    val key = governorKey
                    val cap = governor.cadenceCap
                    if (key != null && cap != null) chainMemory.save(key, cap)
                }
            }
        }
    }

    private fun drawFrame(): Drawn? {
        val st = surfaceTexture ?: return null
        val sw = sourceWidth.coerceAtLeast(1)
        val sh = sourceHeight.coerceAtLeast(1)
        if (sw != lastBufferWidth || sh != lastBufferHeight) {
            st.setDefaultBufferSize(sw, sh)
            lastBufferWidth = sw
            lastBufferHeight = sh
        }
        val newFrame = frameAvailable.compareAndSet(true, false)
        if (newFrame) {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
        }
        // FEAT-028 : seules les nouvelles images sont mesurées
        gpuTiming = newFrame && gpuTimings != null
        if (gpuTiming) gpuTimings?.beginFrame()

        val rect = videoRect()
        val glBottom = viewHeight - rect.bottom
        if (filterGovernorResetPending) { filterGovernorResetPending = false; filterGovernor.reset() }
        val cfg = filterGovernor.apply(config)

        // FEAT-027 : rognage SMPTE composé à la matrice de la SurfaceTexture (passthrough et prétraitement)
        val crop = SmpteCrop.sideFraction(cfg.smpteCrop, sw, sh, targetAspect)
        if (crop > 0f) {
            android.opengl.Matrix.multiplyMM(drawTexMatrix, 0, texMatrix, 0, SmpteCrop.cropMatrix(crop), 0)
        } else {
            System.arraycopy(texMatrix, 0, drawTexMatrix, 0, 16)
        }
        // Diagnostic des proportions : une ligne à chaque changement de source, de vue, de rapport ou de rognage
        if (sw != geoSw || sh != geoSh || targetAspect != geoAspect || viewWidth != geoVw || viewHeight != geoVh || crop != geoCrop) {
            geoSw = sw; geoSh = sh; geoAspect = targetAspect; geoVw = viewWidth; geoVh = viewHeight; geoCrop = crop
            diag(Log.INFO, FrameGeometry.describe(sw, sh, targetAspect, viewWidth, viewHeight,
                rect.left, rect.top, rect.width(), rect.height(), crop))
        }

        // Chemins rapides : Puriste (tous les filtres désactivés) ou si un shader / le FBO de prétraitement manque, sans
        // FBO ; profil Léger en deux passes légères (FEAT-029b) dans le FBO de prétraitement, inutilisé en Léger
        val lightProgramOk = lightProgram != 0 && lightScreenProgram != 0
        var lightFboOk = true
        val renderPath = RenderPathPlan.choose(cfg, lightProgramOk,
            lightFboOk = { preprocessFbo.ensureSize(sw, sh).also { lightFboOk = it } }) {
            preprocessProgram != 0 && enhanceProgram != 0 && preprocessFbo.ensureSize(sw, sh)
        }
        if (cfg.isSinglePass && !cfg.isPassthrough && (!lightProgramOk || !lightFboOk) && !lightWarned) {
            lightWarned = true
            val reason = if (!lightProgramOk) lightFailReason ?: "programme absent" else "FBO ${sw}x${sh} refusé"
            diag(Log.WARN, "Léger indisponible : $reason ; repli Puriste (passthrough)")
        }
        if (renderPath == RenderPath.LIGHT) {
            drawLight(cfg, rect, glBottom, sw, sh)
            return Drawn(newFrame, cfg, null)
        }
        if (renderPath == RenderPath.PASSTHROUGH) {
            gpuBegin(GpuPass.DIRECT)
            drawPassthrough(rect, glBottom)
            gpuEnd()
            return Drawn(newFrame, cfg, null)
        }

        // ---- Passe 1 : Prétraitement OES -> FBO A (résolution source) ----
        gpuBegin(GpuPass.PRE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, preprocessFbo.fboId)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(preprocessProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(preTexLoc, 0)
        if (preTexMatrixLoc >= 0) GLES30.glUniformMatrix4fv(preTexMatrixLoc, 1, false, drawTexMatrix, 0)
        GLES30.glUniform2f(preSourceSizeLoc, sw.toFloat(), sh.toFloat())
        GLES30.glUniform2f(preOverscanLoc, cfg.overscanX, cfg.overscanY)
        GLES30.glUniform1f(preDeblockLoc, cfg.deblockStrength)
        GLES30.glUniform1f(preDebandLoc, cfg.debandStrength)
        GLES30.glUniform1f(preChromaSharpenLoc, cfg.chromaSharpen)
        drawQuad()
        gpuEnd()

        // ---- Passe 2 optionnelle : FSR EASU ou chaîne Anime4K (Restore + CNN ×2, CNN ×2, léger ×2) ----
        gpuBegin(GpuPass.ANIME4K)
        val up = runUpscale(cfg, sw, sh, rect)
        gpuEnd()
        // FEAT-028 : upscaling simple ou Anime4K replié sur « aucune » : rien dessiné, pas de ligne « anime4k »
        if (up.tex == preprocessFbo.texId) gpuTimings?.dropPass(GpuPass.ANIME4K)

        // ---- Table 3D LUT : toujours liée sur GL_TEXTURE1 (sinon sampler3D et sampler2D partagent l'unité 0 -> GL_INVALID_OPERATION / écran noir) ----
        val useLut = if (cfg.colorLut != ColorLutMode.OFF) {
            ensureColorLut(cfg.colorLut)
            if (lutTextureId != 0) 1 else 0
        } else {
            if (lutTextureId == 0) ensureColorLut(ColorLutMode.OFF)
            0
        }

        // ---- FEAT-025b : passe source (CAS + couleur à la définition de l'entrée), sauf FSR / écran partagé / FBO refusé ----
        val compareShown = cfg.showsCompareSplit && up.chain != null && up.chain != Anime4kChain.NONE
        val wantsTwoPass = PipelinePlan.choose(cfg, compareShown, colorFboOk = true) == PipelinePath.TWO_PASS
        val colorOk = wantsTwoPass && colorFbo.ensureSize(up.width, up.height)
        if (wantsTwoPass && !colorOk && !colorPassWarned) {
            colorPassWarned = true
            diag(Log.WARN, "Passe source (FEAT-025b) indisponible : FBO ${up.width}x${up.height} refusé, passe unique")
        }
        val path = PipelinePlan.choose(cfg, compareShown, colorOk)
        if (path == PipelinePath.TWO_PASS) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, colorFbo.fboId)
            GLES30.glViewport(0, 0, colorFbo.width, colorFbo.height)
            gpuBegin(GpuPass.SOURCE)
            drawEnhance(cfg, useLut, up.tex, up.width, up.height, sw, sh, rect, up.finalMode, up.useRcas, passMode = 1)
            gpuEnd()
        }

        // ---- Passe finale : enhance.frag -> écran (écran partagé FEAT-022 : gauche sans Anime4K, droite avec) ----
        gpuBegin(GpuPass.SCREEN)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glViewport(rect.left, glBottom, rect.width(), rect.height())

        if (compareShown) {
            val half = rect.width() / 2
            GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
            GLES30.glScissor(rect.left, glBottom, half, rect.height())
            drawEnhance(cfg, useLut, preprocessFbo.texId, sw, sh, sw, sh, rect, upscaleMode = 2, useRcas = 0)
            GLES30.glScissor(rect.left + half, glBottom, rect.width() - half, rect.height())
            drawEnhance(cfg, useLut, up.tex, up.width, up.height, sw, sh, rect, up.finalMode, up.useRcas)
            // Trait de séparation (2 px, blanc atténué)
            GLES30.glScissor(rect.left + half - 1, glBottom, 2, rect.height())
            GLES30.glClearColor(0.85f, 0.85f, 0.85f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        } else if (path == PipelinePath.TWO_PASS) {
            drawEnhance(cfg, useLut, colorFbo.texId, up.width, up.height, sw, sh, rect, up.finalMode, up.useRcas, passMode = 2)
        } else {
            drawEnhance(cfg, useLut, up.tex, up.width, up.height, sw, sh, rect, up.finalMode, up.useRcas)
        }
        gpuEnd()

        return Drawn(newFrame, cfg, up.chain)
    }

    private fun gpuBegin(pass: GpuPass) { if (gpuTiming) gpuTimings?.begin(pass) }
    private fun gpuEnd() { if (gpuTiming) gpuTimings?.end() }

    private class UpscaleResult(
        val tex: Int,
        val width: Int,
        val height: Int,
        val finalMode: Int,
        val useRcas: Int,
        /** Chaîne Anime4K réellement utilisée (null : FSR ou upscaling simple ; NONE : repli FEAT-025 sans Anime4K). */
        val chain: Anime4kChain?,
    )

    /** Passe 2 : FSR EASU ou chaîne Anime4K avec repli (FEAT-022) ; sinon l'image prétraitée telle quelle. */
    private fun runUpscale(cfg: VideoFilterConfig, sw: Int, sh: Int, rect: Rect): UpscaleResult {
        val simpleMode = when (cfg.upscaleMode) {
            UpscaleMode.BILINEAR, UpscaleMode.FSR -> 0  // FSR : repli bilinéaire si le FBO B échoue
            UpscaleMode.BICUBIC -> 1
            else -> 2                                   // Bicubic AR (et Anime4K sur l'image ×2)
        }
        val plain = UpscaleResult(preprocessFbo.texId, sw, sh, simpleMode, 0, null)

        if (cfg.upscaleMode == UpscaleMode.FSR) {
            if (fsrEasuProgram == 0 || !upscaleFbo.ensureSize(rect.width(), rect.height())) return plain
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, upscaleFbo.fboId)
            GLES30.glViewport(0, 0, upscaleFbo.width, upscaleFbo.height)
            GLES30.glUseProgram(fsrEasuProgram)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, preprocessFbo.texId)
            GLES30.glUniform1i(fsrInputTexLoc, 0)
            GLES30.glUniform2f(fsrSourceSizeLoc, sw.toFloat(), sh.toFloat())
            drawQuad()
            return UpscaleResult(upscaleFbo.texId, upscaleFbo.width, upscaleFbo.height, 0, 1, null)
        }

        val requested = GpuTier.initialChain(cfg.upscaleMode, glRendererName) ?: return plain
        // FEAT-025 S2/S3 : au premier passage d'un mode, plafond de départ = chaîne mémorisée (Auto) ou demandée
        val key = Anime4kStartPolicy.key(glRendererName, cfg.upscaleMode)
        if (key != governorKey) {
            val remembered = chainMemory.load(key)
            governor.start(Anime4kStartPolicy.startCap(cfg.upscaleMode, requested, remembered))
            governorKey = key
            if (remembered != null && cfg.upscaleMode == UpscaleMode.ANIME4K_AUTO) {
                diag(Log.INFO, "Anime4K plafond mémorisé=${remembered.logName} (${cfg.upscaleMode.name})")
            }
        }
        var chain: Anime4kChain? = governor.effective(requested)
        while (chain != null) {
            val ok = when (chain) {
                Anime4kChain.RESTORE_CNN -> runAnime4kRestore(sw, sh) && runAnime4kCnnX2(sw, sh, restoreFbo.texId)
                Anime4kChain.RESTORE -> runAnime4kRestore(sw, sh)
                Anime4kChain.CNN -> runAnime4kCnnX2(sw, sh, preprocessFbo.texId)
                Anime4kChain.LIGHT -> runAnime4kLight(sw, sh)
                Anime4kChain.NONE -> true
            }
            if (ok) break
            diag(Log.WARN, "Anime4K ${chain.logName} indisponible (shader ou FBO RGBA16F), repli")
            chain = governor.markFailed(chain)
        }
        if (chain != lastLoggedChain) {
            diag(Log.INFO, "Anime4K chaîne active=${chain?.logName ?: "aucune (Bicubic AR)"} (demandée=${requested.logName})")
            lastLoggedChain = chain
        }
        if (chain == null) return plain
        if (chain == Anime4kChain.NONE) return UpscaleResult(plain.tex, sw, sh, 2, 0, chain)
        // Restore seul (FEAT-022b) : image restaurée à la résolution source, agrandie par la passe finale (Bicubic AR)
        if (chain == Anime4kChain.RESTORE) return UpscaleResult(restoreFbo.texId, sw, sh, 2, 0, chain)
        return UpscaleResult(upscaleFbo.texId, upscaleFbo.width, upscaleFbo.height, 2, 0, chain)
    }

    /** Anime4K léger ×2 (une passe RGBA8) -> upscaleFbo. */
    private fun runAnime4kLight(sw: Int, sh: Int): Boolean {
        if (anime4kProgram == 0 || !upscaleFbo.ensureSize(sw * 2, sh * 2)) return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, upscaleFbo.fboId)
        GLES30.glViewport(0, 0, upscaleFbo.width, upscaleFbo.height)
        GLES30.glUseProgram(anime4kProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, preprocessFbo.texId)
        GLES30.glUniform1i(a4kInputTexLoc, 0)
        GLES30.glUniform2f(a4kSourceSizeLoc, sw.toFloat(), sh.toFloat())
        drawQuad()
        return true
    }

    /** Passe finale enhance.frag (le viewport et le scissor sont déjà réglés par l'appelant). */
    private fun drawEnhance(
        cfg: VideoFilterConfig, useLut: Int, inputTex: Int, inputW: Int, inputH: Int,
        sw: Int, sh: Int, rect: Rect, upscaleMode: Int, useRcas: Int, passMode: Int = 0,
    ) {
        GLES30.glUseProgram(enhanceProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTex)
        GLES30.glUniform1i(enhInputTexLoc, 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lutTextureId)
        GLES30.glUniform1i(enhColorLutLoc, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        GLES30.glUniform2f(enhInputSizeLoc, inputW.toFloat(), inputH.toFloat())
        GLES30.glUniform2f(enhSourceSizeLoc, sw.toFloat(), sh.toFloat())
        GLES30.glUniform2f(enhViewportSizeLoc, rect.width().toFloat(), rect.height().toFloat())
        GLES30.glUniform1i(enhUpscaleModeLoc, upscaleMode)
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
        if (enhPassModeLoc >= 0) GLES30.glUniform1i(enhPassModeLoc, passMode)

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
        if (ptTexMatrixLoc >= 0) GLES30.glUniformMatrix4fv(ptTexMatrixLoc, 1, false, drawTexMatrix, 0)
        drawQuad()
    }

    /**
     * FEAT-029b : profil Léger en deux passes légères. Source : OES → FBO de prétraitement à la définition du DVD
     * (light.frag, sans dithering). Écran : FBO → écran, une lecture bilinéaire par pixel + dithering (light_screen.frag).
     */
    private fun drawLight(cfg: VideoFilterConfig, rect: Rect, glBottom: Int, sw: Int, sh: Int) {
        val p = lightParams?.takeIf { lightParamsCfg === cfg }
            ?: LightPassParams.from(cfg).also { lightParams = it; lightParamsCfg = cfg }
        p.texMatrixInto(drawTexMatrix, lightTexMatrix)
        gpuBegin(GpuPass.SOURCE)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, preprocessFbo.fboId)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(lightProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(lightTexLoc, 0)
        if (lightTexMatrixLoc >= 0) GLES30.glUniformMatrix4fv(lightTexMatrixLoc, 1, false, lightTexMatrix, 0)
        GLES30.glUniform2f(lightTexelStepLoc, 1f / sw, 1f / sh)
        GLES30.glUniform1f(lightSharpenLoc, p.sharpen)
        GLES30.glUniform1i(lightUseColorLoc, if (p.useColor) 1 else 0)
        GLES30.glUniform3f(lightColorGainLoc, p.redGain, p.greenGain, p.blueGain)
        GLES30.glUniform1f(lightBlackLiftLoc, p.blackLift)
        GLES30.glUniform1f(lightGammaLoc, p.gamma)
        GLES30.glUniform1f(lightSaturationLoc, p.saturation)
        GLES30.glUniform1i(lightUseGamutLoc, if (p.useGamut) 1 else 0)
        if (lightGamutMatrixLoc >= 0) {
            GLES30.glUniformMatrix3fv(lightGamutMatrixLoc, 1, false, p.gamutMatrix, 0)
        }
        GLES30.glUniform1f(lightDitherLoc, 0f)   // dithering à la définition de l'écran (passe suivante)
        drawQuad()
        gpuEnd()

        gpuBegin(GpuPass.SCREEN)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, viewWidth, viewHeight)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glViewport(rect.left, glBottom, rect.width(), rect.height())
        GLES30.glUseProgram(lightScreenProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, preprocessFbo.texId)
        GLES30.glUniform1i(lightScreenTexLoc, 0)
        GLES30.glUniform1f(lightScreenDitherLoc, p.dither)
        drawQuad()
        gpuEnd()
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

    /**
     * Compile paresseusement les 9 shaders Anime4K v3.2 CNN ×2 (M) la première fois que le mode CNN est actif.
     * En cas d'échec (ou si les FBO RGBA16F ne sont pas supportés), bascule définitivement sur Anime4K léger ×2.
     */
    private fun ensureAnime4kCnnInitialized(): Boolean {
        if (cnnFailed) return false
        if (cnnInitialized) return true

        val singleUniforms = arrayOf(
            "u_MAIN", "u_conv2d_tf", "u_conv2d_1_tf", "u_conv2d_2_tf",
            "u_conv2d_3_tf", "u_conv2d_4_tf", "u_conv2d_5_tf",
        )
        val pass7Uniforms = arrayOf(
            "u_conv2d_tf", "u_conv2d_1_tf", "u_conv2d_2_tf", "u_conv2d_3_tf",
            "u_conv2d_4_tf", "u_conv2d_5_tf", "u_conv2d_6_tf",
        )

        for (i in 0 until 9) {
            val prog = buildProgram(VERTEX_SHADER_2D, loadShaderAsset("shaders/anime4k_cnn/pass$i.frag"))
            if (prog == 0) {
                diag(Log.WARN, "Anime4K CNN pass$i introuvable/invalide, repli sur Anime4K léger ×2")
                releaseAnime4kCnn()
                cnnFailed = true
                return false
            }
            cnnPrograms[i] = prog
            cnnSourceSizeLocs[i] = GLES30.glGetUniformLocation(prog, "uSourceSize")
            if (i < 7) {
                cnnSingleTexLocs[i] = GLES30.glGetUniformLocation(prog, singleUniforms[i])
            } else if (i == 7) {
                for (j in 0 until 7) {
                    cnnPass7TexLocs[j] = GLES30.glGetUniformLocation(prog, pass7Uniforms[j])
                }
            } else {
                cnnPass8MainLoc = GLES30.glGetUniformLocation(prog, "u_MAIN")
                cnnPass8LastLoc = GLES30.glGetUniformLocation(prog, "u_conv2d_last_tf")
            }
        }
        cnnInitialized = true
        diag(Log.INFO, "Anime4K v3.2 CNN ×2 (M) initialisé (9 passes)")
        return true
    }

    /**
     * Exécute le réseau Anime4K v3.2 CNN ×2 (M) :
     * - Passes 0..6 : 7 convolutions 3×3 en RGBA16F à résolution source (ex. 720×480)
     * - Passe 7 : convolution 1×1 combinant les 7 couches vers conv2d_last_tf (RGBA16F)
     * - Passe 8 : Depth-to-Space (sub-pixel ×2) vers upscaleFbo (ex. 1440×960 RGBA8)
     */
    private fun runAnime4kCnnX2(sw: Int, sh: Int, inputTexId: Int): Boolean {
        if (!ensureAnime4kCnnInitialized()) return false
        if (!ensureCnnFbos(sw, sh)) {
            releaseAnime4kCnn()
            cnnFailed = true
            return false
        }
        if (!upscaleFbo.ensureSize(sw * 2, sh * 2, floatingPoint = false)) return false

        val swf = sw.toFloat()
        val shf = sh.toFloat()

        // Passes 0..6 : 3×3 conv séquentielles à résolution 1×
        for (i in 0 until 7) {
            val inputTex = if (i == 0) inputTexId else cnnFbos[i - 1].texId
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, cnnFbos[i].fboId)
            GLES30.glViewport(0, 0, sw, sh)
            GLES30.glUseProgram(cnnPrograms[i])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTex)
            GLES30.glUniform1i(cnnSingleTexLocs[i], 0)
            GLES30.glUniform2f(cnnSourceSizeLocs[i], swf, shf)
            drawQuad()
        }

        // Passe 7 : 1×1 conv sur les 7 couches (GL_TEXTURE0..6) -> cnnFbos[7] (conv2d_last_tf)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, cnnFbos[7].fboId)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(cnnPrograms[7])
        for (j in 0 until 7) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + j)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cnnFbos[j].texId)
            GLES30.glUniform1i(cnnPass7TexLocs[j], j)
        }
        GLES30.glUniform2f(cnnSourceSizeLocs[7], swf, shf)
        drawQuad()

        // Passe 8 : Depth-to-Space -> upscaleFbo à résolution 2× (ex. 1440×960)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, upscaleFbo.fboId)
        GLES30.glViewport(0, 0, upscaleFbo.width, upscaleFbo.height)
        GLES30.glUseProgram(cnnPrograms[8])
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTexId)
        GLES30.glUniform1i(cnnPass8MainLoc, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cnnFbos[7].texId)
        GLES30.glUniform1i(cnnPass8LastLoc, 1)
        GLES30.glUniform2f(cnnSourceSizeLocs[8], swf, shf)
        drawQuad()

        return true
    }

    /** 8 FBO RGBA16F à la résolution source, partagés par le CNN ×2 et le Restore CNN (passes séquentielles). */
    private fun ensureCnnFbos(sw: Int, sh: Int): Boolean {
        for (i in 0 until 8) {
            if (!cnnFbos[i].ensureSize(sw, sh, floatingPoint = true)) {
                diag(Log.WARN, "FBO RGBA16F non supporté sur ce GPU")
                return false
            }
        }
        return true
    }

    /** FEAT-022 : compile paresseusement les 8 passes Anime4K v4.0 Restore CNN (M). */
    private fun ensureAnime4kRestoreInitialized(): Boolean {
        if (restoreFailed) return false
        if (restoreInitialized) return true
        val singleUniforms = arrayOf(
            "u_MAIN", "u_conv2d_tf", "u_conv2d_1_tf", "u_conv2d_2_tf",
            "u_conv2d_3_tf", "u_conv2d_4_tf", "u_conv2d_5_tf",
        )
        val pass7Uniforms = arrayOf(
            "u_MAIN", "u_conv2d_tf", "u_conv2d_1_tf", "u_conv2d_2_tf", "u_conv2d_3_tf",
            "u_conv2d_4_tf", "u_conv2d_5_tf", "u_conv2d_6_tf",
        )
        for (i in 0 until 8) {
            val prog = buildProgram(VERTEX_SHADER_2D, loadShaderAsset("shaders/anime4k_restore_cnn/pass$i.frag"))
            if (prog == 0) {
                diag(Log.WARN, "Anime4K Restore pass$i introuvable/invalide")
                releaseAnime4kRestore()
                restoreFailed = true
                return false
            }
            restorePrograms[i] = prog
            restoreSourceSizeLocs[i] = GLES30.glGetUniformLocation(prog, "uSourceSize")
            if (i < 7) {
                restoreSingleTexLocs[i] = GLES30.glGetUniformLocation(prog, singleUniforms[i])
            } else {
                for (j in 0 until 8) restorePass7TexLocs[j] = GLES30.glGetUniformLocation(prog, pass7Uniforms[j])
            }
        }
        restoreInitialized = true
        diag(Log.INFO, "Anime4K v4.0 Restore CNN (M) initialisé (8 passes)")
        return true
    }

    /**
     * FEAT-022 : Anime4K v4.0 Restore CNN (M) à la résolution source :
     * - Passes 0..6 : convolutions 3×3 RGBA16F (FBO du CNN réutilisés)
     * - Passe 7 : convolution 1×1 sur les 7 couches + résidu ajouté à l'image prétraitée -> restoreFbo (RGBA8)
     */
    private fun runAnime4kRestore(sw: Int, sh: Int): Boolean {
        if (!ensureAnime4kRestoreInitialized()) return false
        if (!ensureCnnFbos(sw, sh) || !restoreFbo.ensureSize(sw, sh, floatingPoint = false)) {
            releaseAnime4kRestore()
            restoreFailed = true
            return false
        }
        val swf = sw.toFloat()
        val shf = sh.toFloat()
        for (i in 0 until 7) {
            val inputTex = if (i == 0) preprocessFbo.texId else cnnFbos[i - 1].texId
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, cnnFbos[i].fboId)
            GLES30.glViewport(0, 0, sw, sh)
            GLES30.glUseProgram(restorePrograms[i])
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTex)
            GLES30.glUniform1i(restoreSingleTexLocs[i], 0)
            GLES30.glUniform2f(restoreSourceSizeLocs[i], swf, shf)
            drawQuad()
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, restoreFbo.fboId)
        GLES30.glViewport(0, 0, sw, sh)
        GLES30.glUseProgram(restorePrograms[7])
        for (j in 0 until 8) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + j)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (j == 0) preprocessFbo.texId else cnnFbos[j - 1].texId)
            GLES30.glUniform1i(restorePass7TexLocs[j], j)
        }
        GLES30.glUniform2f(restoreSourceSizeLocs[7], swf, shf)
        drawQuad()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return true
    }

    private fun releaseAnime4kRestore() {
        for (i in restorePrograms.indices) {
            if (restorePrograms[i] != 0) {
                GLES30.glDeleteProgram(restorePrograms[i])
                restorePrograms[i] = 0
            }
        }
        restoreFbo.release()
        restoreInitialized = false
    }

    private fun releaseAnime4kCnn() {
        for (i in cnnPrograms.indices) {
            if (cnnPrograms[i] != 0) {
                GLES30.glDeleteProgram(cnnPrograms[i])
                cnnPrograms[i] = 0
            }
        }
        cnnFbos.forEach { it.release() }
        cnnInitialized = false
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
        cadence.onArrival(System.nanoTime() / 1e6)
        frameAvailable.set(true)
        onFrameAvailableCallback?.invoke()
    }

    fun release() {
        renderReport.flush()?.let { diag(Log.INFO, RenderReport.format(it)) }
        governor.flushReport()?.let { diag(Log.INFO, Anime4kGovernor.formatReport(it)) }
        cadence.reset()
        surface?.release()
        surface = null
        surfaceTexture?.release()
        surfaceTexture = null
        preprocessFbo.release()
        upscaleFbo.release()
        colorFbo.release()
        colorPassWarned = false
        filterGovernor.reset()
        gpuTimings?.release()
        gpuTimings = null
        gpuTiming = false
        releaseAnime4kCnn()
        releaseAnime4kRestore()
        cnnFailed = false
        restoreFailed = false
        listOf(passthroughProgram, lightProgram, lightScreenProgram, preprocessProgram, fsrEasuProgram, anime4kProgram, enhanceProgram).forEach {
            if (it != 0) GLES30.glDeleteProgram(it)
        }
        passthroughProgram = 0
        lightProgram = 0
        lightScreenProgram = 0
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
        diag(Log.ERROR, "Asset shader $path illisible", e)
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
            diag(Log.ERROR, "Link shader échoué : ${GLES30.glGetProgramInfoLog(program)}")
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
            diag(Log.ERROR, "Compilation shader échouée : ${GLES30.glGetShaderInfoLog(shader)}")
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
