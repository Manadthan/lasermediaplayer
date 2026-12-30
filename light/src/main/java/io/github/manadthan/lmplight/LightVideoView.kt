package io.github.manadthan.lmplight

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.video.VideoDecoderOutputBufferRenderer
import io.github.manadthan.lmplight.core.Anime90sFilterParams
import io.github.manadthan.lmplight.core.AspectMode
import io.github.manadthan.lmplight.core.DeinterlaceAction
import io.github.manadthan.lmplight.core.DeinterlaceRule
import io.github.manadthan.lmplight.core.DisplayCadence
import io.github.manadthan.lmplight.core.FieldChooser
import io.github.manadthan.lmplight.core.FieldHistory
import io.github.manadthan.lmplight.core.FilmFilterParams
import io.github.manadthan.lmplight.core.FrameFlagMap
import io.github.manadthan.lmplight.core.FrameTrace
import io.github.manadthan.lmplight.core.GrainHistory
import io.github.manadthan.lmplight.core.GrainStep
import io.github.manadthan.lmplight.core.HitchLog
import io.github.manadthan.lmplight.core.GpuPass
import io.github.manadthan.lmplight.core.GpuPassTimings
import io.github.manadthan.lmplight.core.Anime4kLevel
import io.github.manadthan.lmplight.core.CadenceReport
import io.github.manadthan.lmplight.core.ImageProfile
import io.github.manadthan.lmplight.core.LightFilterParams
import io.github.manadthan.lmplight.core.LightSmpteCrop
import io.github.manadthan.lmplight.core.NextImage
import io.github.manadthan.lmplight.core.RenderGeometry
import io.github.manadthan.lmplight.core.RenderGovernor
import io.github.manadthan.lmplight.core.RenderPipelineChoice
import io.github.manadthan.lmplight.core.VsyncScheduler
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * FEAT-030e — vue GLES 3.0 du décodeur MPEG-2 intégré de LMP Light : remplace `VideoDecoderGLSurfaceView` de Media3
 * pour appliquer en GPU (sans copie CPU) :
 * - proportions SMPTE (S1, Q1 : 708 colonnes en 4:3 = `SmpteCrop` de Plus) ou brutes ;
 * - désentrelacement adaptatif au mouvement sur les seules images entrelacées (S2 / S3 / S5, drapeaux MPEG-2 via
 *   [flags]) ;
 * - FEAT-045 S3 : trame gardée choisie pour que le décor avance régulièrement ([fields]) ;
 * - profil Puriste (1 passe directe) ou Léger (S4 : FBO à la définition du DVD + `light.frag` + `light_screen.frag`,
 *   identiques à FEAT-029b de Plus), avec retour automatique à Puriste si > 2 % de retard sur 25 s (Q4) ;
 * - journal `Rendu bilan` toutes les ~25 s (S6, lu par `./lab.sh rp6-report`) ; FEAT-044 : temps GPU par passe, images
 *   remplacées, et `Affichage bilan` (régularité d'affichage) ;
 * - FEAT-064 : images marquées entrelacées mais d'un seul instant affichées entières ([FieldChooser.wholeFrames]) ;
 * - FEAT-065 : disque mou dans le sens vertical accentué dans ce sens en `Anime 90s` ([FieldChooser.softEdges]) ;
 * - FEAT-046 : grain des images progressives réduit dans le temps en `Anime 90s` ([GrainHistory]) ;
 * - FEAT-099 : une image est dessinée quand la suivante est arrivée ([NextImage]) ; elle dit quelles trames et quel grain compléter ;
 * - FEAT-100 : blocs et bruit de compression nettoyés selon le quantificateur du disque, tramage de la passe 2×, budget de repli du format ;
 * - FEAT-101 : grain « Fort » en `Anime 90s` ; FEAT-102 : profil `Anime4K` ([Anime4kChain]), derrière `Anime 90s` le temps de le préparer ;
 * - FEAT-106 : profil `Film / série` (netteté à la définition du DVD, FSR 2×, netteté bornée), préparé au premier usage ;
 * - FEAT-045b : chaque image est demandée à l'écran pour son rafraîchissement visé ([VsyncScheduler]).
 */
@UnstableApi
class LightVideoView(
    context: Context,
    initialProfile: ImageProfile,
    aspectMode: AspectMode,
    anime4kLevel: Anime4kLevel = Anime4kLevel.MEDIUM,
    strongGrain: Boolean = false,
    autoFallback: Boolean = true,
    @Volatile var flags: FrameFlagMap = FrameFlagMap(),
    private val diagLowBudget: Boolean = false,
    private val pacedDisplay: Boolean = true,
    private val displayAspect: Float = 4f / 3f,
    private val onFallback: (String) -> Unit = {},
) : GLSurfaceView(context), VideoDecoderOutputBufferRenderer {

    @Volatile private var aspectMode: AspectMode = aspectMode
    private val main = Handler(Looper.getMainLooper())
    /** Image reçue du décodeur ; [targetNs] : rafraîchissement visé (0 : aucun), [paced] : à demander pour cette heure. */
    private class Frame(val buffer: VideoDecoderOutputBuffer, val targetNs: Long, val paced: Boolean) {
        val handedNs = System.nanoTime()
        private var reading = false
        private var dropped = false

        /** FEAT-099 — lit l'image encore en attente ; écartée entre-temps par le lecteur, elle n'est rendue au décodeur qu'après. */
        fun read(copy: () -> Unit) {
            synchronized(this) { if (dropped) return; reading = true }
            try { copy() } finally { synchronized(this) { reading = false; if (dropped) buffer.release() } }
        }

        @Synchronized fun release() { if (dropped) return; dropped = true; if (!reading) buffer.release() }
    }
    /** Images pas encore dessinées : une seule sans calage, [MAX_PENDING] au plus avec. */
    private val pending = ArrayDeque<Frame>()
    private val governor = RenderGovernor(
        initialProfile = initialProfile,
        aspectMode = aspectMode,
        budgetMs = if (diagLowBudget) RenderGovernor.DIAGNOSTIC_LOW_BUDGET_MS else RenderGovernor.DEFAULT_BUDGET_MS,
        level = anime4kLevel,
        strongGrain = strongGrain,
    ).also { it.autoFallback = autoFallback }
    private val renderer = Renderer()

    // FEAT-044 S8 — régularité d'affichage ; grille de rafraîchissement relevée ~1 fois par seconde de lecture
    private val cadence = DisplayCadence()
    @Volatile private var lastVsyncAskMs = 0L
    private val vsyncCallback = Choreographer.FrameCallback { cadence.onVsync(it); scheduler.onVsync(it) }

    // FEAT-045b — image calée sur l'écran
    private val scheduler = VsyncScheduler()
    @Volatile private var presentationFailed = false
    /** Mesures d'affichage à ignorer : celles des images d'avant la dernière coupure. */
    @Volatile private var displayEpoch = 0
    private var plannedNs = 0L
    @Volatile var speed = 1f; private set
    /** Le calage est actif : images à remettre en avance. Faux tant que l'heure de l'écran est inconnue (S4). */
    val paced: Boolean get() = pacedDisplay && !presentationFailed && scheduler.ready
    /** La prochaine image reçue suit une coupure : celle qu'elle écrase n'est pas une image perdue. */
    @Volatile private var skipReplaced = true

    /** FEAT-045 S3 — trame à garder ; null : toujours la trame haute. */
    @Volatile var fields: FieldChooser? = null

    /** Décalage de période Media3 (µs) pour retrouver les drapeaux dans [flags]. */
    @Volatile var streamOffsetUs: Long = 0L

    val activeProfile: ImageProfile get() = governor.profile
    val activeAspectMode: AspectMode get() = aspectMode
    val activeLevel: Anime4kLevel get() = governor.level
    val activeStrongGrain: Boolean get() = governor.strongGrain
    /** FEAT-103 S2 — faux : le filtre choisi reste, même trop lent. */
    var autoFallback: Boolean
        get() = governor.autoFallback
        set(v) { governor.autoFallback = v }
    /** FEAT-103 — filtre en préparation : les images manquées pendant ce temps ne le jugent pas. */
    @Volatile private var filterPreparing = false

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

    /** FEAT-102 S3 / FEAT-101 S2 — niveau d'Anime4K et force du grain, à chaud. */
    fun setAnime4kLevel(level: Anime4kLevel) { governor.setLevel(level); requestRender() }
    fun setStrongGrain(strong: Boolean) { governor.setStrongGrain(strong); requestRender() }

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

    /** Appelé sur le thread GL dès qu'une image décodée vient d'être rendue, avec son instant (µs, axe de lecture). */
    @Volatile var onFrameRendered: ((Long) -> Unit)? = null

    override fun setOutputBuffer(outputBuffer: VideoDecoderOutputBuffer) {
        val target = plannedNs
        plannedNs = 0L
        val frame = Frame(outputBuffer, target, target != 0L && paced)
        val old = synchronized(pending) {
            val max = if (frame.paced) MAX_PENDING else 1
            val dropped = ArrayList<Frame>()
            while (pending.size >= max) dropped += pending.removeFirst()
            pending.addLast(frame)
            dropped
        }
        old.forEach { it.release() }
        governor.recordReceived(replacedPrevious = old.isNotEmpty() && !skipReplaced, preparing = filterPreparing)
        skipReplaced = false
        if (headReady()) requestRender()
        // Seule en attente : dessinée quand la suivante arrive, au plus tard à l'heure d'avant FEAT-099 (fin, pause, décodeur en retard)
        if (frame.paced) main.postDelayed({ if (headReady()) requestRender() },
            ((NextImage.deadlineNs(target) - System.nanoTime()) / 1_000_000 + 1).coerceAtLeast(0L))
    }

    private fun headReady(): Boolean = synchronized(pending) {
        val head = pending.firstOrNull() ?: return false
        NextImage.ready(pending.size, head.paced, head.targetNs, System.nanoTime())
    }

    /**
     * FEAT-045b S1 — rafraîchissement visé (`System.nanoTime`) par l'image [ptsUs] remise juste après à [setOutputBuffer] ;
     * [positionUs] : position du son maintenant, null hors lecture. Null : affichée dès que prête (1re image, S3, S4).
     */
    fun plan(ptsUs: Long, positionUs: Long?, nowNs: Long): Long? {
        val target = positionUs?.let { scheduler.plan(ptsUs, it, nowNs) }
        plannedNs = target ?: 0L
        return target.takeIf { paced }
    }

    /**
     * FEAT-044 S5 / S8 — pause, reprise, saut ou changement de piste : ni image remplacée, ni intervalle compté.
     * [dropPending] : saut, les images d'avant pas encore dessinées ne le seront pas (FEAT-045b S3).
     */
    fun markDiscontinuity(dropPending: Boolean = false) {
        skipReplaced = true
        displayEpoch++
        cadence.discontinuity()
        scheduler.discontinuity()
        if (dropPending) {
            releasePending()
            renderer.grain.onSeek()
        }
    }

    private fun releasePending() {
        val old = synchronized(pending) { pending.toList().also { pending.clear() } }
        old.forEach { it.release() }
    }

    /** FEAT-044 S8 — vitesse de lecture (la fenêtre de régularité en cours est abandonnée si elle change). */
    fun setPlaybackSpeed(factor: Float) {
        speed = factor
        cadence.setSpeed(factor.toDouble())
        scheduler.setSpeed(factor.toDouble())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        display?.refreshRate?.let { cadence.setRefreshRate(it.toDouble()); scheduler.setRefreshRate(it.toDouble()) }
        Choreographer.getInstance().postFrameCallback(vsyncCallback)      // heure de l'écran connue avant la 1re image
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(vsyncCallback)
        super.onDetachedFromWindow()
    }

    private fun askVsync() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastVsyncAskMs < VSYNC_REFRESH_MS) return
        lastVsyncAskMs = now
        main.post { if (isAttachedToWindow) Choreographer.getInstance().postFrameCallback(vsyncCallback) }
    }

    /** Écrit le dernier `Rendu bilan` partiel en fin de lecture. */
    fun flushReport() {
        governor.take(minFramesForFallback = Int.MAX_VALUE)?.let { LightLog.i(it.line) }
        cadence.take()?.let { LightLog.i(it.line) }
        fields?.take()?.let { LightLog.i(it) }
        renderer.takeComb()?.let { LightLog.i(it) }
        renderer.grain.take()?.let { LightLog.i(it) }
        releasePending()
    }

    private inner class Renderer : GLSurfaceView.Renderer {
        private var viewW = 0
        private var viewH = 0
        private var current: Frame? = null

        // FEAT-045b — heures visées des deux dernières images, et images dont l'heure d'affichage est attendue
        private var target1 = 0L
        private var target2 = 0L
        private inner class Shown(val id: Long, val trace: FrameTrace, val epoch: Int)
        private val shown = ArrayDeque<Shown>()
        // Origine des heures : une source d'Android n'est retenue qu'après avoir fait ses preuves ; d'ici là, estimation
        private var sources = ArrayDeque<Int>()
        private var trusted = false
        private var good = 0; private var pendingLost = 0; private var unknown = 0; private var refused = 0
        private val hitches = HitchLog()
        private var hitchEpoch = 0
        private var gpuMs = 0.0

        // FEAT-045 S1 / S2, FEAT-099 — trois jeux de textures à tour de rôle : l'image à l'écran, celle d'avant et la suivante
        private val yuvSets = Array(3) { IntArray(3) }
        private val setW = Array(3) { IntArray(3) }
        private val setH = Array(3) { IntArray(3) }
        private val grids = Array(3) { io.github.manadthan.lmplight.core.LumaGrid() }
        private var prevSet = 0
        private var shownSet = 1
        // FEAT-100 S1 — quantificateur de chaque macrobloc de l'image à l'écran ; absent : nettoyage uniforme
        private var quantTex = 0
        private var quantOk = false
        private var nextSet = 2
        private var uploaded: Frame? = null
        /** Image dont la copie est dans [nextSet]. */
        private var ahead: Frame? = null
        /** L'image suivante complète celle à l'écran ; décidé une fois, ne change pas si elle est redessinée (pause). */
        private var nextUsable = false
        /** Ses trames complètent aussi l'image entrelacée à l'écran. */
        private var nextFields = false
        private var keptFirst = true
        private var shownAction = DeinterlaceAction.NONE
        private val nextImage = NextImage()
        private val history = FieldHistory()
        /** L'image à l'écran peut être comparée à celle d'avant ; ne change pas si elle est redessinée (pause). */
        private var comparable = false

        // Carte de mouvement (un point par bloc de 8 × 8 pixels) et programme qui s'en sert
        private var motionProg = 0
        private var combProg = 0
        private var motionNextProg = 0
        private var nextProg = 0                                         // FEAT-099 : 0 = refusé, rendu sans l'image suivante
        @Volatile private var combOk = false
        private var motionTex = 0
        private var motionFbo = 0
        private var motionW = 0
        private var motionH = 0
        private inner class MotionUniforms(p: Int) {
            val mat = GLES30.glGetUniformLocation(p, "uTexMatrix")
            val size = GLES30.glGetUniformLocation(p, "uSourceSize")
            val luma = GLES30.glGetUniformLocation(p, "uTexY")
            val prev = GLES30.glGetUniformLocation(p, "uPrevY")
            val next = GLES30.glGetUniformLocation(p, "uNextY")
            val deinterlace = GLES30.glGetUniformLocation(p, "uDeinterlace")
        }
        private var uMotion: MotionUniforms? = null
        private var uMotionNext: MotionUniforms? = null

        // FEAT-046 — débruitage temporel : résultat de l'image à l'écran et de celle d'avant, en alternance (10 bits par couleur)
        val grain = GrainHistory()
        private var grainProg = 0
        private var grainNextProg = 0                                    // FEAT-099 S2 : 0 = refusé, grain réduit d'après l'image d'avant seule
        private var grainOk = false
        private val grainFbos = IntArray(2)
        private val grainTex = IntArray(2)
        private var grainW = 0
        private var grainH = 0
        private var grainShown = 0
        private inner class GrainUniforms(p: Int) {
            val mat = GLES30.glGetUniformLocation(p, "uTexMatrix")
            val tex = GLES30.glGetUniformLocation(p, "uTexture")
            val history = GLES30.glGetUniformLocation(p, "uHistory")
            val step = GLES30.glGetUniformLocation(p, "uTexelStep")
            val strength = GLES30.glGetUniformLocation(p, "uStrength")
            val next = IntArray(3) { GLES30.glGetUniformLocation(p, arrayOf("uNextY", "uNextU", "uNextV")[it]) }
            val color = GLES30.glGetUniformLocation(p, "uColorMatrix")
            val row = GLES30.glGetUniformLocation(p, "uNextRow")
            val chroma = GLES30.glGetUniformLocation(p, "uChromaShift")
            val ahead = GLES30.glGetUniformLocation(p, "uAhead")
        }
        private var uGrain: GrainUniforms? = null
        private var uGrainNext: GrainUniforms? = null

        private var yuvProg = 0
        private var lightProg = 0
        private var screenProg = 0
        private var animeSrcProg = 0
        private var animeWideProg = 0                                    // FEAT-064 : images entrelacées ; 0 = refusé, programme ordinaire
        private var animeVerticalProg = 0                                // FEAT-065 : disque mou verticalement ; 0 = refusé, sans accentuation
        private var animeUpProg = 0
        // FEAT-101 — grain « Fort » : compilés au premier usage ; null = pas encore, 0 = refusé
        private var strongProg: Int? = null
        private var strongVerticalProg: Int? = null
        private var uAStrong: SourceUniforms? = null
        private var uAStrongVertical: SourceUniforms? = null
        // FEAT-106 — « Film / série » : compilés au premier usage ; null = pas encore, 0 = refusé
        private inner class FilmUniforms(p: Int) {
            val mat = GLES30.glGetUniformLocation(p, "uTexMatrix")
            val tex = GLES30.glGetUniformLocation(p, "uTexture")
            val step = GLES30.glGetUniformLocation(p, "uTexelStep")
            val amount = GLES30.glGetUniformLocation(p, "uAmount")
            val radius = GLES30.glGetUniformLocation(p, "uRadius")
            val over = GLES30.glGetUniformLocation(p, "uOver")
            val useGamut = GLES30.glGetUniformLocation(p, "uUseGamut")
            val gamut = GLES30.glGetUniformLocation(p, "uGamutMatrix")
        }
        private var filmProg: Int? = null
        private var uFilm: FilmUniforms? = null
        private var fsrProg: Int? = null
        private var uFsrMat = -1; private var uFsrTex = -1; private var uFsrSize = -1
        private val anime4k = Anime4kChain(::loadAsset, { linkProgram(loadAsset("shaders/light_vertex.vert"), it) }) { drawQuad(quadFbo) }
        private var drawn = 0L
        private var lightOk = false
        private var animeOk = false

        // FBO 1× à la définition du DVD (alloués pour tout filtre autre que Puriste ; FEAT-094 S1 : RGB10_A2 avec repli RGBA8)
        private var fboW = 0
        private var fboH = 0
        private val fbos = IntArray(2)
        private val fboTex = IntArray(2)
        private var fbo10BitOk = true

        // FEAT-036 — FBO 2× (ex. 1440×960) alloué en Anime 90s, Anime4K et Film / série, libéré lors d'un repli
        private var fbo2xW = 0
        private var fbo2xH = 0
        private var fbo2x = 0
        private var fbo2xTex = 0
        // FEAT-106 — second FBO 2× : image agrandie de « Film / série » après sa netteté ; même taille que le premier
        private var film2x = 0
        private var film2xTex = 0

        // Uniforms yuv_render.frag, seul puis avec l'image d'avant
        private inner class YuvUniforms(p: Int) {
            val mat = GLES30.glGetUniformLocation(p, "uTexMatrix")
            val planes = IntArray(3) { GLES30.glGetUniformLocation(p, arrayOf("uTexY", "uTexU", "uTexV")[it]) }
            val prev = IntArray(3) { GLES30.glGetUniformLocation(p, arrayOf("uPrevY", "uPrevU", "uPrevV")[it]) }
            val next = IntArray(3) { GLES30.glGetUniformLocation(p, arrayOf("uNextY", "uNextU", "uNextV")[it]) }
            val first = GLES30.glGetUniformLocation(p, "uKeptFirst")
            val motion = GLES30.glGetUniformLocation(p, "uMotion")
            val color = GLES30.glGetUniformLocation(p, "uColorMatrix")
            val size = GLES30.glGetUniformLocation(p, "uSourceSize")
            val deinterlace = GLES30.glGetUniformLocation(p, "uDeinterlace")
        }
        private var uYuv: YuvUniforms? = null
        private var uComb: YuvUniforms? = null
        private var uNext: YuvUniforms? = null

        // Uniforms light.frag
        private var uLightMat = -1; private var uLightTex = -1; private var uLightStep = -1
        private var uLightSharpen = -1; private var uLightUseColor = -1; private var uLightGain = -1
        private var uLightBlack = -1; private var uLightGamma = -1; private var uLightSat = -1
        private var uLightUseGamut = -1; private var uLightGamut = -1; private var uLightDither = -1

        // Uniforms anime90s_source.frag
        private inner class SourceUniforms(p: Int) {
            val mat = GLES30.glGetUniformLocation(p, "uTexMatrix")
            val tex = GLES30.glGetUniformLocation(p, "uTexture")
            val size = GLES30.glGetUniformLocation(p, "uSourceSize")
            val step = GLES30.glGetUniformLocation(p, "uTexelStep")
            val deblock = GLES30.glGetUniformLocation(p, "uDeblockStrength")
            val deband = GLES30.glGetUniformLocation(p, "uDebandStrength")
            val chroma = GLES30.glGetUniformLocation(p, "uChromaSharpen")
            val useColor = GLES30.glGetUniformLocation(p, "uUseColor")
            val gain = GLES30.glGetUniformLocation(p, "uColorGain")
            val black = GLES30.glGetUniformLocation(p, "uBlackLift")
            val gamma = GLES30.glGetUniformLocation(p, "uGamma")
            val sat = GLES30.glGetUniformLocation(p, "uSaturation")
            val useGamut = GLES30.glGetUniformLocation(p, "uUseGamut")
            val gamut = GLES30.glGetUniformLocation(p, "uGamutMatrix")
            val bt709 = GLES30.glGetUniformLocation(p, "uBt709")
            val hasQuant = GLES30.glGetUniformLocation(p, "uHasQuant")
            val quant = GLES30.glGetUniformLocation(p, "uQuant")
            val quantRow = GLES30.glGetUniformLocation(p, "uQuantRow")
            val vertical = GLES30.glGetUniformLocation(p, "uVertical")
        }
        private var uAVertical: SourceUniforms? = null
        private var uASrc: SourceUniforms? = null
        private var uAWide: SourceUniforms? = null

        // Uniforms anime90s_upscale2x.frag
        private var uAUpMat = -1; private var uAUpTex = -1; private var uAUpSize = -1

        // Uniforms light_screen.frag
        private var uScreenMat = -1; private var uScreenTex = -1

        // FEAT-044 S5 — temps GPU par passe (null : extension absente)
        private var gpu: GpuPassTimings? = null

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
            if (yuvProg != 0) uYuv = YuvUniforms(yuvProg)
            motionProg = linkProgram(vert, loadAsset("shaders/yuv_motion.frag"))
            combProg = linkProgram(vert, withDefine(loadAsset("shaders/yuv_render.frag"), "HISTORY"))
            combOk = motionProg != 0 && combProg != 0
            if (combOk) {
                uComb = YuvUniforms(combProg)
                uMotion = MotionUniforms(motionProg)
                motionNextProg = linkProgram(vert, withDefine(loadAsset("shaders/yuv_motion.frag"), "NEXT"))
                nextProg = if (motionNextProg == 0) 0 else
                    linkProgram(vert, withDefine(withDefine(loadAsset("shaders/yuv_render.frag"), "NEXT"), "HISTORY"))
                if (nextProg != 0) { uNext = YuvUniforms(nextProg); uMotionNext = MotionUniforms(motionNextProg) }
                else LightLog.w("Image suivante : shader refusé, zones fixes d'après l'image d'avant seule")
            } else LightLog.w("Zones fixes : shader refusé, images entrelacées reconstruites depuis une seule trame")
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
            animeWideProg = linkProgram(vert, withDefine(loadAsset("shaders/anime90s_source.frag"), "WIDE"))
            if (animeWideProg != 0) uAWide = SourceUniforms(animeWideProg)
            else LightLog.w("Grain : shader des images entrelacées refusé, lissage ordinaire")
            animeVerticalProg = linkProgram(vert, withDefine(loadAsset("shaders/anime90s_source.frag"), "VERTICAL"))
            if (animeVerticalProg != 0) uAVertical = SourceUniforms(animeVerticalProg)
            else LightLog.w("Piqué : shader refusé, Anime 90s sans accentuation verticale")
            animeUpProg = linkProgram(vert, loadAsset("shaders/anime90s_upscale2x.frag"))
            animeOk = animeSrcProg != 0 && animeUpProg != 0 && screenProg != 0
            if (animeOk) {
                uASrc = SourceUniforms(animeSrcProg)
                uAUpMat = GLES30.glGetUniformLocation(animeUpProg, "uTexMatrix")
                uAUpTex = GLES30.glGetUniformLocation(animeUpProg, "uTexture")
                uAUpSize = GLES30.glGetUniformLocation(animeUpProg, "uSourceSize")
                if (uScreenMat < 0) {
                    uScreenMat = GLES30.glGetUniformLocation(screenProg, "uTexMatrix")
                    uScreenTex = GLES30.glGetUniformLocation(screenProg, "uTexture")
                }
            }
            strongProg = null; strongVerticalProg = null; anime4k.forget()
            filmProg = null; fsrProg = null
            grainProg = linkProgram(vert, loadAsset("shaders/grain_temporal.frag"))
            grainOk = grainProg != 0
            if (grainOk) {
                uGrain = GrainUniforms(grainProg)
                grainNextProg = linkProgram(vert, withDefine(loadAsset("shaders/grain_temporal.frag"), "NEXT"))
                if (grainNextProg != 0) uGrainNext = GrainUniforms(grainNextProg)
                else LightLog.w("Grain : shader de l'image suivante refusé, image d'avant seule")
            } else LightLog.w("Grain : shader refusé, Film / série et Anime 90s sans débruitage temporel")
            for (set in yuvSets) GLES30.glGenTextures(3, set, 0)
            quantTex = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]; quantOk = false
            for (i in 0..9) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (i == 9) quantTex else yuvSets[i / 3][i % 3])
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            }
            for (i in 0..2) { setW[i].fill(0); setH[i].fill(0) }
            uploaded = null; ahead = null; nextUsable = false; comparable = false; history.reset()
            motionTex = 0; motionFbo = 0; motionW = 0; motionH = 0
            grainFbos.fill(0); grainTex.fill(0); grainW = 0; grainH = 0; grain.forget()
            fboW = 0; fboH = 0; fbos.fill(0); fboTex.fill(0); fbo10BitOk = true
            fbo2xW = 0; fbo2xH = 0; fbo2x = 0; fbo2xTex = 0; film2x = 0; film2xTex = 0
            // Contexte GL neuf : les anciennes requêtes ont disparu avec le précédent
            val timer = GlTimerQueries.supported(GLES30.glGetString(GLES30.GL_EXTENSIONS))
            gpu = if (timer) GpuPassTimings(GlTimerQueries()) else null
            governor.gpuSupported = timer
            if (!timer) LightLog.i("Temps GPU indisponible (${GlTimerQueries.EXTENSION} absente) : repli sur le temps de rendu seul")
            lastReportAt = SystemClock.elapsedRealtime()
            geometryLogged = false
        }

        fun markConfigChanged() {
            geometryLogged = false
            lastReportAt = SystemClock.elapsedRealtime()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            viewW = width; viewH = height
            shown.clear()
            val mask = if (Mpeg2Native.status.available) runCatching { Mpeg2Native.nativeDisplayInit() }.getOrDefault(0) else 0
            sources = ArrayDeque((0..2).filter { mask and (1 shl it) != 0 })
            trusted = false; clearTrial()
            setSuffix()
            LightLog.i("Affichage calé=${if (pacedDisplay) "oui" else "non"} heure_écran=${if (scheduler.ready) "connue" else "inconnue"} " +
                "heures_annoncées=${sources.joinToString("+") { SOURCE_NAMES[it] }.ifEmpty { "aucune" }}")
            geometryLogged = false
        }

        /** Nouvelle image à l'écran, et sa suivante [after] si elle est arrivée : copie, comparaisons, décisions. */
        private fun prepare(frame: Frame, after: Frame?, sw: Int, sh: Int) {
            val timeUs = frame.buffer.timeUs
            uploaded = frame
            if (!diagLowBudget) governor.setBudget(RenderGovernor.budgetFor(sh))
            val free = prevSet
            prevSet = shownSet
            if (ahead === frame) { shownSet = nextSet; nextSet = free }
            else { shownSet = free; copyFrame(frame, shownSet) }
            uploadQuant(frame.buffer, sw, sh)
            val following = after?.takeIf { it.paced && copyFrame(it, nextSet) }
            ahead = following
            val scan = flags.get(timeUs - streamOffsetUs)
            val grid = grids[shownSet]
            nextUsable = nextImage.follows(timeUs, grid, following?.buffer?.timeUs ?: 0L, following?.let { grids[nextSet] },
                sameScan = following != null && flags.get(following.buffer.timeUs - streamOffsetUs)?.progressiveFrame == scan?.progressiveFrame)
            fun decide(weave: () -> Boolean) = DeinterlaceRule.decide(scan,
                whole = { fields?.wholeFrames?.whole(timeUs) == true },
                weave = weave,
            ) { fields?.keepBottom(timeUs) == true }
            val zones = decide { false }
            val interlaced = zones != DeinterlaceAction.NONE
            val follows = history.onFrame(timeUs, interlaced, grid)
            comparable = follows && combOk && ensureMotion(sw, sh)
            nextFields = interlaced && comparable && nextUsable && nextProg != 0
            // S4 : l'image suivante connue, une image entière isolée est décidée zone par zone ; une suite d'images entières le reste
            shownAction = if (!interlaced) zones else decide { (if (nextFields) fields?.sameRun(timeUs) else fields?.sameDrawing(timeUs)) == true }
            nextFields = nextFields && !shownAction.isWeaveLuma
            keptFirst = (shownAction == DeinterlaceAction.TOP_FIELD) == (scan?.topFieldFirst != false)
            if (interlaced) nextImage.detail(grid, if (follows) grids[prevSet] else null, if (nextFields) grids[nextSet] else null)
            fields?.softEdges?.onImage(eligible = !interlaced)
            grain.onFrame(timeUs, !interlaced, grid)
        }

        private fun uploadQuant(buf: VideoDecoderOutputBuffer, sw: Int, sh: Int) {
            val cols = (sw + 15) / 16; val rows = (sh + 15) / 16
            val data = buf.supplementalData
            quantOk = data != null && data.limit() >= cols * rows
            if (data == null || !quantOk) return
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, quantTex)
            data.position(0)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, cols, rows, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, data)
        }

        /** Plans de [frame] copiés dans le jeu [set] avec leur grille ; faux si l'image n'est plus là. */
        private fun copyFrame(frame: Frame, set: Int): Boolean {
            var done = false
            frame.read {
                val planes = frame.buffer.yuvPlanes ?: return@read
                val strides = frame.buffer.yuvStrides ?: return@read
                val w = frame.buffer.width; val h = frame.buffer.height
                uploadYuv(set, w, h, planes, strides)
                planes[0].position(0)
                grids[set].sample(w, h, planes[0], strides[0])
                done = true
            }
            return done
        }

        override fun onDrawFrame(gl: GL10?) {
            // FEAT-099 : l'image en attente seule attend encore ; un dessin demandé pour autre chose refait celle à l'écran
            val (next, after) = synchronized(pending) { (if (headReady()) pending.removeFirst() else null) to pending.firstOrNull() }
            if (headReady()) requestRender()
            if (next != null) {
                current?.release()
                current = next
                if (next.paced) waitForSlot()
            }
            val frame = current ?: return
            val buf = frame.buffer
            if (buf.yuvPlanes == null || buf.yuvStrides == null) return
            if (yuvProg == 0 || viewW <= 0 || viewH <= 0) return

            gpu?.poll()?.forEach { governor.recordGpu(it.tag, it.passMs); gpuMs = it.totalMs }
            val epoch = governor.epoch
            val counts = governor.startDraw(newPicture = next != null)
            val cpu0 = Debug.threadCpuTimeNanos()
            val t0 = System.nanoTime()
            val sw = buf.width
            val sh = buf.height
            if (uploaded !== frame) prepare(frame, after, sw, sh)        // redessinée : textures et décisions déjà en place
            val action = shownAction
            val colorMat = if (buf.colorspace == VideoDecoderOutputBuffer.COLORSPACE_BT709) BT709 else BT601
            val crop = LightSmpteCrop.sideFraction(aspectMode == AspectMode.SMPTE, sw, sh, displayAspect)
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
            val rich = requested == ImageProfile.ANIME_90S || requested == ImageProfile.ANIME4K
            val film = requested == ImageProfile.FILM
            val filmOk = film && fbo1xOk && filmProgram() != 0
            val fsr = filmOk && governor.fullFilm && prepareFilmUpscale(sw, sh)
            val fbo2xOk = if (rich && animeOk && fbo1xOk) ensureFbo2x(sw * 2, sh * 2) else false
            if (!rich && !fsr && fbo2x != 0) releaseFbo2x()
            if (!fsr && film2x != 0) releaseFilm2x()
            if (!rich && !film && grainFbos[0] != 0) releaseGrain()
            if (requested != ImageProfile.ANIME4K) anime4k.release()
            val active = RenderPipelineChoice.resolve(requested, lightOk, animeOk, fbo1xOk, fbo2xOk, filmOk)
            if (active != requested) {
                val reason = when {
                    rich && !animeOk -> "shader Anime 90s"
                    rich && !fbo2xOk -> "FBO 2×"
                    !lightOk -> "shader Léger"
                    film && fbo1xOk -> "shader Film / série"
                    else -> "FBO 1×"
                }
                governor.forceFallback(reason, active)?.let { msg ->
                    LightLog.w(msg)
                    main.post { onFallback(msg) }
                }
            }

            val effectiveActive = if (holdOriginal) ImageProfile.PURIST else active
            val useSplit = splitActive && !holdOriginal && io.github.manadthan.lmplight.core.SplitCompare.isAllowed(effectiveActive)
            // FEAT-044 S1 / S2 — recadrage dans la seule passe écran, le même pour l'image d'origine et le profil actif
            val screenMat = RenderGeometry.screenMatrix(active, crop)
            gpu?.beginFrame()
            var preparing = false
            drawn++

            fun beginScreen(pass: GpuPass) {
                gpu?.begin(pass)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glViewport(0, 0, viewW, viewH)
                GLES30.glClearColor(0f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                GLES30.glViewport(rect.left, rect.top, rect.width, rect.height)
            }

            fun drawScreenOrSplit(outTex: Int) {
                beginScreen(GpuPass.SCREEN)
                if (useSplit) {
                    val splitPx = io.github.manadthan.lmplight.core.SplitCompare.splitPixelX(rect.left, rect.width, splitFraction)
                    val leftW = (splitPx - rect.left).coerceIn(0, rect.width)
                    val rightW = (rect.width - leftW).coerceAtLeast(0)
                    GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                    if (leftW > 0) {
                        GLES30.glScissor(rect.left, rect.top, leftW, rect.height)
                        // Même rendu que Puriste : direct en progressif, image désentrelacée (FBO 0) sinon
                        if (action == DeinterlaceAction.NONE) drawYuv(screenMat, colorMat, sw, sh, action)
                        else drawScreen(fboTex[0], screenMat)
                    }
                    if (rightW > 0) {
                        GLES30.glScissor(splitPx, rect.top, rightW, rect.height)
                        drawScreen(outTex, screenMat)
                    }
                    GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
                } else {
                    drawScreen(outTex, screenMat)
                }
                gpu?.end()
            }

            // Passe 1 commune (DVD -> FBO 0) : YUV -> RVB + désentrelacement auto ELA (ou weave luma sans drawMotion)
            fun drawYuvToFbo() {
                val compare = comparable && !action.isWeaveLuma
                if (compare) drawMotion(sw, sh)
                bindTarget(fbos[0])
                GLES30.glViewport(0, 0, sw, sh)
                drawYuv(RenderGeometry.IDENTITY, colorMat, sw, sh, action, compare)
            }

            when (effectiveActive) {
                ImageProfile.ANIME_90S, ImageProfile.ANIME4K -> {
                    val strong = effectiveActive == ImageProfile.ANIME_90S && governor.strongGrain
                    gpu?.begin(GpuPass.SOURCE)
                    drawYuvToFbo()
                    // FEAT-046 — grain réduit d'après l'image d'avant (DVD -> historique), comptée dans la passe source
                    val source = drawGrain(fboTex[0], sw, sh, action != DeinterlaceAction.NONE, colorMat,
                        if (action != DeinterlaceAction.NONE) Anime90sFilterParams.GRAIN_STRENGTH_INTERLACED
                        else if (strong) Anime90sFilterParams.GRAIN_STRENGTH_STRONG else Anime90sFilterParams.GRAIN_STRENGTH)
                    // Passe 2 (DVD -> FBO 1) : anime90s_source.frag (deblock, flat denoise, deband, chroma, couleur, gamut)
                    bindTarget(fbos[1])
                    GLES30.glViewport(0, 0, sw, sh)
                    drawAnime90sSource(source, sw, sh, action != DeinterlaceAction.NONE, buf.colorspace == VideoDecoderOutputBuffer.COLORSPACE_BT709, strong)
                    gpu?.end()
                    val level = governor.level
                    val ready = effectiveActive == ImageProfile.ANIME4K && anime4kReady(level, sw, sh)
                    preparing = effectiveActive == ImageProfile.ANIME4K && !ready

                    // Passe 3 (2× -> FBO 2×) : anime90s_upscale2x.frag (reconstruction traits & diagonales, zone visible + marge)
                    gpu?.begin(GpuPass.UPSCALE)
                    if (ready) {
                        val shown = anime4k.draw(level, fboTex[1], fbo2x, fbo2xTex)
                        gpu?.end()
                        drawScreenOrSplit(shown)
                    } else {
                        bindTarget(fbo2x)
                        GLES30.glViewport(0, 0, sw * 2, sh * 2)
                        val scissor2x = RenderGeometry.upscaleScissorRect(sw, sh, crop)
                        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                        GLES30.glScissor(scissor2x.left, scissor2x.top, scissor2x.width, scissor2x.height)
                        drawAnime90sUpscale(fboTex[1], sw, sh)
                        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
                        gpu?.end()

                        // Passe 4 (écran) : light_screen.frag (1 seule lecture bilinéaire + recadrage, ou glScissor avant/après)
                        drawScreenOrSplit(fbo2xTex)
                    }
                }
                ImageProfile.FILM -> {
                    gpu?.begin(GpuPass.SOURCE)
                    drawYuvToFbo()
                    val source = drawGrain(fboTex[0], sw, sh, action != DeinterlaceAction.NONE, colorMat, FilmFilterParams.GRAIN_STRENGTH)
                    // Passe 2 (DVD -> FBO 1) : film_sharpen.frag (netteté, gamut)
                    bindTarget(fbos[1])
                    GLES30.glViewport(0, 0, sw, sh)
                    drawFilmSharpen(source, sw, sh, alone = !fsr)
                    gpu?.end()
                    if (fsr) {
                        // Passe 3 (2×) : fsr_easu.frag puis light.frag (netteté bornée), zone visible + marge
                        gpu?.begin(GpuPass.UPSCALE)
                        GLES30.glEnable(GLES30.GL_SCISSOR_TEST)
                        drawFilmUpscale(fboTex[1], sw, sh, crop)
                        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
                        gpu?.end()
                    }
                    drawScreenOrSplit(if (fsr) film2xTex else fboTex[1])
                }
                ImageProfile.LIGHT -> {
                    gpu?.begin(GpuPass.SOURCE)
                    drawYuvToFbo()
                    // Passe 2 (DVD -> FBO 1) : light.frag (netteté, couleur, gamut)
                    bindTarget(fbos[1])
                    GLES30.glViewport(0, 0, sw, sh)
                    drawLight(fboTex[0], sw, sh, LightFilterParams.SHARPEN, sh)
                    gpu?.end()

                    // Passe 3 (écran) : light_screen.frag (1 lecture bilinéaire + recadrage, ou glScissor avant/après)
                    drawScreenOrSplit(fboTex[1])
                }
                ImageProfile.PURIST -> {
                    if (action != DeinterlaceAction.NONE && fbo1xOk && screenProg != 0) {
                        // Puriste entrelacé : désentrelacement ELA à 1:1 dans FBO 0 puis mise à l'échelle bilinéaire propre
                        gpu?.begin(GpuPass.SOURCE)
                        drawYuvToFbo()
                        gpu?.end()
                        beginScreen(GpuPass.SCREEN)
                        drawScreen(fboTex[0], screenMat)
                    } else {
                        // Puriste progressif (1 passe directe -> écran : YUV -> RVB + recadrage, 0 FBO)
                        beginScreen(GpuPass.DIRECT)
                        drawYuv(screenMat, colorMat, sw, sh, action)
                    }
                    gpu?.end()
                }
            }

            val t1 = System.nanoTime()
            filterPreparing = preparing
            if (preparing || epoch != cadenceEpoch) { cadenceClean = false; cadenceEpoch = epoch }
            if (preparing) {
                // En pause, plus aucune image n'arrive : la préparation se redessine elle-même
                val seen = drawn
                main.postDelayed({ if (drawn == seen) requestRender() }, PREPARE_MS)
            }
            if (holdOriginal || !counts || preparing) {
                // Anime4K en préparation, « Maintenir : Original » (rendu Puriste) ou image redessinée : à ne pas compter au profil actif
                gpu?.abandonFrame()
            } else {
                gpu?.endFrame(epoch)
                governor.record((t1 - t0) / 1_000_000.0, action != DeinterlaceAction.NONE,
                    (Debug.threadCpuTimeNanos() - cpu0) / 1_000_000.0)
            }
            present(frame)
            if (next != null) {
                measure(next, t1)
                askVsync()
            }

            onFrameRendered?.invoke(frame.buffer.timeUs - streamOffsetUs)
            val now = SystemClock.elapsedRealtime()
            if (now - lastReportAt >= RenderGovernor.WINDOW_S * 1000L) {
                lastReportAt = now
                val irregular = logCadence()?.irregularPct?.takeIf { cadenceClean }
                cadenceClean = true
                val f = fields
                governor.take(fieldCostMs = if (f?.enabled == true) f.medianCostMs() else 0.0, irregularPct = irregular)?.let { report ->
                    LightLog.i(report.line)
                    f?.take()?.let { LightLog.i(it) }
                    f?.softEdges?.take()?.let { LightLog.i(it) }
                    takeComb()?.let { LightLog.i(it) }
                    grain.take()?.let { LightLog.i(it) }
                    if (report.fieldChoiceOff) f?.disable()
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

        /**
         * FEAT-045b — deux images d'avance au plus chez l'écran : au-delà, `eglSwapBuffers` bloquerait et ce temps serait
         * compté comme du rendu. Attente avant de dessiner, jusqu'à l'heure de l'avant-dernière image.
         */
        private fun waitForSlot() {
            val ms = (target2 - System.nanoTime()) / 1_000_000
            if (ms in 1..MAX_WAIT_MS) SystemClock.sleep(ms)
        }

        /** Demande l'affichage au rafraîchissement visé ; une image redessinée (réglage) ne passe pas avant son heure. */
        private fun present(f: Frame) {
            if (!pacedDisplay || presentationFailed) return
            val at = if (f.paced) maxOf(System.nanoTime(), VsyncScheduler.presentationNs(f.targetNs, scheduler.period)) else System.nanoTime()
            val ok = EGLExt.eglPresentationTimeANDROID(EGL14.eglGetCurrentDisplay(), EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW), at)
            if (!ok) {
                EGL14.eglGetError()
                presentationFailed = true
                LightLog.w("Affichage calé indisponible (eglPresentationTimeANDROID refusé) : images affichées dès que prêtes")
            }
        }

        private fun setSuffix() {
            cadence.suffix = "mesure=${if (trusted) SOURCE_NAMES[sources.first()] else "estimée"} calage=${if (pacedDisplay) "oui" else "non"}"
        }

        private fun clearTrial() { shown.clear(); good = 0; pendingLost = 0; unknown = 0; refused = 0 }

        private fun logCadence(): CadenceReport? {
            val report = cadence.take()
            report?.let { LightLog.i("${it.line} à-coups=${hitches.count} recalages_son=${scheduler.resyncs}") }
            hitches.window()
            return report
        }

        /**
         * FEAT-045b S5 — image affichée. L'heure vient d'Android si la tablette la donne vraiment (essai sur [TRIAL] images,
         * source suivante sinon) ; à défaut elle est estimée : fin du dessin + temps GPU, puis rafraîchissement suivant.
         */
        private fun measure(f: Frame, drawnNs: Long) {
            target2 = target1
            target1 = if (f.paced) f.targetNs else 0L
            val done = drawnNs + (gpuMs * 1e6).toLong()
            val vsync = cadence.nextVsync(done)
            val estimated = FrameTrace(f.buffer.timeUs, f.targetNs, f.handedNs, done, if (f.paced) maxOf(f.targetNs, vsync) else vsync)
            if (!trusted) report(estimated, displayEpoch)
            val source = sources.firstOrNull() ?: return
            val id = Mpeg2Native.nativeNextFrameId()
            if (id >= 0) shown.addLast(Shown(id, estimated, displayEpoch)) else refused++
            while (shown.isNotEmpty()) {
                val s = shown.first()
                val at = Mpeg2Native.nativePresentTime(s.id, source)
                if (at == -2L && shown.size <= MAX_SHOWN_WAIT) break
                shown.removeFirst()
                when {
                    at > 0 -> { good++; if (trusted) report(s.trace.copy(shownNs = at), s.epoch) }
                    at == -2L -> pendingLost++
                    at == -3L -> refused++
                    else -> unknown++
                }
            }
            val tried = good + pendingLost + unknown + refused
            if (tried < TRIAL) return
            val ok = good * 10 >= tried * 9
            if (ok != trusted || !ok) {
                LightLog.i("Affichage heures « ${SOURCE_NAMES[source]} » ${if (ok) "retenues" else "abandonnées"} : " +
                    "reçues=$good en_attente=$pendingLost inconnues=$unknown refusées=$refused")
                if (!ok) sources.removeFirst()
                trusted = ok
                cadence.discontinuity(); hitches.reset()
                clearTrial(); setSuffix()
            } else { good = 0; pendingLost = 0; unknown = 0; refused = 0 }
        }

        private fun report(t: FrameTrace, epoch: Int) {
            if (epoch != displayEpoch) return
            if (hitchEpoch != epoch) { hitchEpoch = epoch; hitches.reset() }
            if (t.targetNs == 0L) { cadence.onShown(t.shownNs, t.ptsUs, null); return }
            cadence.onShown(t.shownNs, t.ptsUs, t.targetNs)
            hitches.onFrame(t, scheduler.period, speed.toDouble(), streamOffsetUs)?.let { LightLog.i(it) }
        }

        private fun uploadYuv(set: Int, sw: Int, sh: Int, planes: Array<ByteBuffer>, strides: IntArray) {
            val yuvTex = yuvSets[set]; val texW = setW[set]; val texH = setH[set]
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

        /** [compare] : zones fixes affichées avec leurs deux trames, d'après l'image d'avant et la carte de mouvement. */
        private fun drawYuv(texMat: FloatArray, colorMat: FloatArray, sw: Int, sh: Int, action: DeinterlaceAction, compare: Boolean = false) {
            val next = compare && nextFields
            val u = (if (next) uNext else if (compare) uComb else uYuv) ?: return
            GLES30.glUseProgram(if (next) nextProg else if (compare) combProg else yuvProg)
            GLES30.glUniformMatrix4fv(u.mat, 1, false, texMat, 0)
            for (i in 0..2) {
                bindUnit(i, yuvSets[shownSet][i]); GLES30.glUniform1i(u.planes[i], i)
                if (compare) { bindUnit(3 + i, yuvSets[prevSet][i]); GLES30.glUniform1i(u.prev[i], 3 + i) }
                if (next) { bindUnit(7 + i, yuvSets[nextSet][i]); GLES30.glUniform1i(u.next[i], 7 + i) }
            }
            if (compare) { bindUnit(6, motionTex); GLES30.glUniform1i(u.motion, 6) }
            if (next) GLES30.glUniform1i(u.first, if (keptFirst) 1 else 0)
            GLES30.glUniformMatrix3fv(u.color, 1, false, colorMat, 0)
            GLES30.glUniform2f(u.size, sw.toFloat(), sh.toFloat())
            GLES30.glUniform1i(u.deinterlace, action.uniform)
            drawQuad(quadYuv)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        }

        private fun bindUnit(unit: Int, tex: Int) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        }

        /** Carte de mouvement ; laisse le FBO d'avant en place. Ligne 0 de la carte = haut de l'image, comme les textures YUV. */
        private fun drawMotion(sw: Int, sh: Int) {
            val u = (if (nextFields) uMotionNext else uMotion) ?: return
            bindTarget(motionFbo)
            GLES30.glViewport(0, 0, motionW, motionH)
            GLES30.glUseProgram(if (nextFields) motionNextProg else motionProg)
            GLES30.glUniformMatrix4fv(u.mat, 1, false, RenderGeometry.IDENTITY, 0)
            GLES30.glUniform2f(u.size, sw.toFloat(), sh.toFloat())
            bindUnit(0, yuvSets[shownSet][0]); GLES30.glUniform1i(u.luma, 0)
            bindUnit(1, yuvSets[prevSet][0]); GLES30.glUniform1i(u.prev, 1)
            if (nextFields) {
                bindUnit(2, yuvSets[nextSet][0]); GLES30.glUniform1i(u.next, 2)
                GLES30.glUniform1i(u.deinterlace, shownAction.uniform)
            }
            drawQuad(quadFbo)
            bindUnit(0, motionTex)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
        }

        /** S7 — texture ou FBO refusé : comparaison abandonnée, une seule trame comme avant. */
        private fun ensureMotion(sw: Int, sh: Int): Boolean {
            val w = (sw + 7) / 8; val h = (sh + 7) / 8
            if (motionTex != 0 && motionW == w && motionH == h) return true
            if (motionTex != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(motionFbo), 0)
                GLES30.glDeleteTextures(1, intArrayOf(motionTex), 0)
                motionTex = 0; motionFbo = 0
            }
            repeat(8) { GLES30.glGetError() }                            // erreurs d'avant : pas les nôtres
            val id = IntArray(1)
            GLES30.glGenTextures(1, id, 0); motionTex = id[0]
            GLES30.glGenFramebuffers(1, id, 0); motionFbo = id[0]
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, motionTex)
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 3, GLES30.GL_RGBA8, w, h)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR_MIPMAP_NEAREST)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, motionFbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, motionTex, 0)
            val complete = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            val error = GLES30.glGetError()
            motionW = w; motionH = h
            if (complete && error == GLES30.GL_NO_ERROR) return true
            combOk = false
            LightLog.w("Zones fixes : texture refusée (erreur GL $error), images entrelacées reconstruites depuis une seule trame")
            return false
        }

        fun takeComb(): String? { val more = nextImage.take(); return history.take(combOk)?.plus(more) }

        /** FEAT-100 S4 — FBO entièrement redessiné : son contenu d'avant n'a pas à être relu (GPU par tuiles). */
        private fun bindTarget(fbo: Int) {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, COLOR_ONLY, 0)
        }

        /** FEAT-102 S3 / S5 — avance la préparation d'un programme ; refus : un cran de moins, avec un message. */
        private fun anime4kReady(level: Anime4kLevel, sw: Int, sh: Int): Boolean {
            try {
                val ready = anime4k.prepare(level, fboTex[1], sw, sh, fbo2x)
                if (ready && readyLevel != level) LightLog.i("Anime4K ${level.label.lowercase()} prêt")
                readyLevel = if (ready) level else null
                return ready
            } catch (e: Anime4kChain.Refused) {
                governor.refuse(e.message ?: "refusé")?.let { msg -> LightLog.w(msg); main.post { onFallback(msg) } }
                return false
            }
        }
        private var readyLevel: Anime4kLevel? = null
        // FEAT-103 — la fenêtre de régularité ne juge le filtre que s'il n'a pas changé depuis son début
        private var cadenceEpoch = -1
        private var cadenceClean = false

        /** FEAT-046 — texture à filtrer ensuite : l'image débruitée, ou [srcTex] si le débruitage ne s'applique pas. */
        private fun drawGrain(srcTex: Int, sw: Int, sh: Int, interlaced: Boolean, colorMat: FloatArray, part: Float): Int {
            val step = grain.step(grainOk && ensureGrain(sw, sh))
            if (step == GrainStep.OFF) return srcTex
            if (step == GrainStep.REUSE) return grainTex[grainShown]
            val before = grainTex[grainShown]
            grainShown = 1 - grainShown
            val next = nextUsable && grainNextProg != 0
            val u = (if (next) uGrainNext else uGrain) ?: return srcTex
            bindTarget(grainFbos[grainShown])
            GLES30.glViewport(0, 0, sw, sh)
            GLES30.glUseProgram(if (next) grainNextProg else grainProg)
            GLES30.glUniformMatrix4fv(u.mat, 1, false, RenderGeometry.IDENTITY, 0)
            if (next) {
                for (i in 0..2) { bindUnit(2 + i, yuvSets[nextSet][i]); GLES30.glUniform1i(u.next[i], 2 + i) }
                GLES30.glUniformMatrix3fv(u.color, 1, false, colorMat, 0)
                GLES30.glUniform2f(u.row, -1f, 1f)                       // 1re ligne : en haut dans le FBO, au début dans les plans YUV
                GLES30.glUniform1f(u.chroma, if (interlaced) 0f else 0.5f)
                GLES30.glUniform1f(u.ahead, Anime90sFilterParams.GRAIN_AHEAD)
            }
            bindUnit(1, before); GLES30.glUniform1i(u.history, 1)
            bindUnit(0, srcTex); GLES30.glUniform1i(u.tex, 0)
            GLES30.glUniform2f(u.step, 1f / sw, 1f / sh)
            GLES30.glUniform1f(u.strength, if (step == GrainStep.BLEND) part else 0f)
            drawQuad(quadFbo)
            return grainTex[grainShown]
        }

        /** S5 — texture ou FBO refusé : le filtre continue sans débruitage temporel. */
        private fun ensureGrain(w: Int, h: Int): Boolean {
            if (grainFbos[0] != 0 && grainW == w && grainH == h) return true
            releaseGrain()
            repeat(8) { GLES30.glGetError() }                            // erreurs d'avant : pas les nôtres
            GLES30.glGenFramebuffers(2, grainFbos, 0)
            GLES30.glGenTextures(2, grainTex, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            var complete = true
            for (i in 0..1) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, grainTex[i])
                GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGB10_A2, w, h)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, grainFbos[i])
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, grainTex[i], 0)
                complete = complete && GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            val error = GLES30.glGetError()
            grainW = w; grainH = h
            if (complete && error == GLES30.GL_NO_ERROR) return true
            releaseGrain()
            grainOk = false
            LightLog.w("Grain : texture refusée (erreur GL $error), filtre sans débruitage temporel")
            return false
        }

        private fun releaseGrain() {
            grain.forget()
            if (grainFbos[0] == 0) return
            GLES30.glDeleteFramebuffers(2, grainFbos, 0)
            GLES30.glDeleteTextures(2, grainTex, 0)
            grainFbos.fill(0); grainTex.fill(0); grainW = 0; grainH = 0
        }

        /** [gamutLines] : lignes du disque pour convertir ses primaires et régler les couleurs de `Léger` ; null : netteté seule. */
        private fun drawLight(srcTex: Int, sw: Int, sh: Int, sharpen: Float, gamutLines: Int?) {
            GLES30.glUseProgram(lightProg)
            GLES30.glUniformMatrix4fv(uLightMat, 1, false, RenderGeometry.IDENTITY, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(uLightTex, 0)
            GLES30.glUniform2f(uLightStep, 1f / sw, 1f / sh)
            GLES30.glUniform1f(uLightSharpen, sharpen)
            GLES30.glUniform1i(uLightUseColor, if (gamutLines != null) 1 else 0)
            GLES30.glUniform3f(uLightGain, 1f, 1f, 1f)
            GLES30.glUniform1f(uLightBlack, LightFilterParams.BLACK_LIFT)
            GLES30.glUniform1f(uLightGamma, LightFilterParams.GAMMA)
            GLES30.glUniform1f(uLightSat, LightFilterParams.SATURATION)
            GLES30.glUniform1i(uLightUseGamut, if (gamutLines != null) 1 else 0)
            GLES30.glUniformMatrix3fv(uLightGamut, 1, false, LightFilterParams.gamutFor(gamutLines ?: sh), 0)
            GLES30.glUniform1f(uLightDither, LightFilterParams.DITHER)
            drawQuad(quadFbo)
        }

        /** FEAT-106 — netteté de « Film / série » ; 0 si le shader est refusé : `Léger`. */
        private fun filmProgram(): Int = filmProg ?: linkProgram(loadAsset("shaders/light_vertex.vert"), loadAsset("shaders/film_sharpen.frag")).also {
            filmProg = it
            if (it != 0) uFilm = FilmUniforms(it)
        }

        /** FEAT-106 S4 / S6 — agrandissement de « Film / série » prêt ; shader ou texture refusé : cran sans lui, avec un message. */
        private fun prepareFilmUpscale(sw: Int, sh: Int): Boolean {
            val p = fsrProg ?: linkProgram(loadAsset("shaders/light_vertex.vert"), loadAsset("shaders/fsr_easu.frag")).also {
                fsrProg = it
                if (it != 0) {
                    uFsrMat = GLES30.glGetUniformLocation(it, "uTexMatrix")
                    uFsrTex = GLES30.glGetUniformLocation(it, "uInputTex")
                    uFsrSize = GLES30.glGetUniformLocation(it, "uSourceSize")
                }
            }
            val reason = if (p == 0) "shader FSR" else if (!ensureFbo2x(sw * 2, sh * 2) || !ensureFilm2x(sw * 2, sh * 2)) "FBO 2×" else return true
            governor.refuse(reason)?.let { msg -> LightLog.w(msg); main.post { onFallback(msg) } }
            return false
        }

        /** [alone] : cran allégé, sans agrandissement ni netteté finale. */
        private fun drawFilmSharpen(srcTex: Int, sw: Int, sh: Int, alone: Boolean) {
            val u = uFilm ?: return
            GLES30.glUseProgram(filmProg ?: 0)
            GLES30.glUniformMatrix4fv(u.mat, 1, false, RenderGeometry.IDENTITY, 0)
            bindUnit(0, srcTex); GLES30.glUniform1i(u.tex, 0)
            GLES30.glUniform2f(u.step, 1f / sw, 1f / sh)
            GLES30.glUniform1f(u.amount, if (alone) FilmFilterParams.SHARPEN_ALONE else FilmFilterParams.SHARPEN)
            GLES30.glUniform1f(u.radius, FilmFilterParams.SHARPEN_RADIUS)
            GLES30.glUniform1f(u.over, FilmFilterParams.SHARPEN_OVER)
            GLES30.glUniform1i(u.useGamut, 1)
            GLES30.glUniformMatrix3fv(u.gamut, 1, false, LightFilterParams.gamutFor(sh), 0)
            drawQuad(quadFbo)
        }

        /** Agrandissement FSR (FBO 2×), puis netteté bornée (second FBO 2×). La première zone déborde de ce que la seconde lit autour. */
        private fun drawFilmUpscale(srcTex: Int, sw: Int, sh: Int, crop: Float) {
            fun target(fbo: Int, marginPx: Int) {
                bindTarget(fbo)
                GLES30.glViewport(0, 0, sw * 2, sh * 2)
                val z = RenderGeometry.upscaleScissorRect(sw, sh, crop, marginPx, ImageProfile.FILM)
                GLES30.glScissor(z.left, z.top, z.width, z.height)
            }
            target(fbo2x, 6)
            GLES30.glUseProgram(fsrProg ?: 0)
            GLES30.glUniformMatrix4fv(uFsrMat, 1, false, RenderGeometry.IDENTITY, 0)
            bindUnit(0, srcTex); GLES30.glUniform1i(uFsrTex, 0)
            GLES30.glUniform2f(uFsrSize, sw.toFloat(), sh.toFloat())
            drawQuad(quadFbo)
            target(film2x, 4)
            drawLight(fbo2xTex, sw * 2, sh * 2, FilmFilterParams.FINISH_SHARPEN, null)
        }

        /** FEAT-101 — variante « Fort » ; 0 si le shader est refusé : grain normal. */
        private fun strongProgram(vertical: Boolean): Int {
            (if (vertical) strongVerticalProg else strongProg)?.let { return it }
            var text = withDefine(withDefine(loadAsset("shaders/anime90s_source.frag"), "WIDE"), "STRONG")
            if (vertical) text = withDefine(text, "VERTICAL")
            val p = linkProgram(loadAsset("shaders/light_vertex.vert"), text)
            if (p == 0) LightLog.w("Grain fort : shader refusé, grain normal")
            if (vertical) { strongVerticalProg = p; if (p != 0) uAStrongVertical = SourceUniforms(p) }
            else { strongProg = p; if (p != 0) uAStrong = SourceUniforms(p) }
            return p
        }

        private fun drawAnime90sSource(srcTex: Int, sw: Int, sh: Int, interlaced: Boolean, bt709: Boolean, strongGrain: Boolean) {
            val wide = interlaced && animeWideProg != 0
            val sharpen = if (interlaced || animeVerticalProg == 0) 0f else fields?.softEdges?.strength ?: 0f
            val strong = if (strongGrain) strongProgram(sharpen > 0f) else 0
            val u = (if (strong != 0) (if (sharpen > 0f) uAStrongVertical else uAStrong) else if (wide) uAWide else if (sharpen > 0f) uAVertical else uASrc) ?: return
            GLES30.glUseProgram(if (strong != 0) strong else if (wide) animeWideProg else if (sharpen > 0f) animeVerticalProg else animeSrcProg)
            if (sharpen > 0f) GLES30.glUniform1f(u.vertical, sharpen * Anime90sFilterParams.VERTICAL_SHARPEN)
            GLES30.glUniformMatrix4fv(u.mat, 1, false, RenderGeometry.IDENTITY, 0)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
            GLES30.glUniform1i(u.tex, 0)
            GLES30.glUniform2f(u.size, sw.toFloat(), sh.toFloat())
            GLES30.glUniform2f(u.step, 1f / sw, 1f / sh)
            GLES30.glUniform1f(u.deblock, if (strong != 0 && interlaced) 0f else Anime90sFilterParams.DEBLOCK_STRENGTH)
            GLES30.glUniform1f(u.deband, Anime90sFilterParams.DEBAND_STRENGTH)
            GLES30.glUniform1f(u.chroma, Anime90sFilterParams.CHROMA_SHARPEN)
            GLES30.glUniform1i(u.useColor, 1)
            GLES30.glUniform3f(u.gain, 1f, 1f, 1f)
            GLES30.glUniform1f(u.black, Anime90sFilterParams.BLACK_LIFT)
            GLES30.glUniform1f(u.gamma, Anime90sFilterParams.GAMMA)
            GLES30.glUniform1f(u.sat, Anime90sFilterParams.SATURATION)
            GLES30.glUniform1i(u.useGamut, 1)
            GLES30.glUniformMatrix3fv(u.gamut, 1, false, LightFilterParams.gamutFor(sh), 0)
            if (u.bt709 >= 0) GLES30.glUniform1i(u.bt709, if (bt709) 1 else 0)
            GLES30.glUniform1i(u.hasQuant, if (quantOk) 1 else 0)
            bindUnit(1, quantTex); GLES30.glUniform1i(u.quant, 1)
            GLES30.glUniform2f(u.quantRow, -1f, 1f)                      // 1re ligne : en haut dans le FBO, au début dans la texture
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            drawQuad(quadFbo)
        }

        private fun drawAnime90sUpscale(srcTex: Int, sw: Int, sh: Int) {
            GLES30.glUseProgram(animeUpProg)
            GLES30.glUniformMatrix4fv(uAUpMat, 1, false, RenderGeometry.IDENTITY, 0)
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

        private fun allocFboPair(w: Int, h: Int, tenBit: Boolean): Boolean {
            if (fbos[0] != 0) {
                GLES30.glDeleteFramebuffers(2, fbos, 0)
                GLES30.glDeleteTextures(2, fboTex, 0)
                fbos.fill(0); fboTex.fill(0)
            }
            repeat(8) { GLES30.glGetError() }
            GLES30.glGenFramebuffers(2, fbos, 0)
            GLES30.glGenTextures(2, fboTex, 0)
            var complete = true
            for (i in 0..1) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTex[i])
                if (tenBit) {
                    GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGB10_A2, w, h)
                } else {
                    GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0,
                        GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
                }
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbos[i])
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, fboTex[i], 0)
                complete = complete && GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            val err = GLES30.glGetError()
            if (complete && err == GLES30.GL_NO_ERROR) return true
            GLES30.glDeleteFramebuffers(2, fbos, 0)
            GLES30.glDeleteTextures(2, fboTex, 0)
            fbos.fill(0); fboTex.fill(0)
            return false
        }

        private fun ensureFbos(w: Int, h: Int): Boolean {
            if (fbos[0] != 0 && fboW == w && fboH == h) return true
            if (fbo10BitOk && allocFboPair(w, h, tenBit = true)) {
                fboW = w; fboH = h
                return true
            }
            if (fbo10BitOk) {
                fbo10BitOk = false
                LightLog.w("FBO 1× : RGB10_A2 refusé, repli automatique vers RGBA8")
            }
            if (!allocFboPair(w, h, tenBit = false)) return false
            fboW = w; fboH = h
            return true
        }

        private fun ensureFbo2x(w: Int, h: Int): Boolean {
            if (fbo2x != 0 && fbo2xW == w && fbo2xH == h) return true
            releaseFbo2x()
            val made = allocFbo2x(w, h) ?: return false
            fbo2x = made.first; fbo2xTex = made.second; fbo2xW = w; fbo2xH = h
            return true
        }

        /** Second FBO 2× ; à demander après [ensureFbo2x], qui le libère quand la taille change. */
        private fun ensureFilm2x(w: Int, h: Int): Boolean {
            if (film2x != 0) return true
            val made = allocFbo2x(w, h) ?: return false
            film2x = made.first; film2xTex = made.second
            return true
        }

        /** FBO et texture, ou null si l'appareil les refuse. */
        private fun allocFbo2x(w: Int, h: Int): Pair<Int, Int>? {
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
            val complete = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            if (complete) return fb[0] to tx[0]
            GLES30.glDeleteFramebuffers(1, fb, 0)
            GLES30.glDeleteTextures(1, tx, 0)
            return null
        }

        private fun releaseFbo2x() {
            releaseFilm2x()
            if (fbo2x != 0) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(fbo2x), 0)
                GLES30.glDeleteTextures(1, intArrayOf(fbo2xTex), 0)
                fbo2x = 0; fbo2xTex = 0; fbo2xW = 0; fbo2xH = 0
            }
        }

        private fun releaseFilm2x() {
            if (film2x == 0) return
            GLES30.glDeleteFramebuffers(1, intArrayOf(film2x), 0)
            GLES30.glDeleteTextures(1, intArrayOf(film2xTex), 0)
            film2x = 0; film2xTex = 0
        }

        private fun loadAsset(path: String): String =
            runCatching { context.assets.open(path).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrDefault("")

        /** Même shader, compilé avec la comparaison à l'image d'avant (`#define` juste après `#version`). */
        private fun withDefine(src: String, name: String): String = src.replaceFirst("\n", "\n#define $name\n")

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
        private const val VSYNC_REFRESH_MS = 1000L
        /** FEAT-102 — en pause, délai entre deux programmes préparés. */
        private const val PREPARE_MS = 80L
        /** FEAT-045b — images remises en avance et pas encore dessinées ([FieldChooser.OUTPUT_BUFFERS] en tout). */
        private const val MAX_PENDING = 3 + FieldChooser.HELD
        private val COLOR_ONLY = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0)
        private const val MAX_WAIT_MS = 40L
        /** Au-delà, une heure d'affichage toujours inconnue est abandonnée. */
        private const val MAX_SHOWN_WAIT = 6
        private const val TRIAL = 48
        private val SOURCE_NAMES = arrayOf("écran", "composition", "prise")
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
